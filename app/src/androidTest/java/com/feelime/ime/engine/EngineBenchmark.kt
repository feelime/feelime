package com.feelime.ime.engine

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.feelime.ime.BuildConfig
import com.feelime.ime.EngineFactory
import java.io.File

/** Fresh numbered debug package only. No keyboard, IPC, editor or implicit commits. */
class EngineBenchmark : Instrumentation() {
    private var recovery: String? = null

    override fun onCreate(arguments: Bundle?) {
        recovery = arguments?.getString("recovery")
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        try {
            when (recovery) {
                null -> benchmark()
                "restricted" -> verifyRestricted()
                "slot", "missing-library" -> verifyRecovery(recovery == "missing-library")
                else -> error("unknown recovery case")
            }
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

    /** Only on disposable, numbered debug installs with no existing dictionary. */
    /** A nonempty directory at the index path forces the real failure path
     * without changing the APK, public settings or shared library. */
    private fun verifyRestricted() {
        val app = targetContext
        check(BuildConfig.DEBUG && app.packageName.matches(Regex("com[.]feelime[.]ime[.]dev[0-9]+")))
        EngineDataStore.ensureSync(app)
        val blocked = File(app.noBackupFilesDir, "pinyin/" + BuildConfig.PINYIN_SHA256 + ".fpy")
        check(!blocked.exists() && blocked.mkdirs())
        File(blocked, "hold").writeText("test")
        val before = PinyinBackend.current(app)
        PinyinBackend.set(app, "feelime")
        try {
            for ((mode, keys) in listOf(InputMode.PINYIN to "nihao", InputMode.DOUBLE_PINYIN to "nihk", InputMode.T9 to "64426")) {
                val engine = EngineFactory.create(app, mode, null, allowPersonalization = false)
                val session = Session("private fallback", engine, mode)
                try {
                    session.send(EngineCommand.Start)
                    check(engine.schemaId() != null && PinyinBackend.current(app) == "feelime")
                    repeat(2) {
                        val state = session.type(keys, LongArray(keys.length))
                        check(state.candidates.first().text == "你好") { state.toString() }
                        check(session.send(EngineCommand.Space).commit == "你好")
                    }
                } finally {
                    session.send(EngineCommand.Close)
                }
            }
            check(!File(app.noBackupFilesDir, "feelime-selections.db").exists())
        } finally {
            blocked.deleteRecursively()
            PinyinBackend.set(app, before)
        }
    }

    private fun verifyRecovery(missingLibrary: Boolean) {
        val app = targetContext
        check(BuildConfig.DEBUG && app.packageName.matches(Regex("com[.]feelime[.]ime[.]dev[0-9]+")))
        val prefs = app.getSharedPreferences(BaseDictInstaller.PREF_FILE, 0)
        check(prefs.all.isEmpty() && PinyinBackend.current(app) == "feelime")
        EngineDataStore.ensureSync(app)
        if (missingLibrary) {
            check(!File(app.applicationInfo.nativeLibraryDir, "libfeelime.so").exists())
            PinyinBackend.set(app, "feelime")
            val engine = EngineFactory.create(app, InputMode.PINYIN, null, allowPersonalization = true)
            val session = Session("fallback", engine, InputMode.PINYIN)
            try {
                session.send(EngineCommand.Start)
                check(engine.schemaId() == FuzzyPinyin.STRICT_SCHEMA_ID)
                check(session.type("nihao", LongArray(5)).candidates.first().text == "你好")
                check(PinyinBackend.current(app) == "feelime")
            } finally {
                session.send(EngineCommand.Close)
                PinyinBackend.set(app, "rime")
            }
            return
        }
        val id = "123456789abc"
        val slot = BaseDictInstaller.slotDir(app, id)
        check(!slot.exists() && slot.mkdirs())
        try {
            check(prefs.edit().putString("mode", "custom").putString("source_sha", id).commit())
            fun select(expected: String) {
                val done = java.util.concurrent.CountDownLatch(1)
                val events = mutableListOf<String>()
                BaseDictInstaller.selectBackend(app, "feelime", { events.add(it.getString("type")) }, { done.countDown() })
                check(done.await(60, java.util.concurrent.TimeUnit.SECONDS))
                check("dictBaseProgress" in events && events.last() == expected) { events.toString() }
            }
            select("dictBaseError")
            check(PinyinBackend.current(app) == "rime")
            File(slot, "source.dict.yaml").writeText("...\n无编码\t1234\t1\n")
            select("dictBaseDone")
            check(PinyinBackend.current(app) == "feelime" && !File(slot, CompiledBase.INDEX).exists())
            check(CompiledBase.forSession(slot) { throw AssertionError("incompatible slot rescanned") } == null)
            PinyinBackend.set(app, "rime")
            File(slot, "source.dict.yaml").writeText("---\nname: demo\n...\n飞铃\tfei ling\t100\n")
            select("dictBaseDone")
            check(File(slot, CompiledBase.INDEX).length() > 8 && PinyinBackend.current(app) == "feelime")
            check(!prefs.getBoolean("pending_rime_base", false))
            // Simulate an interrupted restore. Clearing the last dependency
            // should release the temporary engine without restarting the IME.
            PinyinBackend.set(app, "rime")
            check(prefs.edit().putBoolean("recover_rime", true).commit())
            check(PinyinBackend.useFeelime(app) && PinyinBackend.current(app) == "rime")
            check(prefs.edit().remove("source_sha").commit())
            check(!PinyinBackend.useFeelime(app))
        } finally {
            PinyinBackend.set(app, "rime")
            prefs.edit().clear().commit()
            slot.deleteRecursively()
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
                            check(if (name == "feelime") engine is StartupFallback || engine is FeelimeTextEngine else engine is RimeTextEngine)
                            val session = Session(name, engine, mode)
                            session.send(EngineCommand.Start)
                            if (name == "feelime") check(engine.schemaId() == null) { "unexpected Rime fallback" }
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
