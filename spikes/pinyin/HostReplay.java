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

    EngineState replayKeys(String keys) {
        for (char c : keys.toCharArray()) send(new EngineCommand.Key(c, 0, false, true));
        return last.getState();
    }

    // A controlled callback simulates a worker result, a timeout and a late delivery.
    private static class Deferred implements PinyinRanking {
        Function1<? super Integer, Unit> callback;
        String second;
        boolean armed;
        public boolean submit(String leftContext, List<PinyinChoice> items, Function1<? super Integer, Unit> publish) {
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
        assert "，".equals(type(",").getCommit());
        assert "。".equals(type(".").getCommit());
        assert "“".equals(type("\"").getCommit());
        assert "你好！".equals(type("nihao!").getCommit());
        assert "”".equals(type("\"").getCommit());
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
        assert send(EngineCommand.Backspace.INSTANCE).getComposing().equals("xi'a");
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

    void contains(String keys, String word) {
        contains(keys, word, false);
    }

    void contains(String keys, String word, boolean replay) {
        send(EngineCommand.Reset.INSTANCE);
        var state = replay ? replayKeys(keys) : type(keys);
        assert state.getInputKeys().equals(keys);
        assert state.getCandidates().stream().anyMatch(c -> c.getText().equals(word)) :
            keys + " needs " + word + " in " + state.getCandidates();
    }

    static void mixed(java.nio.ByteBuffer buffer) throws Exception {
        byte[] source = Files.readAllBytes(Path.of("../../app/src/main/assets/engine-data/rime/luna_pinyin.prism.txt"));
        for (boolean t9 : new boolean[]{false, true}) {
            for (int mask = 0; mask <= 31; ++mask) {
                byte[] table = SpellingTable.INSTANCE.build(source, mask, t9);
                var decoder = new PinyinDecoder(() -> table, false, t9, () -> buffer);
                var replay = new HostReplay(decoder, t9 ? InputMode.T9 : InputMode.PINYIN);
                replay.send(EngineCommand.Start.INSTANCE);
                if (mask == 0 && t9) {
                    assert replay.type("3").getCandidates().get(0).getText().equals("的");
                    replay.contains("94664", "中");
                    replay.contains("9426", "先");
                    replay.contains("64426", "你好");
                    replay.contains("ni426", "你好");
                    replay.contains("f364", "风");
                    replay.contains("h26", "好");
                    replay.contains("q826", "全");
                    replay.contains("n26", "南");
                    replay.contains("94'26", "西安");
                    var locked = decoder.query("feng");
                    assert locked.stream().noneMatch(c -> c.getText().equals("等"));
                    assert decoder.query("d364").stream().anyMatch(c -> c.getText().equals("等"));
                    assert decoder.query("f364").stream().noneMatch(c -> c.getText().equals("等"));
                    assert !decoder.accepts('1') && !decoder.accepts('0');
                } else if (mask == 0) {
                    replay.contains("nihao", "你好");
                    replay.contains("nh", "女孩");
                    replay.contains("nih", "你好");
                    replay.contains("nhao", "你好");
                    replay.contains("zg", "中国");
                    replay.contains("zhg", "中国");
                    replay.contains("xi'an", "西安");
                    replay.contains("woxiangqubeijing", "我想去北京");
                    assert !decoder.accepts('2');
                }
                String[][] fuzzy = {{"zongguo", "中国"}, {"lihao", "你好"}, {"feiping", "黑屏"},
                    {"lenmin", "人民"}, {"beijin", "北京"}};
                for (int bit = 0; bit < fuzzy.length; ++bit) {
                    var pair = fuzzy[bit];
                    boolean matched = decoder.query(pair[0]).stream()
                        .anyMatch(c -> c.getConsumed() == pair[0].length() && c.getText().equals(pair[1]));
                    assert matched == ((mask & (1 << bit)) != 0) : "t9=" + t9 + " mask=" + mask + " " + pair[0];
                }
                replay.send(EngineCommand.Close.INSTANCE);
            }
        }
        System.out.println("PASS mixed spellings, T9, all 32 fuzzy masks");
    }

    static void grouped(java.nio.ByteBuffer buffer) throws Exception {
        StringBuilder layout = new StringBuilder("abcdefghijklmnopqrstuvwxyz");
        for (String group : "qw er ty ui op as df gh jk l zx cv bn m".split(" ")) {
            for (char c : group.toCharArray()) layout.setCharAt(c - 'a', group.charAt(0));
        }
        for (String id : List.of("luna_pinyin", "ziranma_double_pinyin", "double_pinyin_flypy",
                "double_pinyin_sogou", "double_pinyin_ziguang")) {
            boolean full = id.equals("luna_pinyin");
            byte[] source = Files.readAllBytes(Path.of("../../app/src/main/assets/engine-data/rime/" + id + ".prism.txt"));
            byte[] base = full ? SpellingTable.INSTANCE.build(source, 0, false) : source;
            for (String prefix : List.of("X", "vv")) {
                var table = SpellingTable.INSTANCE.project(base, layout.toString(), prefix);
                var decoder = new PinyinDecoder(() -> table, false, false, prefix, () -> buffer);
                var replay = new HostReplay(decoder, full ? InputMode.PINYIN : InputMode.DOUBLE_PINYIN);
                replay.send(EngineCommand.Start.INSTANCE);
                String code = full ? "bugao" : id.endsWith("flypy") ? "bugc" : id.endsWith("ziguang") ? "bugq" : "bugj";
                if (prefix.equals("vv")) {
                    replay.contains(full ? "nihao" : id.endsWith("flypy") ? "nihc" :
                        id.endsWith("ziguang") ? "nihq" : "nihk", "你好");
                }
                replay.contains(code, "你好");
                replay.send(EngineCommand.Reset.INSTANCE);
                replay.replayKeys(prefix + "ni");
                assert replay.type("u").getInputKeys().equals(prefix + "ni'u");
                assert replay.send(EngineCommand.Backspace.INSTANCE).getInputKeys().equals(prefix + "ni");
                replay.type("'u");
                assert replay.send(EngineCommand.Backspace.INSTANCE).getInputKeys().equals(prefix + "ni'");
                replay.send(EngineCommand.Reset.INSTANCE);
                replay.replayKeys(prefix + "ni");
                assert replay.type(code.substring(2)).getInputKeys().equals(prefix + "ni'" + code.substring(2));
                replay.send(EngineCommand.Reset.INSTANCE);
                replay.contains(prefix + "ni'" + code.substring(2), "你好", true);
                var state = replay.last.getState();
                assert !state.getDisplayComposing().contains(prefix);
                replay.contains(prefix + "ni'" + prefix + "hao", "你好", true);
                assert replay.send(EngineCommand.Space.INSTANCE).getCommit().equals("你好");
                replay.replayKeys(prefix + "ni'" + prefix + "hao");
                assert replay.send(EngineCommand.EnterRaw.INSTANCE).getCommit().equals("ni'hao");
                replay.send(EngineCommand.Close.INSTANCE);
            }
        }
        System.out.println("PASS grouped keyboards and exact picks");
    }

    static void phrases(java.nio.ByteBuffer buffer) {
        String data = "霏灵\tfeiling\t1\n霏灵\tfeiling\t1\n霏灵\tfzly\t1\n" +
            "GitHub\tgithub\t1\n自造词\tzizaoci\t1\n星\txing\t1\n★\txing\t1\n";
        var index = new PhraseIndex(new java.io.StringReader(data), false, null);
        assert index.match("feiling").equals(List.of("霏灵"));
        assert index.match("fzly").equals(List.of("霏灵"));
        var grouped = new PhraseIndex(new java.io.StringReader(data), false, "abcdefghijklmnopqrstuvwxyz".replace('f','d'));
        assert grouped.match("deiling").equals(List.of("霏灵"));
        var t9 = new PhraseIndex(new java.io.StringReader(data), true, null);
        assert t9.match("3345464").equals(List.of("霏灵"));
        assert t9.match("fe45464").equals(List.of("霏灵"));
        assert t9.match("de45464").isEmpty();
        var decoder = new PhraseDecoder(new PinyinDecoder(() -> buffer), () -> index);
        var replay = new HostReplay(decoder, InputMode.PINYIN);
        replay.send(EngineCommand.Start.INSTANCE);
        replay.contains("feiling", "霏灵");
        assert replay.send(EngineCommand.Space.INSTANCE).getCommit().equals("霏灵");
        replay.contains("fei'ling", "霏灵");
        replay.contains("xing", "★");
        replay.contains("github", "GitHub");
        replay.contains("zizaoci", "自造词");
        replay.send(EngineCommand.Close.INSTANCE);
        System.out.println("PASS imported phrases, projected codes, literal English, symbols and user words");
    }

    void confirm(EngineEvent event) {
        var apply = engine.prepareLearning(event);
        if (apply != null) apply.invoke();
    }

    static void learning(java.nio.ByteBuffer buffer) {
        var stored = new java.util.HashMap<String, Long>();
        long[] day = {100};
        var history = new SelectionHistory(stored, (key, value, evicted) -> {
            if (evicted != null) stored.remove(evicted);
            if (value == null) stored.remove(key); else stored.put(key, value);
            return Unit.INSTANCE;
        }, () -> day[0], null);
        var decoder = new LearnedDecoder(new PinyinDecoder(() -> buffer), "py", () -> history);
        var replay = new HostReplay(decoder, InputMode.PINYIN);
        replay.send(EngineCommand.Start.INSTANCE);
        var first = replay.type("nihao");
        var alternate = first.getCandidates().get(1);
        replay.send(new EngineCommand.Choose(replay.last.getRevision(), alternate.getId()));
        assert stored.isEmpty();
        var accepted = replay.last;
        replay.confirm(accepted);
        replay.confirm(accepted);
        assert stored.size() == 1 && (stored.values().iterator().next() & 0xffffffffL) == 1024;
        var restored = new SelectionHistory(stored, (k, v, old) -> Unit.INSTANCE, () -> day[0], null);
        assert restored.suggestions("py|nihao").equals(List.of(alternate.getText()));
        assert restored.suggestions("t9|nihao").isEmpty();
        var again = replay.type("nihao").getCandidates();
        assert again.get(0).getText().equals("你好") && again.get(1).getText().equals(alternate.getText());
        replay.send(new EngineCommand.Choose(replay.last.getRevision(), again.get(1).getId()));
        replay.confirm(replay.last);
        var promoted = replay.type("nihao").getCandidates().get(0);
        assert promoted.getText().equals(alternate.getText());
        var deleted = replay.send(new EngineCommand.DeleteCandidate(promoted.getId()));
        assert stored.isEmpty() && deleted.getCandidates().get(0).getText().equals("你好");
        replay.send(EngineCommand.EnterRaw.INSTANCE);
        replay.confirm(replay.last);
        assert stored.isEmpty();
        var ni = replay.type("nihao").getCandidates().stream().filter(c -> c.getText().equals("你")).findFirst().orElseThrow();
        replay.send(new EngineCommand.Choose(replay.last.getRevision(), ni.getId()));
        replay.confirm(replay.last);
        assert stored.isEmpty();
        replay.send(EngineCommand.Space.INSTANCE);
        replay.confirm(replay.last);
        assert history.suggestions("py|nihao").equals(List.of("你好"));
        day[0] += 91;
        assert history.suggestions("py|nihao").isEmpty();
        history.record("py|abc", "password123");
        assert stored.size() == 1;
        replay.send(EngineCommand.Close.INSTANCE);
        System.out.println("PASS confirmed choices, partial commit, persistence, decay, forget and raw exclusion");
    }

    static void contextualLearning(java.nio.ByteBuffer buffer) {
        var history = new SelectionHistory(new java.util.HashMap<>(), (k,v,o) -> Unit.INSTANCE, () -> 10L, null);
        var decoder = new LearnedDecoder(new PinyinDecoder(() -> buffer), "py", () -> history);
        var replay = new HostReplay(decoder, InputMode.PINYIN);
        replay.send(EngineCommand.Start.INSTANCE);
        for (String left : List.of("提出", "提出", "人生", "人生", "人生")) {
            String word = left.equals("提出") ? "异议" : "意义";
            replay.engine.beginWord(left, left);
            var state = replay.type("yiyi");
            Candidate match = null;
            while (true) {
                match = state.getCandidates().stream().filter(c -> c.getText().equals(word)).findFirst().orElse(null);
                if (match != null || !state.getHasNextPage()) break;
                state = replay.send(new EngineCommand.PageNext(replay.last.getRevision()));
            }
            if (match == null) throw new AssertionError("Missing " + word);
            replay.send(new EngineCommand.Choose(replay.last.getRevision(), match.getId()));
            replay.confirm(replay.last);
        }
        for (String left : List.of("", "提出", "人生", "发出", "提出。")) {
            replay.engine.beginWord(left, "");
            var head = replay.type("yiyi").getCandidates().get(0).getText();
            assert head.equals(left.equals("提出") ? "异议" : "意义") : left + " -> " + head;
            replay.send(EngineCommand.Reset.INSTANCE);
        }
        replay.send(EngineCommand.Close.INSTANCE);
        System.out.println("PASS contextual yiyi, unrelated and punctuation controls");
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

    static void simplified(java.nio.ByteBuffer buffer) throws Exception {
        var assets = Path.of("../../app/src/main/assets/engine-data/rime");
        var table = new SimplifiedChinese(name -> {
            try { return Files.newBufferedReader(assets.resolve("opencc").resolve(name)); }
            catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        });
        byte[] py = Files.readAllBytes(assets.resolve("luna_pinyin.prism.txt"));
        byte[] dp = Files.readAllBytes(assets.resolve("ziranma_double_pinyin.prism.txt"));
        for (var mode : List.of(InputMode.PINYIN, InputMode.DOUBLE_PINYIN, InputMode.T9)) {
            boolean t9 = mode == InputMode.T9;
            byte[] spelling = mode == InputMode.DOUBLE_PINYIN ? dp : SpellingTable.INSTANCE.build(py, 0, t9);
            var raw = new PinyinDecoder(() -> spelling, false, t9, () -> buffer);
            var phrases = new PhraseIndex(new java.io.StringReader("乾隆年間\tqlnj\t1\n"), t9, null);
            var replay = new HostReplay(new SimplifiedDecoder(new PhraseDecoder(raw, () -> phrases), () -> table), mode);
            replay.send(EngineCommand.Start.INSTANCE);
            String keys = t9 ? "32" : "fa";
            var page = replay.type(keys);
            int count = 0;
            for (int i = 0; ; ++i) {
                assert i < 5000;
                for (var choice : page.getCandidates()) {
                    String text = choice.getText();
                    assert !text.equals("發") && !text.equals("髮") : text;
                    if (text.equals("发")) count++;
                }
                if (!page.getHasNextPage()) break;
                page = replay.send(new EngineCommand.PageNext(replay.last.getRevision()));
            }
            assert count == 1 : mode + " 发 count " + count;
            assert replay.send(EngineCommand.EnterRaw.INSTANCE).getCommit().equals(keys);
            String phrase = t9 ? "7565" : "qlnj";
            assert replay.type(phrase).getCandidates().get(0).getText().equals("乾隆年间");
            assert replay.send(EngineCommand.Space.INSTANCE).getCommit().equals("乾隆年间");
            replay.send(EngineCommand.Close.INSTANCE);
        }
        System.out.println("PASS simplified candidates, late homophones, raw commit and phrases in pinyin, double, T9");
    }

    static void stockHomophones(java.nio.ByteBuffer buffer, Path root) throws Exception {
        var expected = new java.util.HashSet<String>();
        try (var rows = Files.lines(root.resolve("lex.tsv"))) {
            rows.filter(row -> row.startsWith("ihs\t1\t")).forEach(row -> expected.add(row.split("\t")[2]));
        }
        assert expected.size() == 416 && expected.contains("𬤊");
        var assets = Path.of("../../app/src/main/assets/engine-data/rime");
        byte[] py = Files.readAllBytes(assets.resolve("luna_pinyin.prism.txt"));
        byte[] dp = Files.readAllBytes(assets.resolve("ziranma_double_pinyin.prism.txt"));
        for (String code : List.of("shi","ui","744")) {
            boolean t9 = code.equals("744");
            byte[] table = code.equals("ui") ? dp : SpellingTable.INSTANCE.build(py,0,t9);
            var replay = new HostReplay(new PinyinDecoder(() -> table,false,t9,() -> buffer));
            replay.send(EngineCommand.Start.INSTANCE);
            var page = replay.type(code);
            var missing = new java.util.HashSet<>(expected);
            Candidate rare = null;
            long revision = 0;
            do {
                for (var item : page.getCandidates()) {
                    missing.remove(item.getText());
                    if ("𬤊".equals(item.getText())) {
                        rare = item;
                        revision = replay.last.getRevision();
                    }
                }
                if (!page.getHasNextPage()) break;
                page = replay.send(new EngineCommand.PageNext(replay.last.getRevision()));
            } while (true);
            assert missing.isEmpty() : code + missing;
            assert replay.send(new EngineCommand.Choose(revision,rare.getId())).getCommit().equals("𬤊");
            String tail = t9 ? "426" : code.equals("ui") ? "hk" : "hao";
            for (String separator : List.of("", "'")) {
                String raw = code + separator + tail;
                page = replay.type(raw);
                rare = null;
                for (int i = 0; ; ++i) {
                    assert i < 5000 : raw;
                    for (var item : page.getCandidates()) {
                        if ("𬤊".equals(item.getText())) {
                            assert rare == null : raw;
                            rare = item;
                            revision = replay.last.getRevision();
                        }
                    }
                    if (!page.getHasNextPage()) break;
                    page = replay.send(new EngineCommand.PageNext(replay.last.getRevision()));
                }
                assert rare != null : "missing prefix for " + raw;
                var selected = replay.send(new EngineCommand.Choose(revision,rare.getId()));
                assert selected.getCommit() == null && selected.getComposing().equals("𬤊" + tail) : selected;
                var hao = selected.getCandidates().stream().filter(c -> c.getText().equals("好")).findFirst().orElseThrow();
                assert replay.send(new EngineCommand.Choose(replay.last.getRevision(),hao.getId())).getCommit().equals("𬤊好");
            }
            replay.send(EngineCommand.Close.INSTANCE);
        }
        System.out.println("PASS all 416 stock shi entries and supplementary character commit via shi/ui/744");
    }

    static void homophones(Path root) throws Exception {
        byte[] py = Files.readAllBytes(Path.of("../../app/src/main/assets/engine-data/rime/luna_pinyin.prism.txt"));
        byte[] dp = Files.readAllBytes(Path.of("../../app/src/main/assets/engine-data/rime/ziranma_double_pinyin.prism.txt"));
        var slot = Files.createTempDirectory(root, "tail-");
        try {
            StringBuilder rows = new StringBuilder("---\nname: tail\n...\n");
            var words = new java.util.ArrayList<String>();
            for (int i = 0; i < 103; ++i) {
                String label = "词" + (char)(0x4e00 + i);
                words.add(label);
                rows.append(label + "\tfei ling\t" + (200-i) + "\n");
            }
            rows.append("飞\tfei\t400\n" + words.get(102) + "\txi\t400\n");
            Files.writeString(slot.resolve("source.dict.yaml"),rows);
            var buffer = CompiledBase.INSTANCE.open(slot.toFile(), () -> py);
            for (String keys : List.of("feiling","fei'ling","fzly","3345464","fei5464","fl")) {
                boolean t9 = keys.contains("4");
                byte[] table = keys.equals("fzly") ? dp : SpellingTable.INSTANCE.build(py,0,t9);
                var base = new PinyinDecoder(() -> table,false,t9,() -> null).withBase(false, () -> buffer);
                var index = new PhraseIndex(new java.io.StringReader(words.get(82) + "\tfeiling\t1\n"),t9,null);
                var history = new SelectionHistory(new java.util.HashMap<>(),(k,v,o) -> Unit.INSTANCE, () -> 12L, null);
                history.record("test|" + keys, words.get(95));
                var replay = new HostReplay(new PhraseDecoder(new LearnedDecoder(base, "test", () -> history),
                    () -> index),InputMode.PINYIN);
                replay.send(EngineCommand.Start.INSTANCE);
                var page = replay.type(keys);
                var actual = new java.util.ArrayList<String>();
                for (;;) {
                    for (var c : page.getCandidates()) actual.add(c.getText());
                    if (!page.getHasNextPage()) break;
                    assert actual.size() <= 105;
                    page = replay.send(new EngineCommand.PageNext(replay.last.getRevision()));
                }
                assert new java.util.HashSet<>(actual).size() == actual.size() : keys + actual;
                assert actual.containsAll(words) : keys + actual;
                boolean phrase = keys.startsWith("fei") || t9;
                assert actual.get(phrase ? 2 : 1).equals(words.get(95));
                if (phrase) assert actual.get(0).equals(words.get(82));
                actual.remove("飞");
                actual.remove(words.get(95));
                actual.remove(words.get(82));
                var expected = new java.util.ArrayList<>(words);
                expected.remove(95);
                expected.remove(82);
                assert actual.equals(expected) : keys + actual;
                var lastWord = page.getCandidates().stream().filter(c -> c.getText().equals(words.get(102))).findFirst().orElseThrow();
                long revision = replay.last.getRevision();
                replay.send(new EngineCommand.PagePrevious(revision));
                assert replay.send(new EngineCommand.Choose(revision,lastWord.getId())).getCommit().equals(words.get(102));
                replay.confirm(replay.last);
                assert history.suggestions("test|" + keys).contains(words.get(102));
                replay.type(keys);
                for (int i = 0; i < 9; ++i) replay.send(new EngineCommand.PageNext(replay.last.getRevision()));
                replay.send(EngineCommand.Reset.INSTANCE);
                assert !replay.type(keys).getCandidates().isEmpty();
                assert replay.send(EngineCommand.EnterRaw.INSTANCE).getCommit().equals(keys);
                replay.send(EngineCommand.Close.INSTANCE);
            }
            // The same label can either consume "f" or the whole "fl".
            // The prefix must not hide the late full-length match.
            byte[] alias = "f\txi\t-\n\tfei\tc\nl\tling\t-\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var marker = new PinyinDecoder(() -> alias, () -> null).withBase(false, () -> buffer);
            var replay = new HostReplay(marker);
            replay.send(EngineCommand.Start.INSTANCE);
            var page = replay.type("fl");
            assert page.getCandidates().stream().anyMatch(c -> c.getText().equals(words.get(102)));
            while (page.getHasNextPage()) page = replay.send(new EngineCommand.PageNext(replay.last.getRevision()));
            var whole = page.getCandidates().stream().filter(c -> c.getText().equals(words.get(102))).findFirst().orElseThrow();
            assert replay.send(new EngineCommand.Choose(replay.last.getRevision(),whole.getId())).getCommit().equals(words.get(102));
            replay.send(EngineCommand.Close.INSTANCE);
        } finally { deleteSlot(slot); }
        System.out.println("PASS 103 homophones, late selection, learning, phrases, full/double/T9/mixed/abbreviated");
    }

    static void customBase(Path root) throws Exception {
        byte[] py = Files.readAllBytes(Path.of("../../app/src/main/assets/engine-data/rime/luna_pinyin.prism.txt"));
        byte[] dp = Files.readAllBytes(Path.of("../../app/src/main/assets/engine-data/rime/ziranma_double_pinyin.prism.txt"));
        var slot = Files.createTempDirectory(root, "base-");
        var next = Files.createTempDirectory(root, "other-");
        String header = "---\nname:\tjia\nversion: '1'\n";
        String table = header + "columns: [text, weight]\n...\n银行\t90000\n霏灵霏\t40000\n";
        Files.writeString(slot.resolve("feelime-orphan.tmp"),"interrupted");
        Files.writeString(slot.resolve("a.dict.yaml"),table);
        Files.writeString(next.resolve("meta.json"), "{\"sha\":\"stable\"}");
        Files.writeString(slot.resolve("z.dict.yaml"),header + "columns:\n  - code\n  - text\n  - weight\n...\n" +
            "yin\t银\t200\nxing\t行\t500\nhang\t行\t400\nfei\t霏\t10\nling\t灵\t15\n" +
            "nv\t女\t2\nnü\t女\t20\nnv\t钕\t12\nfooobar\t直出\t30\nfei ling\t霏玲\t200\n");
        Files.writeString(next.resolve("source.dict.yaml"),header + "...\r\n飞铃\tfei ling\t600\r\n");
        try {
            var full = SpellingTable.INSTANCE.build(py,0,false);
            var nine = SpellingTable.INSTANCE.build(py,0,true);
            var base = CompiledBase.INSTANCE;
            int[] attempts = {0};
            for (int i = 0; i < 2; ++i) {
                assert base.forSession(slot.toFile(), () -> {
                    ++attempts[0];
                    throw new IllegalStateException("legacy slot");
                }) == null;
            }
            assert attempts[0] == 1;
            var decoder = new PinyinDecoder(() -> full, () -> { throw new AssertionError("unexpected built-in"); })
                .withBase(true, () -> base.open(slot.toFile(), () -> py));
            decoder.open();
            assert decoder.query("yinhang").get(0).getText().equals("银行");
            assert decoder.query("yinxing").get(0).getText().equals("银行");
            assert decoder.query("nv").get(0).getText().equals("女");
            assert decoder.query("fooobar").get(0).getText().equals("直出");
            assert decoder.query("nihao").stream().noneMatch(c -> c.getText().equals("你好"));
            assert decoder.query("flf").get(0).getText().equals("霏灵霏");
            for (boolean t9 : List.of(false,true)) {
                var mapped = new PinyinDecoder(() -> t9 ? nine : dp, false, t9, () -> null)
                    .withBase(false, () -> base.open(slot.toFile(), () -> py));
                mapped.open();
                assert mapped.query(t9 ? "3345464334" : "fzlyfz").get(0).getText().equals("霏灵霏");
                mapped.close();
            }
            var other = new PinyinDecoder(() -> full, () -> null)
                .withBase(true, () -> base.open(next.toFile(), () -> py));
            other.open();
            assert other.query("jia").isEmpty();
            assert other.query("feiling").get(0).getText().equals("飞铃");
            // A re-import must publish the new inode without changing the old session.
            var staged = Files.createTempDirectory(root,"staged-");
            try {
                Files.writeString(staged.resolve("source.dict.yaml"), "\ufeff" + header +
                    "...  \r\n" + "a".repeat(9000) + "\n飞翎\tfei ling\t100");
                base.stage(staged.toFile(),py);
                try {
                    base.publish(staged.toFile(),next.toFile(),"{\"sha\":\"different\"}");
                    throw new AssertionError("slot collision accepted");
                } catch (IllegalStateException expected) {}
                assert Files.readString(next.resolve("source.dict.yaml")).contains("飞铃");
                Files.delete(next.resolve("meta.json"));
                try {
                    base.publish(staged.toFile(),next.toFile(),"{\"sha\":\"stable\"}");
                    throw new AssertionError("unrelated tables accepted after metadata loss");
                } catch (IllegalStateException expected) {}
                Files.copy(next.resolve("source.dict.yaml"), staged.resolve("source.dict.yaml"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                base.stage(staged.toFile(),py);
                var oldIndex = next.resolve(CompiledBase.INDEX);
                var oldInode = Files.getAttribute(oldIndex, "unix:ino");
                base.publish(staged.toFile(),next.toFile(),"{\"sha\":\"stable\"}");
                assert Files.readString(next.resolve("meta.json")).contains("stable");
                Files.writeString(next.resolve("meta.json"), "{");
                base.publish(staged.toFile(),next.toFile(),"{\"sha\":\"stable\"}");
                assert Files.readString(next.resolve("meta.json")).contains("stable");
                assert !oldInode.equals(Files.getAttribute(oldIndex, "unix:ino"));
                assert !Files.exists(slot.resolve("feelime-orphan.tmp"));
                var fresh = new PinyinDecoder(() -> full, () -> null)
                    .withBase(true, () -> base.open(next.toFile(), () -> py));
                fresh.open();
                assert fresh.query("feiling").get(0).getText().equals("飞铃");
                assert other.query("feiling").get(0).getText().equals("飞铃");
                fresh.close();
            } finally { deleteSlot(staged); }
            var index = slot.resolve(CompiledBase.INDEX);
            byte[] good = Files.readAllBytes(index);
            Files.delete(index); // unlink, never truncate a live mapping
            System.gc();
            assert decoder.query("feiling").get(0).getText().equals("霏玲");
            decoder.close();
            other.close();
            for (int bad : new int[]{0,4,8,16,20,good.length-1}) {
                var broken = good.clone();
                broken[bad] = (byte)0xff;
                if (bad == 8 || bad == 16 || bad == 20) java.util.Arrays.fill(broken,bad,bad+4,(byte)0xff);
                var corrupt = Files.createTempDirectory(root, "bad-");
                try {
                    Files.write(corrupt.resolve(CompiledBase.INDEX),broken);
                    Files.writeString(corrupt.resolve("source.dict.yaml"),header + "...\n新\txin\t1\n");
                    base.open(corrupt.toFile(), () -> py);
                    assert Files.size(corrupt.resolve(CompiledBase.INDEX)) < good.length : bad;
                } finally { deleteSlot(corrupt); }
            }
        } finally { deleteSlot(slot); deleteSlot(next); }
        System.out.println("PASS replacement dictionaries, automatic readings, private mappings and damaged index rebuild");
    }

    static void deleteSlot(Path slot) throws Exception {
        try (var files = Files.list(slot)) {
            for (var f : files.toList()) Files.delete(f);
        }
        Files.delete(slot);
    }

    public static void main(String[] args) throws Exception {
        if (!HostReplay.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        shapes();
        homophones(Path.of(args[2]).toAbsolutePath().getParent());
        customBase(Path.of(args[2]).toAbsolutePath().getParent());
        try (var file = FileChannel.open(Path.of(args[0]))) {
            var buffer = file.map(FileChannel.MapMode.READ_ONLY, 0, file.size());
            simplified(buffer);
            stockHomophones(buffer,Path.of(args[2]).toAbsolutePath().getParent());
            learning(buffer);
            contextualLearning(buffer);
            phrases(buffer);
            mixed(buffer);
            grouped(buffer);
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
