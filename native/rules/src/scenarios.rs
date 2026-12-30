use super::*;
use riichienv_core::action::ActionType;

// Specify a few wall positions, dealing four tiles at a time, then one each.
// Fill the rest from the same 136-tile set to keep physical IDs unique.
fn deal(hands: [&[u8]; 4], draws: &[u8]) -> Table {
    deal_with_pot(hands, draws, 0, 0)
}

fn deal_with_pot(hands: [&[u8]; 4], draws: &[u8], honba: u8, sticks: u32) -> Table {
    let mut wall: Vec<u8> = (0..136).collect();
    let mut place = |index, tile| {
        let from = wall.iter().position(|&x| x == tile).unwrap();
        wall.swap(index, from);
    };
    for (i, hand) in hands.iter().enumerate() {
        for (j, &tile) in hand.iter().enumerate() {
            let pos = if j == 12 { 48 + i } else { 16 * (j / 4) + i * 4 + j % 4 };
            place(pos, tile);
        }
    }
    for (i, &tile) in draws.iter().enumerate() {
        place(52 + i, tile);
    }
    let mut t = Table::new(1, false);
    t.live.reset();
    let mut starting = vec![25000; 4];
    starting[3] -= 1000 * sticks as i32;
    t.live._initialize_round(0, 0, honba, sticks, Some(wall), Some(starting));
    t.initial_scores = scores(&t.live);
    t.offers = offers(&t.live);
    t
}

fn index(t: &Table, seat: usize, kind: ActionType) -> i32 {
    t.offers[seat].iter().position(|a| a.action_type == kind).unwrap() as i32
}

fn discard_draw(t: &mut Table, seat: usize) {
    let mut choices = [-1; 4];
    choices[seat] = t.offers[seat].iter()
        .position(|a| a.action_type == Discard && a.tile == t.live.drawn_tile).unwrap() as i32;
    t.step(&choices).unwrap();
}

fn pass_claims(t: &mut Table) {
    if t.live.phase == riichienv_core::action::Phase::WaitResponse && t.finished.is_none() {
        let choices: [i32; 4] = std::array::from_fn(|i| {
            if t.offers[i].is_empty() { -1 } else { index(t, i, Pass) }
        });
        t.step(&choices).unwrap();
    }
}

fn wait_preview(v: &Value, slot: Option<usize>, declare: bool) -> Value {
    let public = json!({
        "hand": v["hand"], "players": v["players"], "dora": v["dora"],
        "oya": v["oya"], "wind": v["wind"], "slot":slot, "declareRiichi":declare,
    });
    serde_json::from_str(&waits::evaluate(&public.to_string()).unwrap()).unwrap()
}

#[test]
fn reach_preview_is_reversible_and_matches_the_committed_stage() {
    // 123m 123p 123s 789s E + C. Either singleton can be discarded.
    let hand = [0, 4, 8, 36, 40, 44, 72, 76, 80, 96, 100, 104, 108];
    let mut t = deal([&hand, &[], &[], &[]], &[132]);
    let before = t.view();
    assert_eq!(before["reachDiscards"], json!([12, 13]));
    let preview = wait_preview(&before, Some(13), true);
    assert_eq!(preview["riichi"], true);
    assert!(preview["waits"][0]["ron"]["yaku"].as_array().unwrap().contains(&json!("双立直")));
    assert_eq!(before, t.view());
    assert!(!t.live.players[0].riichi_stage);
    t.step(&[index(&t, 0, Riichi), -1, -1, -1]).unwrap();
    let staged = t.view();
    assert_eq!(wait_preview(&staged, Some(13), false), preview);
    assert!(staged.get("reachDiscards").is_none());
    assert_eq!(staged["players"][0]["stage"], true);
    assert_eq!(staged["players"][0]["score"], 25000);
    assert_eq!(staged["legal"][0].as_array().unwrap().len(), 2);
    for i in 0..2 {
        assert_eq!(staged["legal"][0][i]["index"], before["reachDiscards"][i]);
        assert_eq!(staged["legal"][0][i]["tsumogiri"], i == 1);
    }
    discard_draw(&mut t, 0);
    pass_claims(&mut t);
    let v = t.view();
    assert_eq!(v["players"][0]["doubleRiichi"], true);
    assert_eq!(wait_preview(&v, None, false), preview);
    assert_eq!(v["players"][0]["river"][0]["reach"], true);
    assert_eq!(v["players"][0]["river"][0]["tsumogiri"], false);
    assert_eq!(v["players"][0]["score"], 24000);
    assert_eq!(v["sticks"], 1);
}

fn pinfu_deal(draws: &[u8]) -> Table {
    // Seat zero has 234m 456p 789s 23s WW.
    let hand = [4, 8, 12, 48, 53, 56, 96, 100, 104, 76, 80, 116, 117];
    deal([&hand, &[], &[], &[]], draws)
}

#[test]
fn public_wait_projection_matches_real_ron_and_leaves_the_table_untouched() {
    let mut t = pinfu_deal(&[132, 72, 120, 128, 64]);
    let before = t.view();
    let preview = wait_preview(&before, Some(13), false);
    assert_eq!(before, t.view());
    assert_eq!(preview["waits"][0]["pai"], "1s");
    assert_eq!(preview["waits"][1]["pai"], "4s");
    // Seat one's hand and a future draw are invisible to the projection.
    let mut other = before.clone();
    other["players"][1]["hand"] = json!(["1s","1s","1s","1s"]);
    other["events"][2] = json!([{"type":"tsumo","actor":2,"pai":"1s"}]);
    other["wall"] = json!(["4s"]);
    other["ura"] = json!(["1s"]);
    assert_eq!(wait_preview(&other, Some(13), false), preview);
    discard_draw(&mut t, 0);
    pass_claims(&mut t);
    assert_eq!(wait_preview(&t.view(), None, false), preview);
    discard_draw(&mut t, 1);
    let pending = wait_preview(&t.view(), None, false);
    assert_eq!(pending["furiten"], false);
    assert_eq!(pending["waits"][0]["unseen"].as_i64().unwrap() + 1,
        preview["waits"][0]["unseen"].as_i64().unwrap());
    let choices: [i32; 4] = std::array::from_fn(|i| {
        if i == 0 { index(&t, i, Ron) }
        else if t.offers[i].is_empty() { -1 }
        else { index(&t, i, Pass) }
    });
    t.step(&choices).unwrap();
    let end = t.view();
    let win = &end["result"]["wins"][0];
    let expected = &preview["waits"][0]["ron"];
    for field in ["han", "fu", "yakuman", "yaku"] {
        assert_eq!(win[field], expected[field]);
    }
    assert_eq!(win["deltas"][0], expected["points"]);
}

#[test]
fn same_opening_preview_when_the_winning_tile_reaches_the_dealer_instead() {
    let mut t = pinfu_deal(&[132, 64, 120, 128, 72]);
    let preview = wait_preview(&t.view(), Some(13), false);
    let other_wall = pinfu_deal(&[132, 72, 120, 128, 64]);
    assert_eq!(wait_preview(&other_wall.view(), Some(13), false), preview);
    for seat in 0..4 {
        discard_draw(&mut t, seat);
        pass_claims(&mut t);
    }
    t.step(&[index(&t, 0, Tsumo), -1, -1, -1]).unwrap();
    let end = t.view();
    let win = &end["result"]["wins"][0];
    assert_eq!(win["pai"], "1s");
    let expected = &preview["waits"][0]["tsumo"];
    for field in ["han", "fu", "yakuman", "yaku"] {
        assert_eq!(win[field], expected[field]);
    }
    assert_eq!(win["deltas"][0], expected["points"]);
}

#[test]
fn passing_a_legal_ron_changes_only_the_human_furiten_flags() {
    for riichi in [false, true] {
        let mut t = pinfu_deal(&[132, 72, 120, 128, 64]);
        if riichi {
            t.step(&[index(&t, 0, Riichi), -1, -1, -1]).unwrap();
        }
        discard_draw(&mut t, 0);
        pass_claims(&mut t);
        discard_draw(&mut t, 1);
        assert!(t.offers[0].iter().any(|a| a.action_type == Ron));
        pass_claims(&mut t);
        let v = t.view();
        for seat in 1..4 {
            for key in ["riichiFuriten", "temporaryFuriten", "doubleRiichi"] {
                assert!(v["players"][seat].get(key).is_none());
            }
        }
        let passed = wait_preview(&v, None, false);
        assert_eq!(passed["furiten"], true);
        assert_eq!(passed["riichiFuriten"], riichi);
        assert_eq!(passed["temporaryFuriten"], !riichi);
        for seat in 2..4 {
            discard_draw(&mut t, seat);
            pass_claims(&mut t);
        }
        let projected = wait_preview(&t.view(), Some(13), false);
        assert_eq!(projected["furiten"], riichi);
        discard_draw(&mut t, 0);
        pass_claims(&mut t);
        assert_eq!(wait_preview(&t.view(), None, false), projected);
    }
}

#[test]
fn concurrent_chi_and_pon_keep_red_choices_and_resolve_priority() {
    let mut t = deal([&[], &[8, 12], &[16, 17, 18], &[]], &[19]);
    discard_draw(&mut t, 0);
    let pons: Vec<_> = t.offers[2].iter().filter(|a| a.action_type == Pon)
        .map(|a| a.consume_tiles.clone()).collect();
    assert_eq!(pons, vec![vec![16, 17], vec![17, 18]]);
    let mut claims = [-1, index(&t, 1, Chi), index(&t, 2, Pon), -1];
    if !t.offers[3].is_empty() {
        claims[3] = index(&t, 3, Pass);
    }
    t.step(&claims).unwrap();
    let v = t.view();
    assert_eq!(v["turn"], 2);
    assert_eq!(v["players"][0]["river"], json!([]));
    assert_eq!(v["players"][2]["melds"][0]["tiles"], json!(["5mr", "5m", "5m"]));
    assert!(v["legal"][2].as_array().unwrap().iter()
        .all(|a| a["type"] == "dahai" && a["tsumogiri"] == false && a["pai"] != "5m"));
}

#[test]
fn four_winds_repeat_the_dealer_without_leaking_the_next_deal() {
    let mut t = deal([&[]; 4], &[108, 109, 110, 111]);
    for seat in 0..4 {
        discard_draw(&mut t, seat);
        pass_claims(&mut t);
    }
    let v = t.view();
    check_ledger(&v);
    assert_eq!(v["result"]["reason"], "四风连打");
    assert_eq!(v["result"]["deltas"], json!([0, 0, 0, 0]));
    assert_eq!(v["honba"], 0);
    for i in 0..4 {
        assert_eq!(v["players"][i]["river"][0]["tsumogiri"], i != 0);
        assert_eq!(v["events"][i].as_array().unwrap().last().unwrap()["type"], "end_kyoku");
    }
    assert!(t.step(&[0, -1, -1, -1]).is_err());
    assert_eq!(v, t.view());
    t.step(&[]).unwrap();
    let next = t.view();
    assert_eq!(next["honba"], 1);
    assert_eq!(next["oya"], 0);
    assert!(next["result"].is_null());
    assert_eq!(next["events"][0].as_array().unwrap().len(), 3);
}

#[test]
fn double_ron_on_reach_discard_has_no_deposit_and_keeps_both_winners() {
    // Three seats have 123m 123p 123s 789s. Both opponents wait on C.
    let dealer = [0, 4, 8, 36, 40, 44, 72, 76, 80, 96, 100, 104, 108];
    let south = [1, 5, 9, 37, 41, 45, 73, 77, 81, 97, 101, 105, 133];
    let west = [2, 6, 10, 38, 42, 46, 74, 78, 82, 98, 102, 106, 134];
    let mut t = deal_with_pot([&dealer, &south, &west, &[]], &[132], 2, 1);
    t.step(&[index(&t, 0, Riichi), -1, -1, -1]).unwrap();
    discard_draw(&mut t, 0);
    assert_eq!(t.live.riichi_pending_acceptance, Some(0));
    let north = if t.offers[3].is_empty() { -1 } else { index(&t, 3, Pass) };
    t.step(&[-1, index(&t, 1, Ron), index(&t, 2, Ron), north]).unwrap();
    let v = t.view();
    assert_eq!(v["sticks"], 0);
    let wins = v["result"]["wins"].as_array().unwrap();
    assert_eq!(wins.len(), 2);
    check_ledger(&v);
    assert_eq!(v["result"]["riichiPaid"], json!([0, 0, 0, 0]));
    assert_eq!(wins[0]["deposits"], 1000);
    assert_eq!(wins[1]["deposits"], 0);
    // Same shape and yaku: only the closest winner receives two honba.
    assert_eq!(wins[0]["deltas"][0].as_i64().unwrap(),
        wins[1]["deltas"][0].as_i64().unwrap() - 600);
    for (i, win) in wins.iter().enumerate() {
        assert_eq!(win["actor"], i + 1);
        assert_eq!(win["target"], 0);
        assert_eq!(win["pai"], "C");
        assert_eq!(win["hand"], json!(names(if i == 0 { &south } else { &west })));
        assert!(win["yaku"].as_array().unwrap().iter().any(|y| y == "三色同顺"));
    }
    assert!(v["events"][0].as_array().unwrap().iter().all(|e| e["type"] != "reach_accepted"));
    assert_eq!(scores(&t.live).iter().sum::<i32>(), 100000);
}

#[test]
fn identical_draw_and_hand_tile_keep_separate_discard_slots() {
    let mut t = deal([&[], &[100], &[], &[]], &[112, 101]);
    discard_draw(&mut t, 0);
    pass_claims(&mut t);
    let v = t.view();
    let duplicates = v["legal"][1].as_array().unwrap().iter()
        .filter(|a| a["pai"] == "8s" && a["type"] == "dahai").collect::<Vec<_>>();
    assert_eq!(duplicates.len(), 2);
    assert_ne!(duplicates[0]["index"], duplicates[1]["index"]);
    assert_eq!(duplicates[0]["tsumogiri"], false);
    assert_eq!(duplicates[1]["tsumogiri"], true);
    let tedashi = t.offers[1].iter().position(|a| a.tile == Some(100)).unwrap();
    t.step(&[-1, tedashi as i32, -1, -1]).unwrap();
    assert_eq!(t.view()["players"][1]["river"][0]["tsumogiri"], false);
    assert!(t.live.players[1].hand.contains(&101));
}

#[test]
fn rinshan_preserves_order_and_separates_the_winning_copy() {
    // The last tile of this fixed wall is C (135). One C (132) is already
    // in hand and must remain there when the winning draw is displayed.
    let hand = [0, 4, 8, 36, 40, 44, 96, 100, 104, 132, 124, 125, 126];
    let mut t = deal([&hand, &[], &[], &[]], &[127]);
    let before = t.view();
    t.step(&[index(&t, 0, Ankan), -1, -1, -1]).unwrap();
    let kan = t.view();
    for i in 0..4 {
        let prefix = before["events"][i].as_array().unwrap();
        let events = kan["events"][i].as_array().unwrap();
        assert_eq!(&events[..prefix.len()], prefix.as_slice());
        let changes = &events[prefix.len()..];
        assert_eq!(changes.len(), 3);
        assert_eq!(changes[0]["type"], "ankan");
        assert_eq!(changes[1]["type"], "dora");
        assert_eq!(changes[2]["type"], "tsumo");
        assert_eq!(changes[2]["pai"], if i == 0 { "C" } else { "?" });
        assert!(kan["players"][i].get("hand").is_none());
    }
    t.step(&[index(&t, 0, Tsumo), -1, -1, -1]).unwrap();
    let end = t.view();
    check_ledger(&end);
    let win = &end["result"]["wins"][0];
    assert_eq!(win["deltas"][1], win["deltas"][2]);
    assert_eq!(win["deltas"][1], win["deltas"][3]);
    assert_eq!(win["actor"], 0);
    assert_eq!(win["target"], 0);
    assert_eq!(win["pai"], "C");
    assert_eq!(win["hand"], json!(names(&hand[..10])));
    assert_eq!(end["players"][0]["melds"][0]["type"], "ankan");
    assert!(win["yaku"].as_array().unwrap().iter().any(|y| y == "岭上开花"));
}

#[test]
fn open_hand_ron_exposes_only_the_winner_at_settlement() {
    let south = [0, 4, 8, 36, 40, 44, 96, 100, 104, 108, 112, 133, 134];
    let mut t = deal([&[], &south, &[], &[]], &[132, 109]);
    discard_draw(&mut t, 0);
    let claims: [i32; 4] = std::array::from_fn(|i| {
        if i == 1 { index(&t, i, Pon) }
        else if t.offers[i].is_empty() { -1 }
        else { index(&t, i, Pass) }
    });
    t.step(&claims).unwrap();
    let south_discard = t.offers[1].iter().position(|a| a.tile == Some(112)).unwrap();
    t.step(&[-1, south_discard as i32, -1, -1]).unwrap();
    pass_claims(&mut t);
    discard_draw(&mut t, 2);
    let pending = t.view();
    assert!(pending["result"].is_null());
    let claims: [i32; 4] = std::array::from_fn(|i| {
        if i == 1 { index(&t, i, Ron) }
        else if t.offers[i].is_empty() { -1 }
        else { index(&t, i, Pass) }
    });
    t.step(&claims).unwrap();
    let end = t.view();
    check_ledger(&end);
    assert_eq!(end["result"]["wins"].as_array().unwrap().len(), 1);
    let win = &end["result"]["wins"][0];
    assert_eq!(win["actor"], 1);
    assert_eq!(win["target"], 2);
    assert_eq!(win["pai"], "E");
    assert_eq!(win["hand"], json!(names(&south[..10])));
    for i in 0..4 {
        assert!(end["players"][i].get("hand").is_none());
        for j in 0..4 {
            if i != j {
                assert_eq!(end["events"][i][1]["tehais"][j], json!(vec!["?"; 13]));
            }
        }
    }
}

// Reconstruct each seat's score solely from the public settlement contract.
// Money in the middle belongs to neither the discarder nor the current leader.
pub(super) fn check_ledger(v: &Value) {
    let r = &v["result"];
    let points = |value: &Value| value.as_i64().unwrap();
    let seats = |value: &Value| serde_json::from_value::<[i64; 4]>(value.clone()).unwrap();
    let before = seats(&r["before"]);
    let paid = seats(&r["riichiPaid"]);
    let draw = seats(&r["drawDeltas"]);
    let final_pot = seats(&r["finalDeposits"]);
    let after = seats(&r["scores"]);
    let events = v["events"][0].as_array().unwrap();
    assert_eq!(events[1]["scores"], r["before"]);
    assert_eq!(points(&events[1]["kyotaku"]) * 1000, points(&r["depositsBefore"]));
    assert_eq!(before.iter().sum::<i64>() + points(&r["depositsBefore"]), 100000);
    assert_eq!(after.iter().sum::<i64>() + points(&v["sticks"]) * 1000, 100000);
    assert_eq!(draw.iter().sum::<i64>(), 0);
    assert!(final_pot.iter().all(|&p| p >= 0 && p % 1000 == 0));
    assert!(final_pot.iter().filter(|&&p| p > 0).count() <= 1);
    if v["done"] == false {
        assert_eq!(final_pot, [0; 4]);
    }
    let mut expected = before;
    for i in 0..4 {
        let accepted = events.iter().filter(|e| e["type"] == "reach_accepted" && e["actor"] == i).count();
        assert_eq!(paid[i], accepted as i64 * 1000);
        expected[i] += draw[i] + final_pot[i] - paid[i];
        assert_eq!(points(&r["deltas"][i]), after[i] - before[i]);
        assert_eq!(after[i], points(&v["players"][i]["score"]));
    }
    let mut pot = points(&r["depositsBefore"]) + paid.iter().sum::<i64>();
    let mut hora = events.iter().filter(|e| e["type"] == "hora");
    for win in r["wins"].as_array().unwrap() {
        assert_eq!(win["deltas"], hora.next().unwrap()["deltas"]);
        let deltas = seats(&win["deltas"]);
        assert_eq!(deltas.iter().sum::<i64>(), points(&win["deposits"]));
        assert_eq!(points(&win["deposits"]), pot);
        pot = 0;
        for i in 0..4 {
            expected[i] += deltas[i];
        }
    }
    assert!(hora.next().is_none());
    assert_eq!(pot, points(&v["sticks"]) * 1000 + final_pot.iter().sum::<i64>());
    assert_eq!(expected, after);
}

#[test]
fn nondealer_tsumo_includes_honba_and_both_old_and_new_sticks() {
    let dealer = [0, 4, 8, 36, 40, 44, 72, 76, 80, 96, 100, 104, 108];
    let south = [1, 5, 9, 37, 41, 45, 73, 77, 81, 97, 101, 105, 133];
    let run = |honba| {
        let mut t = deal_with_pot([&dealer, &south, &[], &[]], &[112, 132], honba, 2);
        t.step(&[index(&t, 0, Riichi), -1, -1, -1]).unwrap();
        discard_draw(&mut t, 0);
        pass_claims(&mut t);
        t.step(&[-1, index(&t, 1, Tsumo), -1, -1]).unwrap();
        let v = t.view();
        check_ledger(&v);
        v
    };
    let base = run(0);
    let repeated = run(2);
    let result = &repeated["result"];
    assert_eq!(result["riichiPaid"], json!([1000, 0, 0, 0]));
    assert_eq!(result["depositsBefore"], 2000);
    assert_eq!(result["wins"][0]["deposits"], 3000);
    let payments = &result["wins"][0]["deltas"];
    assert!(payments[0].as_i64().unwrap() < payments[2].as_i64().unwrap());
    assert_eq!(payments[2], payments[3]);
    for i in [0usize, 2, 3] {
        assert_eq!(payments[i].as_i64().unwrap(),
            base["result"]["wins"][0]["deltas"][i].as_i64().unwrap() - 200);
    }
}

fn fourth_hand_draw(south: bool, wind: u8) -> Table {
    let mut t = Table::new(42, south);
    t.live.reset();
    t.live._initialize_round(3, wind, 0, 2, None, Some(vec![18000, 20000, 20000, 40000]));
    t.initial_scores = scores(&t.live);
    t.offers = offers(&t.live);
    for _ in 0..70 {
        let seat = t.live.current_player as usize;
        discard_draw(&mut t, seat);
        pass_claims(&mut t);
    }
    t
}

#[test]
fn last_hand_draw_awards_the_remaining_sticks_after_draw_payments() {
    for (south, wind) in [(false, 0), (true, 1)] {
        let mut t = fourth_hand_draw(south, wind);
        let v = t.view();
        assert_eq!(v["south"], south);
        assert_eq!(v["done"], true);
        assert_eq!(v["sticks"], 0);
        assert_eq!(v["result"]["finalDeposits"], json!([0, 0, 0, 2000]));
        check_ledger(&v);
        assert!(t.step(&[]).is_err());
    }
}

#[test]
fn hanchan_carries_sticks_past_east_four() {
    let mut t = fourth_hand_draw(true, 0);
    let v = t.view();
    assert_eq!(v["south"], true);
    assert_eq!(v["wind"], 0);
    assert_eq!(v["kyoku"], 4);
    assert_eq!(v["done"], false);
    assert_eq!(v["sticks"], 2);
    assert_eq!(v["result"]["finalDeposits"], json!([0, 0, 0, 0]));
    check_ledger(&v);
    t.step(&[]).unwrap();
    let next = t.view();
    assert_eq!(next["south"], true);
    assert!(next["result"].is_null());
    assert_eq!(next["events"][0][1]["kyotaku"], 2);
}
