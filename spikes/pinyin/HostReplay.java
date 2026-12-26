import com.feelime.ime.engine.*;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

// Run the exact Android adapter against the Linux build of the JNI library.
public class HostReplay {
    private final EngineStamp stamp;
    private final FeelimeTextEngine engine;
    private EngineEvent last;

    HostReplay(PinyinDecoder decoder) { this(decoder, InputMode.PINYIN); }

    HostReplay(CodeDecoder decoder, InputMode mode) {
        stamp = new EngineStamp(1, 1, mode);
        engine = new FeelimeTextEngine(decoder);
    }

    EngineState send(EngineCommand c) {
        last = null;
        var ack = engine.dispatch(new EngineRequest(stamp, c), e -> { last = e; return Unit.INSTANCE; });
        if (last == null || last.getPhase() == Phase.ERROR) throw new AssertionError(c + ": " + ack + " " + last);
        return last.getState();
    }

    EngineState type(String keys) {
        for (char c : keys.toCharArray()) send(new EngineCommand.Key(c, 0, false));
        return last.getState();
    }

    // A controlled callback simulates a worker result, a timeout and a late delivery.
    private static class Deferred implements PinyinRanking {
        Function1<? super Integer, Unit> callback;
        String second;
        boolean armed;
        public boolean submit(List<PinyinChoice> items, Function1<? super Integer, Unit> publish) {
            if (!armed) return false;
            second = items.get(1).getText();
            callback = publish;
            return true;
        }
    }

    HostReplay(PinyinDecoder decoder, Deferred worker) {
        stamp = new EngineStamp(1, 1, InputMode.PINYIN);
        engine = new FeelimeTextEngine(decoder, worker);
    }

    void checkRanking(Deferred worker, int winner, boolean close) {
        send(EngineCommand.Start.INSTANCE);
        type("hunanyongxingfayuanjinrichen");
        worker.armed = true;
        var events = new java.util.ArrayList<EngineEvent>();
        engine.dispatch(new EngineRequest(stamp, new EngineCommand.Key('g', 0, false)),
            e -> { events.add(e); return Unit.INSTANCE; });
        assert worker.callback != null && events.isEmpty();
        if (close) send(EngineCommand.Close.INSTANCE);
        worker.callback.invoke(winner);
        worker.callback.invoke(1 - winner);
        if (close) {
            assert events.isEmpty();
            return;
        }
        assert events.size() == 1;
        var page = events.get(0);
        String expected = winner == 0 ? "湖南永兴法院金日成" : worker.second;
        assert page.getState().getCandidates().get(0).getText().equals(expected);
        send(new EngineCommand.PageNext(page.getRevision()));
        assert send(EngineCommand.Space.INSTANCE).getCommit().equals(expected);
        send(EngineCommand.Close.INSTANCE);
    }

    void check() {
        send(EngineCommand.Start.INSTANCE);
        var first = type("nihao");
        assert first.getCandidates().get(0).getText().equals("你好");
        var ni = first.getCandidates().stream().filter(c -> c.getText().equals("你")).findFirst().orElseThrow();
        long rev = last.getRevision();
        assert send(new EngineCommand.PageNext(rev)).getHasPreviousPage();
        assert send(new EngineCommand.Choose(rev, ni.getId())).getComposing().equals("你hao");
        assert send(EngineCommand.Backspace.INSTANCE).getComposing().equals("nihao");
        assert send(EngineCommand.Space.INSTANCE).getCommit().equals("你好");
        type("niao");
        send(new EngineCommand.MovePreeditCursor(-2));
        assert type("h").getInputKeys().equals("nihao");
        assert send(EngineCommand.EnterRaw.INSTANCE).getCommit().equals("nihao");
        assert type("xi'an").getCandidates().get(0).getText().equals("西安");
        send(EngineCommand.Reset.INSTANCE);
        type("nih");
        assert send(EngineCommand.Space.INSTANCE).getComposing().equals("你h");
        type("ao");
        assert send(EngineCommand.Backspace.INSTANCE).getComposing().equals("你ha");
        type("o");
        assert send(EngineCommand.Space.INSTANCE).getCommit().equals("你好");
        send(EngineCommand.Backspace.INSTANCE);
        assert !last.getConsumed() && last.getCode() == EngineCode.EMPTY_COMPOSING;
        send(EngineCommand.EnterRaw.INSTANCE);
        assert !last.getConsumed() && last.getState().getCommit() == null;
        send(EngineCommand.Close.INSTANCE);
    }

    static void doublePinyin(java.nio.ByteBuffer buffer) throws Exception {
        String[][] schemes = {
            {"ziranma_double_pinyin", "nihk", "mytm", "vsgo", "al"},
            {"double_pinyin_flypy", "nihc", "mktm", "vsgo", "ad"},
            {"double_pinyin_sogou", "nihk", "m;tm", "vsgo", "ol"},
            {"double_pinyin_ziguang", "nihq", "m;tf", "uhgo", "op"},
        };
        for (String[] scheme : schemes) {
            var table = Files.readAllBytes(Path.of("../../app/src/main/assets/engine-data/rime/" + scheme[0] + ".prism.txt"));
            var decoder = new PinyinDecoder(() -> table, scheme[2].contains(";"), () -> buffer);
            var replay = new HostReplay(decoder, InputMode.DOUBLE_PINYIN);
            replay.send(EngineCommand.Start.INSTANCE);
            for (int i = 1; i <= 4; ++i) {
                var menu = replay.type(scheme[i]).getCandidates();
                String target = List.of("", "你好", "明天", "中国", "爱").get(i);
                assert !menu.isEmpty() && (i == 4 ? menu.stream().anyMatch(c -> c.getText().equals(target))
                    : menu.get(0).getText().equals(target)) : scheme[0] + " " + scheme[i] + " " + menu;
                if (i == 1) {
                    var ni = menu.stream().filter(c -> c.getText().equals("你")).findFirst().orElseThrow();
                    var partial = replay.send(new EngineCommand.Choose(replay.last.getRevision(), ni.getId()));
                    assert partial.getComposing().equals("你" + scheme[i].substring(2));
                    assert replay.send(EngineCommand.Space.INSTANCE).getCommit().equals("你好");
                }
                replay.send(EngineCommand.Reset.INSTANCE);
            }
            replay.send(EngineCommand.Close.INSTANCE);
            System.out.println("PASS " + scheme[0]);
        }
    }

    static void shapes() throws Exception {
        var table = Files.readAllBytes(Path.of("../../app/src/main/assets/engine-data/rime/stroke.dict.yaml"));
        var stroke = new HostReplay(new StrokeDecoder(() -> new java.io.ByteArrayInputStream(table)), InputMode.STROKE);
        stroke.send(EngineCommand.Start.INSTANCE);
        assert stroke.type("h").getComposing().equals("一");
        assert stroke.send(EngineCommand.Space.INSTANCE).getCommit().equals("一");
        assert stroke.type("hs,").getCommit().equals("十，");
        assert stroke.type("h*").getComposing().equals("一*");
        assert stroke.last.getState().getCandidates().stream().anyMatch(c -> "二七十四厂丁".contains(c.getText()));
        for (String keys : List.of("hshhshhsh", "hshhshhs*")) {
            stroke.send(EngineCommand.Reset.INSTANCE);
            assert stroke.type(keys).getCandidates().stream().anyMatch(c -> c.getText().equals("垚"));
        }
        stroke.send(EngineCommand.Reset.INSTANCE);
        assert stroke.type("h'z").getCandidates().get(0).getText().equals("一乙");
        assert stroke.send(EngineCommand.Space.INSTANCE).getCommit().equals("一乙");
        assert !stroke.type("hspp").getCandidates().isEmpty();
        stroke.send(EngineCommand.Close.INSTANCE);

        String data = "---\nname: flypy\n...\n甲\tabcd\t3\n乙\tabcd\t7\n你好\tniha\t1\n短\tn\t1\n";
        for (int i = 0; i < 30; ++i) data += "词" + i + "\txy\t" + i + "\n";
        final byte[] source = data.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var fly = new HostReplay(new FlypyDecoder(() -> new java.io.ByteArrayInputStream(
            source)), InputMode.FLYPY);
        fly.send(EngineCommand.Start.INSTANCE);
        assert fly.type("n").getCandidates().get(0).getText().equals("短");
        assert fly.type("iha").getCommit().equals("你好");
        assert fly.type("abcd").getCommit() == null;
        var fifth = fly.type("n");
        assert fifth.getCommit().equals("乙") && fifth.getInputKeys().equals("n");
        assert fly.type(".").getCommit().equals("短。");
        assert fly.type("xy").getCandidates().get(0).getText().equals("词29");
        for (int i = 1; i < 6; ++i) {
            var page = fly.send(new EngineCommand.PageNext(fly.last.getRevision()));
            assert page.getCandidates().get(0).getText().equals("词" + (29 - i * 5));
            assert page.getHasNextPage() == (i < 5);
        }
        fly.send(EngineCommand.Close.INSTANCE);
        System.out.println("PASS stroke and imported shape codes");
    }

    public static void main(String[] args) throws Exception {
        if (!HostReplay.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        shapes();
        try (var file = FileChannel.open(Path.of(args[0]))) {
            var buffer = file.map(FileChannel.MapMode.READ_ONLY, 0, file.size());
            doublePinyin(buffer);
            var decoder = new PinyinDecoder(() -> buffer);
            new HostReplay(decoder).check();
            for (int i = 0; i < 3; ++i) {
                var pending = new Deferred();
                new HostReplay(decoder, pending).checkRanking(pending, i % 2, i == 2);
            }
            decoder.open();
            List<String> reference = Files.readAllLines(Path.of(args[1]));
            try (var out = Files.newBufferedWriter(Path.of(args[2]))) {
                for (String row : reference) {
                    String[] pair = row.split("\t");
                    var menu = decoder.query(pair[0]);
                    var top = menu.get(0);
                    if (!top.getText().equals(pair[1]) || top.getConsumed() != pair[0].length())
                        throw new AssertionError(pair[0] + ": " + top);
                    out.write(top.getConsumed() + "\t\t" + (top.getSingle() ? "1" : "0"));
                    for (var c : menu) {
                        if (c.getConsumed() == top.getConsumed()) out.write("\t" + c.getScore() + ":" + c.getText());
                    }
                    out.newLine();
                }
            }
            decoder.close();
            System.out.println("OK: adapter and " + reference.size() + " decoder comparisons");
        }
    }
}
