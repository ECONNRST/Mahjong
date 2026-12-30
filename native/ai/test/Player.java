package dev.riichi.table;

import java.util.Arrays;

/** JNI smoke test for a host build. Run with Java 17 in source-file mode. */
class Player {
    native String init(String directory, boolean accelerated);
    native int prime(int seat, String history);
    native String decide(int seat, String history, int batchSize, java.util.function.BooleanSupplier active,
                         boolean reviewing);
    String decide(int seat, String history, int batchSize, java.util.function.BooleanSupplier active) {
        return decide(seat, history, batchSize, active, active != null);
    }
    String live(int seat, String history) { return decide(seat, history, 4, null); }
    native boolean configureGemm(int mode);
    native void close();

    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    private static String opening(int seat) {
        String[] hands = new String[4];
        Arrays.fill(hands, "[\"?\"" + ",\"?\"".repeat(12) + "]");
        hands[seat] = "[\"1m\",\"2m\",\"3m\",\"4p\",\"5p\",\"6p\",\"1s\",\"2s\",\"3s\",\"5p\",\"5pr\",\"5s\",\"5s\"]";
        return """
                {"type":"start_game","id":%d}
                {"type":"start_kyoku","bakaze":"E","kyoku":1,"honba":0,"kyotaku":0,"oya":%d,"scores":[25000,25000,25000,25000],"dora_marker":"1m","tehais":[%s]}
                {"type":"tsumo","actor":%d,"pai":"9s"}
                """.formatted(seat, seat, String.join(",", hands), seat);
    }

    public static void main(String[] args) {
        System.loadLibrary("player");
        Player player = new Player();
        String error = player.init(args[0], true);
        check(error.isEmpty(), error);
        for (int seat = 0; seat < 4; seat++) {
            String history = opening(seat);
            String choice = player.live(seat, history);
            check(choice.contains("\"actor\":" + seat) && choice.contains("\"probability\":")
                    && choice.contains("\"type\":\"reach_dahai\""), choice);
            check(player.live(seat, history).equals(choice), "unstable repeated decision");
        }
        String before = opening(0);
        check(player.prime(0, before) == -1, "background work on human seat");
        check(player.prime(2, before) == -1, "unmasked seat was accepted");
        String right = opening(1);
        String expected = player.live(1, right);
        check(player.configureGemm(0), "auto setup failed");
        check(player.decide(1, right, 4, () -> false, false) == null, "live cancel returned a move");
        check(expected.equals(player.decide(1, right, 4, () -> true, false)), "live retry changed policy");
        check(player.configureGemm(0), "auto setup failed");
        check(player.prime(1, right) == 0 && player.live(1, right).equals(expected),
                "priming changed live reply");
        String after = before + "{\"type\":\"reach\",\"actor\":0}\n";
        String discard = player.live(0, after);
        check(discard.startsWith("{\"type\":\"dahai\"") && discard.contains("\"tsumogiri\":"), discard);
        check(player.live(1, before).contains("\"error\""), "wrong-seat data accepted");
        check(player.live(0, before).contains("\"reach_dahai\""), "rewind failed");
        check(player.decide(0, after, 2, () -> false) == null, "cancelled review returned a move");
        check(discard.equals(player.decide(0, after, 2, () -> true)), "review changed riichi policy");
        player.close();
        check(player.live(0, before).contains("\"error\""), "closed session active");
        error = player.init(args[0], false);
        check(error.isEmpty(), error);
        check(player.live(0, after).equals(discard), "cold resume after reach changed discard");
        // Cross several chunk boundaries and a non-frame reach. The full
        // JSON comparison also checks red-five and joint riichi candidates.
        String turn = before + """
                {"type":"dahai","actor":0,"pai":"9s","tsumogiri":true}
                {"type":"tsumo","actor":1,"pai":"?"}
                {"type":"dahai","actor":1,"pai":"E","tsumogiri":true}
                {"type":"tsumo","actor":2,"pai":"?"}
                {"type":"dahai","actor":2,"pai":"S","tsumogiri":true}
                {"type":"tsumo","actor":3,"pai":"?"}
                {"type":"dahai","actor":3,"pai":"W","tsumogiri":true}
                {"type":"tsumo","actor":0,"pai":"9m"}
                """;
        String declared = turn + "{\"type\":\"reach\",\"actor\":0}\n";
        // Both views currently hold a different prefix; each must replay.
        String baseline = player.decide(0, turn, 1, null);
        check(baseline.contains("reach_dahai") && baseline.contains("5pr"), baseline);
        String baselineDiscard = player.decide(0, declared, 1, null);
        check(baselineDiscard.startsWith("{\"type\":\"dahai\""), baselineDiscard);
        check(player.configureGemm(3), "parallel GEMM self-test unavailable");
        for (int size : new int[]{2, 4, 8}) {
            player.decide(0, before, size, () -> true);
            check(baseline.equals(player.decide(0, turn, size, () -> true)), "policy changed at batch " + size);
            check(baselineDiscard.equals(player.decide(0, declared, size, () -> true)), "reach changed at batch " + size);
            player.decide(0, before, size, () -> true);
            check(baselineDiscard.equals(player.decide(0, declared, size, () -> true)), "cold reach changed at batch " + size);
        }
        for (int mode : new int[]{2, 1, 0}) {
            check(player.configureGemm(mode), "cannot set GEMM mode " + mode);
            check(baseline.equals(player.live(0, turn)), "policy changed in GEMM mode " + mode);
        }
        // A cold review has 33 emitting frames. Cancellation immediately
        // after the first trial using the helper must leave live play intact.
        String late = turn + turn.substring(before.length()).replace("9s", "9m").repeat(3);
        int[] polls = {0};
        check(player.decide(0, late, 2, () -> ++polls[0] < 5) == null, "late review did not cancel");
        check(polls[0] == 5 && baseline.equals(player.live(0, turn)), "cancel changed live view");
        String auto = player.decide(0, late, 2, () -> true);
        check(auto.contains("probability") && auto.equals(player.decide(0, late, 1, null)),
                "automatic review differs from serial");
        check(player.configureGemm(1) && auto.equals(player.decide(0, late, 2, () -> true)),
                "automatic review differs from forced serial chunks");
        player.close();
        check(!player.configureGemm(2), "closed player started a worker");
        System.out.println("Player JNI OK");
    }
}
