import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import com.feelime.ime.accel.AccelBackend;
import com.feelime.ime.engine.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import kotlin.Unit;

// Warm, synchronous CPU replay of the production decoder, candidate filter and M1 decision.
// Input is independent rows of natural-code keys, left context and expected text (tab separated).
public class M1Replay {
    static byte[] checked(Path file, String sha) throws Exception {
        byte[] bytes = Files.readAllBytes(file);
        if (!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).equals(sha))
            throw new IllegalArgumentException("Unexpected M1 asset " + file);
        return bytes;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("M1Replay pinyin.fpy model-dir cases.tsv");
        var assets = Path.of("app/src/main/assets/engine-data/rime");
        var table = new SimplifiedChinese(name -> {
            try { return Files.newBufferedReader(assets.resolve("opencc").resolve(name)); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
        var spelling = Files.readAllBytes(assets.resolve("ziranma_double_pinyin.prism.txt"));
        var models = Path.of(args[1]);
        var vocab = ContextRerankerEncoding.INSTANCE.parseVocab(
            checked(models.resolve(ContextRerankStore.VOCAB_FILE), ContextRerankStore.VOCAB_SHA256));
        var weights = checked(models.resolve(ContextRerankStore.CPU_MODEL_FILE), ContextRerankStore.CPU_MODEL_SHA256);
        try (var file = FileChannel.open(Path.of(args[0]));
             var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            var buffer = file.map(FileChannel.MapMode.READ_ONLY, 0, file.size());
            var raw = new PinyinDecoder(() -> spelling, false, () -> buffer);
            var history = new SelectionHistory(Map.of(), (k, v, old) -> Unit.INSTANCE, () -> 1L, null);
            var learned = new LearnedDecoder(raw, "ziranma_double_pinyin", () -> history);
            var decoder = new SimplifiedDecoder(learned, () -> table);
            decoder.open();
            try (var model = new ContextReranker(OrtEnvironment.getEnvironment().createSession(weights, options),
                                                AccelBackend.CPU, vocab);
                 var input = Files.newBufferedReader(Path.of(args[2]))) {
                int total = 0, baseline = 0, fixed = 0, broken = 0;
                for (String line; (line = input.readLine()) != null;) {
                    String[] fields = line.split("\t", -1);
                    if (fields.length < 3 || fields.length > 4 || fields[0].isEmpty() || fields[2].isEmpty())
                        throw new IllegalArgumentException("Invalid case at row " + (total + 1));
                    String keys = fields[0], target = fields[2];
                    history.replace(Map.of());
                    if (fields.length == 4) {
                        for (int i = 0; i < 2; i++) history.record("ziranma_double_pinyin|" + keys, fields[3]);
                        if (!history.preferred("ziranma_double_pinyin|" + keys, fields[3]))
                            throw new IllegalArgumentException("Invalid learned word at row " + (total + 1));
                    }
                    String left = WordContextKt.neuralLeftTail(fields[1], 24);
                    var choices = decoder.query(keys);
                    var batch = FeelimeTextEngineKt.selectRerankCandidates(choices, keys.length(), left);
                    String before = choices.isEmpty() || choices.get(0).getConsumed() != keys.length()
                        ? "" : choices.get(0).getText();
                    String after = before;
                    if (!batch.isEmpty()) {
                        var result = model.rank(left, batch, ContextRerankerEncoding.DEFAULT_MAX_LEN,
                                                ContextRerankerEncoding.DEFAULT_MAX_CANDIDATES);
                        if (result == null) throw new IllegalStateException("Invalid scores at row " + (total + 1));
                        after = batch.get(result.getBestIndex()).getText();
                    }
                    total++;
                    if (before.equals(target)) baseline++;
                    if (!before.equals(after)) {
                        if (before.equals(target)) broken++;
                        if (after.equals(target)) fixed++;
                    }
                    System.out.println(total + "\t" + before + "\t" + after);
                }
                System.err.printf("total=%d off=%d on=%d fixed=%d broken=%d%n",
                    total, baseline, baseline + fixed - broken, fixed, broken);
            } finally {
                decoder.close();
            }
        }
    }
}
