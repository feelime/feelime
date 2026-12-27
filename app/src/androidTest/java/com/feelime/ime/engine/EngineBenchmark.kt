package com.feelime.ime.engine

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.feelime.ime.BuildConfig
import com.feelime.ime.EngineFactory
import java.io.File

/** Fresh numbered debug package only. No keyboard, IPC, editor or implicit commits. */
class EngineBenchmark : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        try {
            benchmark()
            finish(Activity.RESULT_OK, Bundle().apply { putString("status", "BENCH_OK") })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("failure", e.stackTraceToString()) })
        }
    }

    private class Session(val name: String, val engine: TextEngine, mode: InputMode) {
        val stamp = EngineStamp(1, 1, mode)
        var revision = 0L

        // Both default engines are synchronous. Fail if a later configuration
        // adds an async stage instead of silently sampling its submission time.
        fun send(command: EngineCommand): EngineState {
            var result: EngineEvent? = null
            val ack = engine.dispatch(EngineRequest(stamp, command)) {
                if (it.phase != Phase.LOADING) {
                    check(result == null)
                    result = it
                }
            }
            val event = checkNotNull(result) { "$name $command $ack" }
            check(ack == DispatchAck.Accepted && event.stamp == stamp && event.revision > revision)
            check(event.phase == if (command == EngineCommand.Close) Phase.CLOSED else Phase.READY) {
                "$name $command ${event.code}"
            }
            revision = event.revision
            return event.state
        }

        fun type(keys: String, samples: LongArray): EngineState {
            val reset = send(EngineCommand.Reset)
            check(reset.inputKeys.isEmpty() && reset.composing.isEmpty() && reset.candidates.isEmpty())
            var state = reset
            for ((i, key) in keys.withIndex()) {
                val command = EngineCommand.Key(key.code, 0)
                val start = System.nanoTime()
                state = send(command)
                samples[i] = System.nanoTime() - start
                check(state.commit == null) { "$name unexpected commit at ${i + 1}" }
            }
            return state
        }
    }

    private fun benchmark() {
        val app = targetContext
        check(BuildConfig.DEBUG && !BuildConfig.PINYIN_NEURAL && app.packageName.matches(Regex("com[.]feelime[.]ime[.]dev[0-9]+")))
        check(FuzzyPinyin.mask(app) == 0 && DoublePinyinScheme.resolve(app) == "ziranma")
        check(BaseDictInstaller.activeSourceDir(app) == null)
        check(!File(app.noBackupFilesDir, "feelime-selections.db").exists())
        check(File(app.filesDir, "rime-user").listFiles().orEmpty().none { it.name.endsWith(".userdb") })
        val rows = File(app.filesDir, "benchmark.tsv").readLines().map { it.split('\t') }
        check(rows.isNotEmpty() && rows.all { it.size == 4 && it[2].isNotEmpty() })
        val before = PinyinBackend.current(app)
        EngineDataStore.ensureSync(app)
        try {
            File(app.filesDir, "benchmark-results.tsv").bufferedWriter().use { out ->
                for (mode in listOf(InputMode.PINYIN, InputMode.T9, InputMode.DOUBLE_PINYIN)) {
                    val cases = rows.filter { it[0] == mode.wireName }
                    check(cases.isNotEmpty())
                    val sessions = mutableListOf<Session>()
                    try {
                        for (name in listOf("feelime", "rime")) {
                            PinyinBackend.set(app, name)
                            val start = System.nanoTime()
                            val engine = EngineFactory.create(app, mode, null, allowPersonalization = false)
                            check(if (name == "feelime") engine is FeelimeTextEngine else engine is RimeTextEngine)
                            val session = Session(name, engine, mode)
                            session.send(EngineCommand.Start)
                            sessions.add(session)
                            out.appendLine("start\t${mode.wireName}\t$name\t${System.nanoTime() - start}\t${engine.schemaId()}")
                        }
                        val warm = when (mode) {
                            InputMode.PINYIN -> "zhongguorenmin"
                            InputMode.T9 -> "94664486736646"
                            else -> "vsgormmb"
                        }
                        repeat(20) {
                            for (session in sessions) session.type(warm, LongArray(warm.length))
                        }
                        repeat(3) { round ->
                            for ((i, row) in cases.withIndex()) {
                                val (layout, id, keys, _) = row
                                val order = if ((round + i) % 2 == 0) sessions else sessions.asReversed()
                                for (session in order) {
                                    val times = LongArray(keys.length)
                                    val result = session.type(keys, times)
                                    val top = result.candidates.take(3).joinToString("|") { it.text }
                                    check('\n' !in top && '\t' !in top)
                                    out.appendLine(listOf(layout, id, round, session.name, result.inputKeys == keys,
                                        result.candidates.size, top, times.joinToString(",")).joinToString("\t"))
                                }
                            }
                            out.flush()
                        }
                    } finally {
                        sessions.forEach { it.send(EngineCommand.Close) }
                    }
                }
            }
        } finally {
            PinyinBackend.set(app, before)
        }
    }
}
