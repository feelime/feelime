import com.feelime.ime.engine.FlypyDecoder;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

// A complete synthetic table exercises every four-letter address, without a licensed word list.
public class ShapeSweep {
    static final int COUNT = 26 * 26 * 26 * 26;

    static String code(int number) {
        char[] chars = new char[4];
        for (int i = 3; i >= 0; --i) {
            chars[i] = (char) ('a' + number % 26);
            number /= 26;
        }
        return new String(chars);
    }

    static void duplicates() {
        String data = "...\n甲\ta\t1\n甲\tab\t99\n乙\tac\t20%\n丙\tac\t20\n丁\tad\t5\n";
        var decoder = new FlypyDecoder(() -> new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)));
        decoder.open();
        try {
            var page = decoder.query("a");
            assert page.size() == 2 && page.get(0).getText().equals("甲") && page.get(1).getText().equals("乙");
            decoder.ensureChoices(3);
            assert page.size() == 3 && page.get(2).getText().equals("丙");
            decoder.ensureChoices(10);
            assert page.size() == 4 && page.get(3).getText().equals("丁");
        } finally {
            decoder.close();
        }
    }

    public static void main(String[] args) {
        duplicates();
        var rows = new StringBuilder("---\nname: flypy\n...\n短\ta\t1\n");
        for (int i = COUNT - 1; i >= 0; --i) {
            rows.append("词").append(i).append('\t').append(code(i)).append('\t').append(i).append('\n');
        }
        byte[] data = rows.toString().getBytes(StandardCharsets.UTF_8);
        var decoder = new FlypyDecoder(() -> new ByteArrayInputStream(data));
        long start = System.nanoTime();
        decoder.open();
        long loaded = System.nanoTime();
        try {
            for (int i = 0; i < COUNT; ++i) {
                var choices = decoder.query(code(i));
                assert choices.size() == 1 : code(i);
                assert choices.get(0).getConsumed() == 4 && choices.get(0).getSingle();
                assert choices.get(0).getText().equals("词" + i) : code(i);
            }
            for (int n = 1; n <= 3; ++n) {
                int step = (int) Math.pow(26, 4 - n);
                for (int i = 0; i < COUNT; i += step) {
                    String prefix = code(i).substring(0, n);
                    var choices = decoder.query(prefix);
                    assert choices.size() == 2 : prefix;
                    decoder.ensureChoices(7);
                    assert choices.size() == 7 : prefix;
                    decoder.ensureChoices(step + 2);
                    int offset = prefix.equals("a") ? 1 : 0;
                    if (offset == 1) assert choices.get(0).getSingle() && choices.get(0).getText().equals("短");
                    assert choices.size() == step + offset : prefix;
                    for (int j = 0; j < step; ++j) {
                        var choice = choices.get(j + offset);
                        assert !choice.getSingle() && choice.getConsumed() == n : prefix;
                        assert choice.getText().equals("词" + (i + step - 1 - j)) : prefix;
                    }
                }
            }
        } finally {
            decoder.close();
        }
        System.out.printf("PASS %,d shape codes, all prefixes, %,d bytes, load %.1f ms, sweep %.1f ms%n",
            COUNT, data.length, (loaded - start) / 1e6, (System.nanoTime() - loaded) / 1e6);
    }
}
