import com.feelime.ime.engine.PinyinRanker
import java.io.File

fun main(args: Array<String>) {
    val dir = File(args[0])
    val answers = File(args[1]).readLines().map { it.split('|') }
    val rows = File(args[2]).readLines()
    require(rows.size == answers.size && rows.isNotEmpty())
    PinyinRanker(dir.resolve("t9_rerank-rs1-dr5.onnx").readBytes(),
        dir.resolve("t9_rerank-v1.vocab").readBytes()).use { model ->
        for (option in args.drop(3)) {
            val budget = option.removeSuffix("+").toInt()
            val trim = option.endsWith("+")
            val times = mutableListOf<Long>()
            var correct = 0
            var gain = 0
            var loss = 0
            var paths = 0
            var maxNodes = 0
            var protected = 0
            for ((i, line) in rows.withIndex()) {
                val fields = line.split('\t')
                if (fields[1].isNotEmpty()) continue
                val choices = fields.drop(3).map {
                    PinyinRanker.Choice(it.substringAfter(':'), it.substringBefore(':').toDouble())
                }
                if (choices.isEmpty()) continue
                val start = System.nanoTime()
                val result = if (fields[2] == "1") {
                    protected++
                    null
                } else model.rank(choices, budget, trim)
                if (result != null) {
                    times.add(System.nanoTime() - start)
                    paths += result.scored
                    maxNodes = maxOf(maxNodes, result.nodes)
                    check(result.nodes <= budget && result.best in 0 until result.scored)
                }
                val gold = answers[i]
                val before = choices.first().text in gold
                val after = choices[result?.best ?: 0].text in gold
                if (after) correct++
                if (after && !before) gain++
                if (!after && before) loss++
            }
            times.sort()
            val p95 = times.getOrNull(times.size * 95 / 100)?.div(1000)
            println("$option top1=$correct/${rows.size} +$gain -$loss protected=$protected " +
                "runs=${times.size} maxNodes=$maxNodes paths=$paths p95_us=$p95")
        }
    }
}
