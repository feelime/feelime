import com.feelime.ime.engine.*;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import kotlin.Unit;

// Run the exact Android adapter against the Linux build of the JNI library.
public class HostReplay {
    private final EngineStamp stamp = new EngineStamp(1, 1, InputMode.PINYIN);
    private final FeelimeTextEngine engine;
    private EngineEvent last;

    HostReplay(PinyinDecoder decoder) { engine = new FeelimeTextEngine(decoder); }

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

    public static void main(String[] args) throws Exception {
        if (!HostReplay.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        try (var file = FileChannel.open(Path.of(args[0]))) {
            var buffer = file.map(FileChannel.MapMode.READ_ONLY, 0, file.size());
            var decoder = new PinyinDecoder(() -> buffer);
            new HostReplay(decoder).check();
            decoder.open();
            List<String> reference = Files.readAllLines(Path.of(args[1]));
            for (String row : reference) {
                String[] pair = row.split("\t");
                var top = decoder.query(pair[0]).get(0);
                if (!top.getText().equals(pair[1]) || top.getConsumed() != pair[0].length())
                    throw new AssertionError(pair[0] + ": " + top);
            }
            decoder.close();
            System.out.println("OK: adapter and " + reference.size() + " decoder comparisons");
        }
    }
}
