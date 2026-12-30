//! A one-way projection from public tiles to ordinary winning values. There
//! is no table ID, seed, wall, unmasked event log or opposing hand here.
use riichienv_core::{
    agari::is_kokushi,
    hand_evaluator::HandEvaluator,
    parser::{mjai_to_tid, tid_to_mjai},
    types::{Conditions, Meld, MeldType, Wind},
};
use serde::Deserialize;
use serde_json::{Value, json};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Position {
    hand: Vec<String>,
    players: [Seat; 4],
    dora: Vec<String>,
    oya: u8,
    wind: u8,
    slot: Option<usize>,
    #[serde(default)]
    declare_riichi: bool,
    #[serde(default)]
    pending_ankan: Vec<String>,
    #[serde(default)]
    history: Vec<PublicEvent>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Seat {
    river: Vec<Discard>,
    melds: Vec<Exposed>,
    #[serde(default)]
    riichi: bool,
    #[serde(default)]
    stage: bool,
    temporary_furiten: Option<bool>,
    riichi_furiten: Option<bool>,
    double_riichi: Option<bool>,
}

#[derive(Deserialize)]
struct Discard {
    pai: String,
    #[serde(default)]
    called: bool,
}

#[derive(Deserialize)]
struct Exposed {
    #[serde(rename = "type")]
    kind: String,
    tiles: Vec<String>,
    target: Option<i8>,
    called: Option<String>,
}

#[derive(Deserialize)]
struct PublicEvent {
    #[serde(rename = "type")]
    kind: String,
    actor: u8,
    pai: Option<String>,
}

// The evaluator uses physical IDs for red fives, and ID / 4 for shape.
// Copies of the same ordinary tile are interchangeable for both operations.
fn tile(name: &str) -> Result<u8, String> {
    mjai_to_tid(name)
        .filter(|&id| id < 136 && tid_to_mjai(id) == name)
        .ok_or_else(|| "牌名无效".to_string())
}

fn bucket(id: u8) -> usize {
    match id {
        16 | 52 | 88 => 34 + usize::from(id / 36),
        _ => usize::from(id / 4),
    }
}

fn copies(id: u8) -> u8 {
    match id {
        16 | 52 | 88 => 1,
        17 | 53 | 89 => 3,
        _ => 4,
    }
}

struct Inventory {
    seen: [u8; 37],
    held: [u8; 37],
    discarded: [bool; 34],
}

impl Inventory {
    fn reveal(&mut self, name: &str, held: bool) -> Result<u8, String> {
        let id = tile(name)?;
        let i = bucket(id);
        if self.seen[i] == copies(id) {
            return Err("可见牌数量无效".into());
        }
        self.seen[i] += 1;
        self.held[i] += u8::from(held);
        Ok(id)
    }

    fn meld(&mut self, exposed: &Exposed, own: bool) -> Result<Meld, String> {
        let kind = match exposed.kind.as_str() {
            "chi" => MeldType::Chi,
            "pon" => MeldType::Pon,
            "daiminkan" => MeldType::Daiminkan,
            "kakan" => MeldType::Kakan,
            "ankan" => MeldType::Ankan,
            _ => return Err("副露种类无效".into()),
        };
        let expected = if matches!(kind, MeldType::Chi | MeldType::Pon) { 3 } else { 4 };
        if exposed.tiles.len() != expected {
            return Err("副露张数无效".into());
        }
        let tiles = exposed.tiles.iter().map(|t| self.reveal(t, own))
            .collect::<Result<Vec<_>, _>>()?;
        let called = exposed.called.as_deref().map(tile).transpose()?;
        let target = exposed.target.unwrap_or(-1);
        // The snapshot removes a claimed tile from the river. It still
        // establishes furiten and is counted exactly once in the meld.
        if !own && target == 0 && let Some(id) = called {
            self.discarded[usize::from(id / 4)] = true;
        }
        Ok(Meld::new(kind, tiles, kind != MeldType::Ankan, target, called))
    }
}

// Saved decision cards from before these flags existed contain only the
// player's masked public log. Between own discards the shape is fixed; after
// riichi even an allowed closed kan must preserve the waits.
fn legacy_flags(events: &[PublicEvent], waits: &[u8], hand: &HandEvaluator) -> (bool, bool, bool) {
    let mut first = true;
    let mut reached = false;
    let mut double = false;
    let mut own_furiten = false;
    let mut temporary = false;
    let mut permanent = false;
    for ev in events {
        let waiting = ev.pai.as_deref().and_then(mjai_to_tid)
            .map(|id| id / 4).filter(|t| waits.contains(t));
        match ev.kind.as_str() {
            "reach" if ev.actor == 0 => {
                reached = true;
                double = first;
            }
            "dahai" if ev.actor == 0 => {
                first = false;
                temporary = false;
                own_furiten |= waiting.is_some();
            }
            "dahai" | "kakan" | "ankan" => {
                if ev.kind != "dahai" {
                    first = false;
                }
                let Some(t) = waiting else { continue };
                if ev.actor == 0 || own_furiten {
                    continue;
                }
                if ev.kind == "ankan" {
                    // A closed kan offers ron only to thirteen orphans.
                    let mut completed = hand.hand.clone();
                    completed.add(t);
                    if !is_kokushi(&completed) {
                        continue;
                    }
                }
                if reached {
                    permanent = true;
                } else {
                    temporary = true;
                }
            }
            "chi" | "pon" | "daiminkan" => first = false,
            _ => {}
        }
    }
    (temporary, permanent, double)
}

fn value(hand: &HandEvaluator, id: u8, dora: &[u8], base: &Conditions, tsumo: bool) -> Value {
    let conditions = Conditions { tsumo, ..base.clone() };
    let win = hand.calc(id, dora.to_vec(), vec![], Some(conditions));
    if !win.is_win {
        return Value::Null;
    }
    let points = if !tsumo {
        win.ron_agari
    } else if base.player_wind == Wind::East {
        win.tsumo_agari_ko * 3
    } else {
        win.tsumo_agari_ko * 2 + win.tsumo_agari_oya
    };
    let yaku = win.yaku.iter().map(|&id| super::YAKU[id as usize]).collect::<Vec<_>>();
    json!({"han":win.han, "fu":win.fu, "yakuman":win.yakuman, "points":points, "yaku":yaku})
}

pub(super) fn evaluate(input: &str) -> Result<String, String> {
    let p: Position = serde_json::from_str(input).map_err(|e| e.to_string())?;
    let me = &p.players[0];
    if p.wind >= 4 || p.oya >= 4 || p.dora.len() > 5
        || p.hand.len() + 3 * me.melds.len() != 13 + p.slot.is_some() as usize
        || p.slot.is_some_and(|slot| slot >= p.hand.len())
    {
        return Err("听牌试算牌面无效".into());
    }
    let mut inventory = Inventory { seen: [0; 37], held: [0; 37], discarded: [false; 34] };
    let mut concealed = Vec::with_capacity(p.hand.len());
    let mut melds = Vec::with_capacity(me.melds.len());
    for (index, name) in p.hand.iter().enumerate() {
        let keep = Some(index) != p.slot;
        let id = inventory.reveal(name, keep)?;
        if keep {
            concealed.push(id);
        } else {
            inventory.discarded[usize::from(id / 4)] = true;
        }
    }
    for (seat, player) in p.players.iter().enumerate() {
        for river in &player.river {
            let id = if river.called {
                // A marked river placeholder is already counted in a meld.
                tile(&river.pai)?
            } else {
                inventory.reveal(&river.pai, false)?
            };
            if seat == 0 {
                inventory.discarded[usize::from(id / 4)] = true;
            }
        }
        for exposed in &player.melds {
            let meld = inventory.meld(exposed, seat == 0)?;
            if seat == 0 {
                melds.push(meld);
            }
        }
    }
    for name in &p.pending_ankan {
        inventory.reveal(name, false)?;
    }
    let dora = p.dora.iter().map(|t| inventory.reveal(t, false))
        .collect::<Result<Vec<_>, _>>()?;
    let hand = HandEvaluator::new(concealed, melds);
    let mut waits = hand.get_waits_u8();
    // Shape enumeration uses the concealed hand. A fixed meld can already
    // contain the remaining copies, making a fifth tile impossible.
    waits.retain(|&t| hand.full_hand.counts[usize::from(t)] < 4);
    let discarded = waits.iter().any(|&t| inventory.discarded[usize::from(t)]);
    let (old_temp, old_perm, old_double) = legacy_flags(&p.history, &waits, &hand);
    let riichi = me.riichi || me.stage || p.declare_riichi;
    let double_riichi = if me.riichi {
        me.double_riichi.unwrap_or(old_double)
    } else {
        riichi && me.river.is_empty() && p.players.iter().all(|s| s.melds.is_empty())
    };
    let permanent = me.riichi && me.riichi_furiten.unwrap_or(old_perm);
    let temporary = !permanent && p.slot.is_none() && me.temporary_furiten.unwrap_or(old_temp);
    let conditions = Conditions {
        riichi, double_riichi,
        player_wind: Wind::from((4 - p.oya) % 4),
        round_wind: Wind::from(p.wind),
        ..Default::default()
    };
    let mut rows = Vec::with_capacity(waits.len());
    for t in waits {
        let mut add = |id: u8| {
            let i = bucket(id);
            if inventory.held[i] < copies(id) {
                rows.push(json!({
                    "pai":tid_to_mjai(id),
                    "unseen":copies(id) - inventory.seen[i],
                    "discarded":inventory.discarded[usize::from(t)],
                    "ron":value(&hand, id, &dora, &conditions, false),
                    "tsumo":value(&hand, id, &dora, &conditions, true),
                }));
            }
        };
        if matches!(t, 4 | 13 | 22) {
            add(t * 4 + 1);
        }
        add(t * 4);
    }
    Ok(json!({
        "riichi":riichi, "furiten":discarded || permanent || temporary,
        "temporaryFuriten":temporary, "riichiFuriten":permanent, "waits":rows,
    }).to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    const PINFU: &str = "2m 3m 4m 4p 5p 6p 7s 8s 9s 2s 3s W W";
    const KANCHAN: &str = "1m 2m 3m 4p 5p 6p 7s 8s 9s 4s 6s E E";

    fn position(hand: &str) -> Value {
        json!({
            "players":vec![json!({"river":[], "melds":[]}); 4],
            "hand":hand.split_whitespace().collect::<Vec<_>>(),
            "wind":0, "oya":3, "dora":["1p"],
        })
    }

    fn score(p: &Value) -> Value {
        serde_json::from_str(&evaluate(&p.to_string()).unwrap()).unwrap()
    }

    #[test]
    fn pinfu_scores_both_sides_and_separates_dealer_payments() {
        let mut p = position(PINFU);
        let result = score(&p);
        let waits = result["waits"].as_array().unwrap();
        assert_eq!(waits.len(), 2);
        assert_eq!(waits[0]["pai"], "1s");
        assert_eq!(waits[1]["pai"], "4s");
        for row in waits {
            assert_eq!(row["unseen"], 4);
            assert_eq!(row["ron"], json!({
                "han":1, "fu":30, "yakuman":false, "points":1000, "yaku":["平和"],
            }));
            assert_eq!(row["tsumo"]["han"], 2);
            assert_eq!(row["tsumo"]["fu"], 20);
            assert_eq!(row["tsumo"]["points"], 1500);
        }
        p["oya"] = json!(0);
        let dealer = score(&p);
        assert_eq!(dealer["waits"][0]["ron"]["points"], 1500);
        assert_eq!(dealer["waits"][0]["tsumo"]["points"], 2100);
    }

    #[test]
    fn neither_red_nor_visible_dora_supplies_a_yaku() {
        let mut p = position(KANCHAN);
        p["dora"] = json!(["4s"]);
        let result = score(&p);
        let rows = &result["waits"];
        assert_eq!(rows[0]["pai"], "5s");
        assert_eq!(rows[1]["pai"], "5sr");
        assert_eq!(rows[0]["unseen"], 3);
        assert_eq!(rows[1]["unseen"], 1);
        for i in 0..2 {
            assert!(rows[i]["ron"].is_null());
            assert_eq!(rows[i]["tsumo"]["han"], i + 2);
            assert_eq!(rows[i]["tsumo"]["fu"], 30);
        }
        p["hand"].as_array_mut().unwrap().drain(..3);
        p["players"][0]["melds"] = json!([{
            "type":"chi", "tiles":["1m","2m","3m"], "called":"2m", "target":3,
        }]);
        let open = score(&p);
        assert_eq!(open["waits"].as_array().unwrap().len(), 2);
        for i in 0..2 {
            assert!(open["waits"][i]["ron"].is_null());
            assert!(open["waits"][i]["tsumo"].is_null());
        }
    }

    #[test]
    fn seven_pairs_and_thirteen_sided_kokushi() {
        let seven = score(&position("1m 1m 9m 9m 1p 1p 9p 9p 4s 4s E E C"));
        let row = &seven["waits"][0];
        assert_eq!(row["pai"], "C");
        assert_eq!(row["unseen"], 3);
        assert_eq!(row["ron"]["han"], 2);
        assert_eq!(row["ron"]["fu"], 25);
        assert_eq!(row["ron"]["points"], 1600);
        assert_eq!(row["tsumo"]["han"], 3);
        assert_eq!(row["tsumo"]["fu"], 25);
        let kokushi = score(&position("1m 9m 1p 9p 1s 9s E S W N P F C"));
        assert_eq!(kokushi["waits"].as_array().unwrap().len(), 13);
        for row in kokushi["waits"].as_array().unwrap() {
            assert_eq!(row["ron"]["han"], 26);
            assert_eq!(row["ron"]["yakuman"], true);
            assert_eq!(row["tsumo"]["points"], 64000);
        }
    }

    #[test]
    fn physical_discard_preserves_red_and_clears_only_temporary_furiten() {
        let mut p = position("1m 2m 3m 4p 5p 5pr 6p 7s 8s 9s 4s 6s E E");
        p["players"][0]["temporaryFuriten"] = json!(true);
        p["slot"] = json!(4);
        let keep_red = score(&p);
        assert_eq!(keep_red["furiten"], false);
        assert_eq!(keep_red["waits"][0]["tsumo"]["han"], 2);
        p["slot"] = json!(5);
        assert_eq!(score(&p)["waits"][0]["tsumo"]["han"], 1);
        p["players"][0]["riichi"] = json!(true);
        p["players"][0]["riichiFuriten"] = json!(true);
        let passed = score(&p);
        assert_eq!(passed["furiten"], true);
        assert_eq!(passed["temporaryFuriten"], false);
        assert_eq!(passed["riichiFuriten"], true);
        assert_eq!(passed["waits"][0]["ron"]["yaku"], json!(["立直"]));
    }

    #[test]
    fn projected_discard_counts_once_and_makes_both_fives_furiten() {
        let mut p = position(KANCHAN);
        p["hand"].as_array_mut().unwrap().push(json!("5sr"));
        p["slot"] = json!(13);
        let result = score(&p);
        assert_eq!(result["furiten"], true);
        assert_eq!(result["waits"][0]["unseen"], 3);
        assert_eq!(result["waits"][1]["unseen"], 0);
        assert_eq!(result["waits"][0]["discarded"], true);
        assert_eq!(result["waits"][1]["discarded"], true);
    }

    #[test]
    fn called_away_discard_and_indicator_exhaust_one_side_but_block_both() {
        let mut p = position(PINFU);
        p["players"][1]["melds"] = json!([{
            "type":"pon", "tiles":["1s","1s","1s"], "target":0, "called":"1s",
        }]);
        p["dora"] = json!(["1s"]);
        let r = score(&p);
        assert_eq!(r["furiten"], true);
        assert_eq!(r["waits"][0]["discarded"], true);
        assert_eq!(r["waits"][0]["unseen"], 0);
        assert_eq!(r["waits"][1]["discarded"], false);
        assert_eq!(r["waits"][1]["unseen"], 4);
        assert_eq!(r["waits"][1]["ron"]["han"], 2);
        p["players"][0]["river"] = json!([{"pai":"1s", "called":true}]);
        assert_eq!(score(&p), r);
    }

    #[test]
    fn seat_and_round_winds_use_the_actual_dealer_and_hand() {
        let mut p = position("1m 2m 3m 4p 5p 6p 7s 8s 9s E");
        p["players"][0]["melds"] = json!([{
            "type":"pon", "tiles":["S","S","S"], "target":3, "called":"S",
        }]);
        assert_eq!(score(&p)["waits"][0]["ron"]["yaku"], json!(["自风牌"]));
        p["oya"] = json!(2);
        assert!(score(&p)["waits"][0]["ron"].is_null());
        p["wind"] = json!(1);
        assert_eq!(score(&p)["waits"][0]["ron"]["yaku"], json!(["场风牌"]));
        p["oya"] = json!(3);
        assert_eq!(score(&p)["waits"][0]["ron"]["han"], 2);
    }

    #[test]
    fn kan_keeps_four_bonus_tiles_and_only_closed_kan_keeps_menzen() {
        let mut p = position("4p 5p 6p 7s 8s 9s 4s 6s E E");
        p["dora"] = json!(["C"]);
        for kind in ["ankan", "daiminkan", "kakan"] {
            p["players"][0]["melds"] = json!([{
                "type":kind, "tiles":["P","P","P","P"],
            }]);
            let result = score(&p);
            let ordinary = &result["waits"][0];
            assert_eq!(ordinary["ron"]["han"], 5);
            assert_eq!(ordinary["ron"]["fu"], if kind == "ankan" { 70 } else { 40 });
            assert_eq!(ordinary["tsumo"]["han"], if kind == "ankan" { 6 } else { 5 });
        }
        let mut impossible = position("1m 2m 3m 4p 5p 6p 7s 8s 9s 1s");
        impossible["players"][0]["melds"] = json!([{"type":"pon", "tiles":["1s","1s","1s"]}]);
        assert_eq!(score(&impossible)["waits"], json!([]));
    }

    #[test]
    fn older_masked_decisions_restore_double_riichi_and_missed_wins() {
        let mut p = position(PINFU);
        p["history"] = json!([
            {"type":"dahai","actor":0,"pai":"C"},
            {"type":"dahai","actor":1,"pai":"4s"},
        ]);
        assert_eq!(score(&p)["temporaryFuriten"], true);
        p["players"][0]["riichi"] = json!(true);
        p["history"].as_array_mut().unwrap().insert(0, json!({"type":"reach","actor":0}));
        p["history"].as_array_mut().unwrap().push(json!({"type":"dahai","actor":0,"pai":"9p"}));
        let r = score(&p);
        assert_eq!(r["riichiFuriten"], true);
        assert_eq!(r["temporaryFuriten"], false);
        assert_eq!(r["waits"][1]["ron"]["han"], 3);
        assert!(r["waits"][1]["ron"]["yaku"].as_array().unwrap().contains(&json!("双立直")));
        p["history"].as_array_mut().unwrap().push(json!({"type":"dahai","actor":0,"pai":"1s"}));
        assert_eq!(score(&p)["riichiFuriten"], true);
    }

    #[test]
    fn closed_kan_is_not_a_missed_ron_except_for_kokushi() {
        let mut p = position(PINFU);
        p["history"] = json!([{"type":"ankan","actor":2,"pai":"1s"}]);
        assert_eq!(score(&p)["temporaryFuriten"], false);
        let mut orphans = position("1m 1m 9m 1p 9p 9s E S W N P F C");
        orphans["pendingAnkan"] = json!(["1s","1s","1s","1s"]);
        let pending = score(&orphans);
        assert_eq!(pending["waits"][0]["pai"], "1s");
        assert_eq!(pending["waits"][0]["unseen"], 0);
        assert_eq!(pending["temporaryFuriten"], false);
        orphans["history"] = p["history"].clone();
        assert_eq!(score(&orphans)["temporaryFuriten"], true);
    }

    #[test]
    fn malformed_tiles_and_out_of_range_slots_are_rejected() {
        let mut p = position(PINFU);
        p["hand"][0] = json!("?");
        assert!(evaluate(&p.to_string()).is_err());
        let mut p = position(KANCHAN);
        p["hand"].as_array_mut().unwrap().push(json!("C"));
        p["slot"] = json!(14);
        assert!(evaluate(&p.to_string()).is_err());
        p["slot"] = json!(13);
        p["players"][2]["river"] = json!([{"pai":"5pr"}, {"pai":"5pr"}]);
        assert!(evaluate(&p.to_string()).is_err());
    }
}
