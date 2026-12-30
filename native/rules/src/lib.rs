//! Independent four-player matches. A seed, format and decisions suffice for
//! replay with this engine version. No hidden hands or wall are saved.
use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};

use jni::{JNIEnv, objects::{JObject, JString}, sys::{jlong, jstring}};
use riichienv_core::{
    action::{Action, ActionType::*},
    parser::tid_to_mjai,
    rule::GameRule,
    shanten::calculate_shanten,
    state::{GameState, legal_actions::GameStateLegalActions},
};
use serde::Deserialize;
use serde_json::{Value, json};

mod waits;

type Batch = Vec<i32>;
type Offers = [Vec<Action>; 4];

const TONPUSEN: u8 = 1;
const HANCHAN: u8 = 2;

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "lowercase")]
enum Request {
    New {
        seed: u64,
        #[serde(default)] history: Vec<Batch>,
        #[serde(default)] south: bool,
        #[serde(default, rename = "originSeat")] origin: usize,
    },
    Step { choices: Batch },
    View { seat: usize },
}

struct Table {
    // Absolute seat corresponding to player zero in a local save. The
    // underlying engine always keeps the original deal and seat priority.
    origin: usize,
    live: GameState,
    offers: Offers,
    // RiichiEnv automatically deals again. Keep the previous table on screen
    // until the client acknowledges settlement with an empty decision batch.
    finished: Option<GameState>,
    initial_scores: [i32; 4],
}

fn scores(s: &GameState) -> [i32; 4] {
    s.players.each_ref().map(|p| p.score)
}

fn offers(s: &GameState) -> Offers {
    std::array::from_fn(|seat| {
        if !s.active_players.contains(&(seat as u8)) || s.is_done {
            return vec![];
        }
        let mut legal = s._get_legal_actions_internal(seat as u8);
        legal.sort_by(|a, b| {
            (a.action_type as i32, a.tile, &a.consume_tiles)
                .cmp(&(b.action_type as i32, b.tile, &b.consume_tiles))
        });
        // Physical copies can give the same open meld. Keep red-five choices
        // distinct, and keep every discard slot for touch and tsumogiri.
        let mut seen = std::collections::HashSet::new();
        legal.retain(|a| !matches!(a.action_type, Chi | Pon | Daiminkan)
            || seen.insert(a.to_mjai()));
        legal
    })
}

impl Table {
    fn new(seed: u64, south: bool) -> Self {
        let mode = if south { HANCHAN } else { TONPUSEN };
        let mut live = GameState::new(mode, false, Some(seed), 0, GameRule::default_mjsoul());
        live.validate_actions = true;
        Self {
            origin: 0,
            offers: offers(&live),
            finished: None,
            initial_scores: scores(&live),
            live,
        }
    }

    fn step(&mut self, choices: &[i32]) -> Result<(), String> {
        if self.live.is_done {
            return Err("对局已结束".into());
        }
        if self.finished.is_some() {
            if !choices.is_empty() {
                return Err("请先确认本局结算".into());
            }
            self.initial_scores = scores(&self.live);
            self.finished = None;
            self.offers = offers(&self.live);
            return Ok(());
        }
        if choices.len() != 4 {
            return Err("需要四个座位的动作".into());
        }
        let mut batch = HashMap::new();
        for (i, legal) in self.offers.iter().enumerate() {
            let choice = choices[(i + 4 - self.origin) % 4];
            if legal.is_empty() && choice == -1 {
                continue;
            }
            let action = legal.get(choice as usize)
                .ok_or_else(|| format!("座位 {i} 的动作无效"))?;
            batch.insert(i as u8, action.clone());
        }
        if batch.is_empty() {
            return Err("没有待执行动作".into());
        }

        // Work on a copy without duplicating the growing event journal. The
        // original state remains usable if the engine rejects the batch.
        let logs = std::mem::take(&mut self.live.mjai_log);
        let views = std::mem::take(&mut self.live.mjai_log_per_player);
        let mut next = self.live.clone();
        self.live.mjai_log = logs;
        self.live.mjai_log_per_player = views;
        next.step(&batch);
        if let Some(error) = next.last_error.take() {
            return Err(error);
        }

        let advanced = next.wall.hand_index != self.live.wall.hand_index;
        let finished = if advanced {
            // Replay just the last move to retain the old hand and win details.
            // Use the match's actual events below, since single-hand mode
            // would add a spurious end_game. Keep the next deal separate.
            let mut end = self.live.clone();
            end.game_mode = 0;
            end.skip_mjai_logging = true;
            end.step(&batch);
            if !end.is_done || scores(&end) != scores(&next)
                || end.riichi_sticks != next.riichi_sticks
            {
                return Err("局末点数校验失败".into());
            }
            let split = next.kyoku_start_event_counts;
            // RiichiEnv pushes one masked event per seat for each public event.
            end.mjai_log.extend(next.mjai_log.drain(..split[0]));
            for i in 0..4 {
                end.mjai_log_per_player[i].extend(next.mjai_log_per_player[i].drain(..split[i]));
            }
            next.kyoku_start_event_counts = [0; 4];
            Some(end)
        } else {
            std::mem::swap(&mut next.mjai_log, &mut self.live.mjai_log);
            next.mjai_log.append(&mut self.live.mjai_log);
            for i in 0..4 {
                let old = &mut self.live.mjai_log_per_player[i];
                let new = &mut next.mjai_log_per_player[i];
                std::mem::swap(old, new);
                new.append(old);
            }
            None
        };
        self.offers = if advanced { Default::default() } else { offers(&next) };
        self.finished = finished;
        self.live = next;
        Ok(())
    }

    #[cfg(test)]
    fn view(&self) -> Value {
        serde_json::from_str(&self.snapshot()).expect("valid JNI snapshot")
    }

    fn snapshot(&self) -> String {
        self.snapshot_for(self.origin, false)
    }

    fn snapshot_for(&self, origin: usize, only_self: bool) -> String {
        // Only live retains the match mode during a single-hand settlement.
        let south = self.live.game_mode == HANCHAN;
        let s = self.finished.as_ref().unwrap_or(&self.live);
        let result = if s.is_done {
            let mut result = settlement(s, self.initial_scores);
            orient(&mut result, origin);
            for win in result["wins"].as_array_mut().unwrap() {
                orient(win, origin);
            }
            result
        } else {
            Value::Null
        };
        let hands = std::array::from_fn::<_, 4, _>(|i| {
            if only_self && i != origin { return vec![]; }
            let mut ids = s.players[i].hand.clone();
            ids.sort_by_key(|&tile| (Some(tile) == s.drawn_tile, tile));
            ids
        });
        let legal: [Vec<Value>; 4] = std::array::from_fn(|local| {
            if only_self && local != 0 { return vec![]; }
            let i = (origin + local) % 4;
            self.offers[i].iter().map(|a| {
                let mut v: Value = serde_json::from_str(&a.to_mjai()).expect("engine action");
                v["actor"] = json!(i);
                match a.action_type {
                    Discard => {
                        v["index"] = json!(hands[i].iter().position(|&t| Some(t) == a.tile));
                        // The AI selects the physical draw. The public log can
                        // still mask the dealer's first discard as tedashi.
                        v["tsumogiri"] = json!(a.tile == s.drawn_tile);
                    }
                    Chi | Pon | Daiminkan => v["target"] = json!(s.last_discard.map(|x| x.0)),
                    _ => {}
                }
                orient(&mut v, origin);
                v
            }).collect()
        });
        let fallback: [i32; 4] = std::array::from_fn(|local| {
            if only_self && local != 0 { return -1; }
            let i = (origin + local) % 4;
            choose(&self.offers[i], &hands[i])
        });
        let called: Vec<u8> = s.players.iter().flat_map(|p| &p.melds)
            .filter_map(|m| m.called_tile).collect();
        let mut players = s.players.each_ref().map(|p| {
            let mut reach = false;
            let mut river = vec![];
            for (i, &tile) in p.discards.iter().enumerate() {
                reach |= p.discard_is_riichi[i];
                if called.contains(&tile) {
                    continue;
                }
                river.push(json!({"pai":tid_to_mjai(tile), "reach":reach,
                    "tsumogiri":!p.discard_from_hand[i]}));
                reach = false;
            }
            let melds = p.melds.iter().map(|m| {
                let mut meld = json!({
                    "type":format!("{:?}",m.meld_type).to_lowercase(), "tiles":names(&m.tiles),
                    "target":m.from_who, "called":m.called_tile.map(tid_to_mjai)
                });
                orient(&mut meld, origin);
                meld
            }).collect::<Vec<_>>();
            json!({"score":p.score, "count":p.hand.len(), "riichi":p.riichi_declared,
                "stage":p.riichi_stage, "river":river, "melds":melds})
        });
        // Missed wins are private. Only the human seat can inspect its own
        // status; no opponent flags enter an observation or a replay.
        players.rotate_left(origin);
        let me = &s.players[origin];
        if !me.discards.is_empty() || me.missed_agari_doujun || me.riichi_declared {
            // An untouched deal has no such state. Preserve the original
            // opening snapshot used by the first generation of saved games.
            players[0]["temporaryFuriten"] = json!(me.missed_agari_doujun && !me.missed_agari_riichi);
            players[0]["riichiFuriten"] = json!(me.missed_agari_riichi);
            players[0]["doubleRiichi"] = json!(me.double_riichi_declared);
        }
        let mut view = json!({
            "wind":s.round_wind, "kyoku":s.kyoku_idx + 1, "oya":s.oya, "honba":s.honba,
            "sticks":s.riichi_sticks, "left":s.wall.drawable_count, "turn":s.current_player,
            "dora":names(&s.wall.dora_indicators), "hand":names(&hands[origin]),
            "drawn":s.drawn_tile.is_some_and(|t| hands[origin].contains(&t)),
            "players":players, "legal":legal, "fallback":fallback,
            "south":south, "done":self.live.is_done, "result":result,
        });
        orient(&mut view, origin);
        if only_self || origin != 0 {
            view["originSeat"] = json!(origin);
        }
        if let Some(reach) = self.offers[origin].iter().find(|a| a.action_type == Riichi) {
            // Preview only. A cancelled selection must not emit a reach event
            // or affect replay. Use the same rule engine as the committed move.
            let mut preview = s.clone();
            preview.skip_mjai_logging = true;
            preview.step(&HashMap::from([(origin as u8, reach.clone())]));
            let choices = preview._get_legal_actions_internal(origin as u8);
            let indices: Vec<usize> = hands[origin].iter().enumerate()
                .filter(|&(_, &t)| choices.iter().any(|a| a.action_type == Discard && a.tile == Some(t)))
                .map(|(i, _)| i)
                .collect();
            view["reachDiscards"] = json!(indices);
        }
        // RiichiEnv has already serialized every masked event with serde_json.
        // Leave the common unrotated path verbatim. LAN frames read just
        // one masked log, never the unmasked log or another player's events.
        let mut out = view.to_string();
        let closing = out.pop();
        debug_assert_eq!(closing, Some('}'));
        out.push_str(r#","events":["#);
        for i in 0..4 {
            if i != 0 {
                out.push(',');
                if only_self {
                    out.push_str("[]");
                    continue;
                }
            }
            let seat = (origin + i) % 4;
            let log = &s.mjai_log_per_player[seat];
            out.push_str(r#"[{"type":"start_game","id":"#);
            out.push(char::from(b'0' + i as u8));
            // Keep legacy east observations byte-identical for saved reviews.
            if south {
                out.push_str(r#","south":true"#);
            }
            out.push('}');
            for event in &log[s.kyoku_start_event_counts[seat]..] {
                out.push(',');
                if origin == 0 {
                    out.push_str(event);
                } else {
                    let mut event: Value = serde_json::from_str(event).expect("engine event");
                    orient(&mut event, origin);
                    out.push_str(&event.to_string());
                }
            }
            out.push(']');
        }
        out.push_str("]}");
        out
    }
}

// Rotate seat references and seat-indexed values only. The hand number,
// wind, action order, winner order and physical discard slots never rotate.
fn orient(record: &mut Value, origin: usize) {
    if origin == 0 { return; }
    for (key, value) in record.as_object_mut().expect("board record") {
        match key.as_str() {
            "actor" | "target" | "oya" | "turn" => {
                if let Some(seat @ 0..=3) = value.as_u64() {
                    *value = json!((seat as usize + 4 - origin) % 4);
                }
            }
            "tehais" | "scores" | "deltas" | "before" | "riichiPaid" | "drawDeltas" | "finalDeposits" => {
                value.as_array_mut().expect("four seats").rotate_left(origin);
            }
            _ => {}
        }
    }
}

fn names(ids: &[u8]) -> Vec<String> {
    ids.iter().copied().map(tid_to_mjai).collect()
}

fn choose(legal: &[Action], hand: &[u8]) -> i32 {
    for kind in [Tsumo, Ron, Riichi, Ankan, Kakan, Pass] {
        if let Some(i) = legal.iter().position(|a| a.action_type == kind) {
            return i as i32;
        }
    }
    legal.iter().enumerate().filter(|(_, a)| a.action_type == Discard)
        .min_by_key(|(_, a)| {
            let rest: Vec<u32> = hand.iter().copied().filter(|&t| Some(t) != a.tile)
                .map(u32::from).collect();
            let t = a.tile.expect("discard tile");
            let centrality = if t >= 108 { 0 } else { 5 - (t / 4 % 9).abs_diff(4) };
            (calculate_shanten(&rest), matches!(t, 16 | 52 | 88), centrality)
        })
        .map_or(-1, |(i, _)| i as i32)
}

// RiichiEnv uses Mahjong Soul yaku IDs (46 is unassigned).
const YAKU: [&str; 51] = [
    "", "门前清自摸和", "立直", "抢杠", "岭上开花", "海底摸月", "河底捞鱼",
    "役牌 白", "役牌 发", "役牌 中", "自风牌", "场风牌", "断幺九", "一杯口", "平和",
    "混全带幺九", "一气通贯", "三色同顺", "双立直", "三色同刻", "三杠子", "对对和",
    "三暗刻", "小三元", "混老头", "七对子", "纯全带幺九", "混一色", "二杯口",
    "清一色", "一发", "宝牌", "赤宝牌", "里宝牌", "拔北宝牌", "天和", "地和",
    "大三元", "四暗刻", "字一色", "绿一色", "清老头", "国士无双", "小四喜",
    "四杠子", "九莲宝灯", "", "纯正九莲宝灯", "四暗刻单骑", "国士无双十三面", "大四喜",
];

fn settlement(s: &GameState, before: [i32; 4]) -> Value {
    let mut wins = vec![];
    let mut reason = "";
    let mut deposits_before = 0;
    let mut riichi_paid = [0i32; 4];
    let mut draw_deltas = [0i32; 4];
    let mut end_game = false;
    for line in &s.mjai_log_per_player[0][s.kyoku_start_event_counts[0]..] {
        let ev: Value = serde_json::from_str(line).expect("engine event");
        if ev["type"] == "start_kyoku" {
            deposits_before = ev["kyotaku"].as_i64().expect("initial sticks") as i32 * 1000;
        } else if ev["type"] == "reach_accepted" {
            // A ron on the declaration tile never produces this event.
            riichi_paid[ev["actor"].as_u64().expect("declarer") as usize] += 1000;
        } else if ev["type"] == "end_game" {
            end_game = true;
        } else if ev["type"] == "hora" {
            // Actual transfers include honba and any liability payments.
            // Only the awarded pot comes from outside the four seat balances.
            let payments: [i32; 4] = serde_json::from_value(ev["deltas"].clone())
                .expect("four hora balances");
            let deposits = payments.iter().sum::<i32>();
            let actor = ev["actor"].as_u64().expect("winner") as u8;
            let win = &s.win_results[&actor];
            let yaku = win.yaku.iter().map(|&id| YAKU[id as usize]).collect::<Vec<_>>();
            // Only an actual winner reveals tiles. For tsumo the drawn copy
            // is in the hand; for ron (including chankan) it belongs to target.
            let tile = if ev["target"] == actor {
                s.drawn_tile.expect("winning draw")
            } else {
                s.last_discard.expect("winning discard or robbed kan").1
            };
            let mut concealed = s.players[actor as usize].hand.clone();
            concealed.retain(|&t| t != tile);
            concealed.sort_unstable();
            wins.push(json!({"actor":actor, "target":ev["target"], "han":win.han,
                "hand":names(&concealed), "pai":tid_to_mjai(tile),
                "deltas":payments, "deposits":deposits,
                "fu":win.fu, "yaku":yaku, "yakuman":win.yakuman, "ura":ev["ura_markers"]}));
        } else if ev["type"] == "ryukyoku" {
            draw_deltas = serde_json::from_value(ev["deltas"].clone())
                .expect("four draw balances");
            reason = match ev["reason"].as_str().unwrap_or_default() {
                "kyushu_kyuhai" => "九种九牌",
                "sufuurenta" => "四风连打",
                "suukansanra" => "四杠散了",
                "suucha_riichi" => "四家立直",
                "sanchaho" => "三家和了",
                "nagashimangan" => "流局满贯",
                _ => "荒牌流局",
            };
        }
    }
    let after = scores(s);
    let deltas: [i32; 4] = std::array::from_fn(|i| after[i] - before[i]);
    // On a match-ending draw RiichiEnv awards the outstanding pot AFTER
    // logging ryukyoku. Read the actual credit from the final balances, so
    // neither ties nor payments changing the leader need a second ranking.
    let mut final_deposits = [0i32; 4];
    if end_game && !reason.is_empty() {
        final_deposits = std::array::from_fn(|i| deltas[i] + riichi_paid[i] - draw_deltas[i]);
    }
    json!({"deltas":deltas,"scores":after,"wins":wins,"reason":reason,
        "before":before,"depositsBefore":deposits_before,"riichiPaid":riichi_paid,
        "drawDeltas":draw_deltas,"finalDeposits":final_deposits})
}

fn dispatch(table: &mut Option<Table>, input: &str) -> Result<String, String> {
    match serde_json::from_str(input).map_err(|e| e.to_string())? {
        Request::New { seed, history, south, origin } => {
            if origin >= 4 { return Err("座位无效".into()); }
            let mut restored = Table::new(seed, south);
            restored.origin = origin;
            for choices in history {
                restored.step(&choices)?;
            }
            *table = Some(restored);
        }
        Request::Step { choices } => {
            table.as_mut().ok_or("请先开始对局")?.step(&choices)?;
        }
        Request::View { seat } => {
            if seat >= 4 { return Err("座位无效".into()); }
            return Ok(table.as_ref().ok_or("请先开始对局")?.snapshot_for(seat, true));
        }
    }
    Ok(table.as_ref().expect("active game").snapshot())
}

// Zero belongs exclusively to Rules.request. Positive IDs are never recycled,
// so a late request cannot address another activity's match.
#[derive(Default)]
struct Registry {
    last_id: jlong,
    tables: HashMap<jlong, Option<Table>>,
    legacy: Option<Table>,
}

impl Registry {
    fn create(&mut self) -> jlong {
        let Some(id) = self.last_id.checked_add(1) else { return 0 };
        self.last_id = id;
        self.tables.insert(id, None);
        id
    }

    fn request(&mut self, id: jlong, input: &str) -> Result<String, String> {
        let table = if id == 0 {
            &mut self.legacy
        } else {
            self.tables.get_mut(&id).ok_or("对局已关闭")?
        };
        dispatch(table, input)
    }
}

static MATCHES: LazyLock<Mutex<Registry>> = LazyLock::new(|| Mutex::new(Registry::default()));

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_riichi_table_MatchRules_createTable(
    _env: JNIEnv, _object: JObject,
) -> jlong {
    MATCHES.lock().unwrap_or_else(|e| e.into_inner()).create()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_riichi_table_MatchRules_releaseTable(
    _env: JNIEnv, _object: JObject, id: jlong,
) {
    MATCHES.lock().unwrap_or_else(|e| e.into_inner()).tables.remove(&id);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_riichi_table_MatchRules_requestTable(
    env: JNIEnv, _object: JObject, id: jlong, input: JString,
) -> jstring {
    request_json(env, id, input)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_riichi_table_Rules_request(
    env: JNIEnv, _object: JObject, input: JString,
) -> jstring {
    request_json(env, 0, input)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_riichi_table_WaitEvaluator_evaluate(
    env: JNIEnv, _object: JObject, input: JString,
) -> jstring {
    json_response(env, input, waits::evaluate)
}

fn request_json(env: JNIEnv, id: jlong, input: JString) -> jstring {
    json_response(env, input, |request| {
        MATCHES.lock().unwrap_or_else(|e| e.into_inner()).request(id, request)
    })
}

fn json_response(
    mut env: JNIEnv, input: JString, run: impl FnOnce(&str) -> Result<String, String>,
) -> jstring {
    let response = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let input: String = env.get_string(&input).map_err(|e| e.to_string())?.into();
        run(&input)
    }))
    .unwrap_or_else(|_| Err("规则引擎异常，请恢复存档".into()))
    .unwrap_or_else(|message| json!({"error":message}).to_string());
    env.new_string(response).map(JString::into_raw).unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn activity_matches_and_legacy_requests_are_independent() {
        let mut registry = Registry::default();
        let first = registry.create();
        let second = registry.create();
        let start = r#"{"op":"new","seed":7}"#;
        let other = r#"{"op":"new","seed":11}"#;
        let step = r#"{"op":"step","choices":[0,-1,-1,-1]}"#;
        let mut reference = None;
        dispatch(&mut reference, start).unwrap();
        let expected = dispatch(&mut reference, step).unwrap();

        registry.request(first, start).unwrap();
        registry.request(second, other).unwrap();
        registry.request(0, other).unwrap();
        assert_eq!(registry.request(first, step).unwrap(), expected);
        registry.tables.remove(&first);
        let replacement = registry.create();
        assert_ne!(replacement, first);
        assert!(registry.request(first, start).is_err());
        assert!(registry.request(replacement, step).is_err());
        registry.request(replacement, start).unwrap();
        let legacy = registry.request(0, step).unwrap();
        assert_ne!(legacy, expected);
        assert_eq!(registry.request(second, step).unwrap(), legacy);
        assert_eq!(registry.request(replacement, step).unwrap(), expected);
    }

    #[test]
    fn invalid_choices_and_invalid_load_do_not_replace_live_table() {
        let mut t = None;
        let initial: Value = serde_json::from_str(
            &dispatch(&mut t, r#"{"op":"new","seed":7}"#).unwrap()
        ).unwrap();
        assert_eq!(initial["hand"].as_array().unwrap().len(), 14);
        assert_eq!(initial["left"], 69);
        assert_eq!(initial["south"], false);
        for bad in [
            r#"{"op":"step","choices":[]}"#,
            r#"{"op":"step","choices":[0,0,-1,-1]}"#,
            r#"{"op":"new","seed":1,"south":"true"}"#,
            r#"{"op":"new","seed":1,"history":[[123,-1,-1,-1]]}"#,
            r#"{"op":"new","seed":1,"originSeat":4}"#,
            r#"{"op":"view","seat":-1}"#,
            r#"{"op":"view","seat":4}"#,
        ] {
            assert!(dispatch(&mut t, bad).is_err());
            assert_eq!(t.as_ref().unwrap().view(), initial);
        }
    }

    #[test]
    fn lan_projections_are_read_only_and_private() {
        let mut table = None;
        assert!(dispatch(&mut table, r#"{"op":"view","seat":1}"#).is_err());
        dispatch(&mut table, r#"{"op":"new","seed":7,"south":true}"#).unwrap();
        table.as_mut().unwrap().live.players[2].missed_agari_doujun = true;
        let before = table.as_ref().unwrap().view();
        for seat in 0..4usize {
            let request = json!({"op":"view","seat":seat});
            let v: Value = serde_json::from_str(&dispatch(&mut table, &request.to_string()).unwrap()).unwrap();
            assert_eq!(v["originSeat"], seat);
            assert_eq!(v["oya"], (4 - seat) % 4);
            assert_eq!(v["turn"], v["oya"]);
            assert_eq!(v["drawn"], seat == 0);
            assert_eq!(v["hand"].as_array().unwrap().len(), if seat == 0 { 14 } else { 13 });
            assert_eq!(v["players"][0]["temporaryFuriten"] == true, seat == 2);
            assert!(v.get("seed").is_none() && v.get("wall").is_none());
            let events = &v["events"][0];
            assert_eq!(events[0], json!({"type":"start_game","id":0,"south":true}));
            assert_eq!(events[1]["tehais"][0], before["events"][seat][1]["tehais"][seat]);
            assert_eq!(events[2]["actor"], v["oya"]);
            assert_eq!(events[2]["pai"] == "?", seat != 0);
            for other in 1..4 {
                assert_eq!(events[1]["tehais"][other], json!(vec!["?"; 13]));
                assert_eq!(v["events"][other], json!([]));
                assert_eq!(v["legal"][other], json!([]));
                assert_eq!(v["fallback"][other], -1);
                assert!(v["players"][other].get("temporaryFuriten").is_none());
            }
        }
        assert_eq!(table.unwrap().view(), before);
    }

    #[test]
    fn guest_archive_and_live_projection_agree_through_settlements() {
        let mut host = Table::new(42, false);
        let mut replay = None;
        let mut request = json!({"op":"new","seed":42,"originSeat":1});
        dispatch(&mut replay, &request.to_string()).unwrap();
        let mut history = vec![];
        loop {
            let original = host.view();
            let mut local = replay.as_ref().unwrap().view();
            let frame: Value = serde_json::from_str(&host.snapshot_for(1, true)).unwrap();
            for seat in 0..4usize {
                let absolute = (seat + 1) % 4;
                assert_eq!(local["players"][seat]["score"], original["players"][absolute]["score"]);
                assert_eq!(local["fallback"][seat], original["fallback"][absolute]);
                let events = local["events"][seat].as_array().unwrap();
                assert_eq!(events[0]["id"], seat);
                assert_eq!(events[1]["oya"], local["oya"]);
                for event in events.iter().filter(|e| e["type"] == "tsumo") {
                    assert_eq!(event["pai"] == "?", event["actor"] != seat);
                }
                for action in local["legal"][seat].as_array().unwrap() {
                    assert_eq!(action["actor"], seat);
                    if seat == 0 && action["type"] == "dahai" {
                        assert_eq!(local["hand"][action["index"].as_u64().unwrap() as usize], action["pai"]);
                    }
                }
                if seat != 0 {
                    local["legal"][seat] = json!([]);
                    local["events"][seat] = json!([]);
                    local["fallback"][seat] = json!(-1);
                }
            }
            assert_eq!(frame, local);
            let mut choices: Batch = if original["result"].is_object() {
                super::scenarios::check_ledger(&frame);
                if host.live.is_done { break; }
                vec![]
            } else {
                serde_json::from_value(original["fallback"].clone()).unwrap()
            };
            host.step(&choices).unwrap();
            if !choices.is_empty() { choices.rotate_left(1); }
            replay.as_mut().unwrap().step(&choices).unwrap();
            history.push(choices);
            assert!(history.len() < 3000);
        }
        request["history"] = json!(history);
        assert_eq!(dispatch(&mut None, &request.to_string()).unwrap(), replay.unwrap().snapshot());
    }

    #[test]
    fn play_with_seat_masks_and_restore_settlements() {
        let mut wins = 0;
        for (seed, south) in [(1, false), (2, false), (3, false), (42, false), (42, true)] {
            let mut t = Table::new(seed, south);
            let mut raw = GameState::new(if south { 2 } else { 1 }, false, Some(seed), 0,
                GameRule::default_mjsoul());
            let mut history: Vec<Batch> = vec![];
            let mut reached_south = false;
            loop {
                assert!(history.len() < 3000);
                let v = t.view();
                assert_eq!(v["south"], south);
                reached_south |= v["wind"] == 1;
                for i in 0..4 {
                    let events = v["events"][i].as_array().unwrap();
                    let mut header = json!({"type":"start_game","id":i});
                    if south {
                        header["south"] = json!(true);
                    }
                    assert_eq!(events[0], header);
                    assert_eq!(events[1]["type"], "start_kyoku");
                    for j in 0..4 {
                        let hand = events[1]["tehais"][j].as_array().unwrap();
                        assert_eq!(hand.len(), 13);
                        assert!(hand.iter().all(|tile| (tile == "?") == (i != j)));
                    }
                    for e in &events[2..] {
                        assert_ne!(e["type"], "start_kyoku");
                        if e["type"] == "tsumo" {
                            assert_eq!(e["pai"] == "?", e["actor"] != i);
                        }
                    }
                }
                let choices = if v["result"].is_object() {
                    assert!(t.offers.iter().all(Vec::is_empty));
                    let mut restored = None;
                    let request = json!({"op":"new","seed":seed,"history":history,"south":south});
                    assert_eq!(dispatch(&mut restored, &request.to_string()).unwrap(), t.snapshot());
                    let result = &v["result"];
                    super::scenarios::check_ledger(&v);
                    if seed <= 2 {
                        eprintln!("fallback seed={seed} batches={} wind={} kyoku={} honba={} result={}",
                            history.len(), v["wind"], v["kyoku"], v["honba"], result);
                    }
                    wins += result["wins"].as_array().unwrap().len();
                    if t.live.is_done {
                        assert!(!south || reached_south);
                        if seed == 42 && !south {
                            // The original built-in example, including settlement confirmations.
                            assert_eq!(history.len(), 252);
                        }
                        assert_eq!(v["events"][0].as_array().unwrap().last().unwrap()["type"], "end_game");
                        assert_eq!(scores(&t.live).iter().sum::<i32>(), 100000);
                        break;
                    }
                    assert_eq!(v["events"][0].as_array().unwrap().last().unwrap()["type"], "end_kyoku");
                    vec![]
                } else {
                    for a in v["legal"][0].as_array().unwrap() {
                        if a["type"] == "dahai" {
                            assert_eq!(v["hand"][a["index"].as_u64().unwrap() as usize], a["pai"]);
                        }
                    }
                    let mut choices: Batch = serde_json::from_value(v["fallback"].clone()).unwrap();
                    if seed == 3 {
                        for (i, actions) in t.offers.iter().enumerate() {
                            if let Some(j) = actions.iter().position(|a| matches!(a.action_type, Pon | Chi | Daiminkan)) {
                                choices[i] = j as i32;
                            }
                        }
                    }
                    choices
                };
                // Drive a second unmodified match, with no journal
                // trimming, no settlement pauses and no replay of the last step.
                let starts = raw.kyoku_start_event_counts;
                if !choices.is_empty() {
                    let mut actions = HashMap::new();
                    for (i, &choice) in choices.iter().enumerate() {
                        assert_eq!(choice >= 0, raw.active_players.contains(&(i as u8)));
                        if choice >= 0 {
                            let action = t.offers[i][choice as usize].clone();
                            assert!(raw._get_legal_actions_internal(i as u8).contains(&action));
                            actions.insert(i as u8, action);
                        }
                    }
                    raw.step(&actions);
                    assert!(raw.last_error.is_none());
                }
                t.step(&choices).unwrap();
                let shown = t.finished.as_ref().unwrap_or(&t.live);
                assert_eq!(scores(shown), scores(&raw));
                assert_eq!(t.live.wall.tiles, raw.wall.tiles);
                assert_eq!(t.live.is_done, raw.is_done);
                for i in 0..4 {
                    let end = if t.finished.is_some() {
                        raw.kyoku_start_event_counts[i]
                    } else {
                        raw.mjai_log_per_player[i].len()
                    };
                    assert_eq!(
                        shown.mjai_log_per_player[i][shown.kyoku_start_event_counts[i]..],
                        raw.mjai_log_per_player[i][starts[i]..end]
                    );
                }
                history.push(choices);
            }
        }
        assert!(wins > 0);
    }
}

#[cfg(test)]
mod scenarios;
