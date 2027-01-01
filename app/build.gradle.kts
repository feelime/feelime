import com.android.build.api.artifact.SingleArtifact
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipFile

// Machine-local build environment: ~/.config/feelime/env.sh (see AGENTS.md,
// "Machine-local build environment"). The open-source repo never stores SDK
// paths, hostnames or signing secrets; this per-machine file is shared by
// every worktree. It is parsed as KEY=VALUE lines - never executed - and an
// explicit environment variable always wins over a file entry.
val feelimeEnvValues: Map<String, String> by lazy {
    val values = mutableMapOf<String, String>()
    val dir = System.getenv("FEELIME_CONFIG_DIR")
        ?: (System.getProperty("user.home") + "/.config/feelime")
    val file = File(dir, "env.sh")
    if (file.isFile) {
        for (raw in file.readLines()) {
            val line = raw.substringBefore("#").trim()
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim().trim('"', '\'')
            if (key.matches(Regex("FEELIME_[A-Z0-9_]+")) && value.isNotEmpty()) {
                values.putIfAbsent(key, value)
            }
        }
    }
    values
}

fun feelimeEnv(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotEmpty() } ?: feelimeEnvValues[name]

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val pinyinAssets = layout.buildDirectory.dir("generated/feelimePinyin/assets")
val pinyinIndex = pinyinAssets.map { it.file("pinyin.fpy") }
val generatePinyinIndex = tasks.register<Exec>("generatePinyinIndex") {
    val table = rootProject.file("scripts/data/luna_pinyin.table.txt")
    val packer = rootProject.file("libfeelime/tools/pack.py")
    inputs.files(table, packer, rootProject.file("libfeelime/tools/build.py"),
        rootProject.file("scripts/research/rime-dicts/feelime-extra.dict.yaml"))
    outputs.file(pinyinIndex)
    val python = providers.gradleProperty("feelimePython").orElse("python3").get()
    commandLine(python, "-B", packer, table, pinyinIndex.get().asFile)
}

// fail-fast audit binding the production engine artifacts in this
// tree to the audited third_party/manifest.json outputs, and the runtime
// engine-data/MANIFEST.json entries, before anything is packaged.
val checkEngineArtifacts = tasks.register("checkEngineArtifacts") {
    dependsOn(generatePinyinIndex)
    doLast {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        val failures = mutableListOf<String>()
        val thirdParty = rootProject.file("third_party/manifest.json")
        if (!thirdParty.isFile) {
            throw GradleException("missing third_party/manifest.json")
        }
        // Pinned build-recipe scripts (GPL source chain): the recorded
        // scriptSha256 must match the live script, or the manifest is
        // claiming an audited pipeline the tree no longer contains (codex
        // review P2: both drifted silently after the rime-frost switch).
        val recipes = (groovy.json.JsonSlurper().parse(thirdParty) as Map<*, *>)["buildRecipes"] as Map<*, *>
        for ((_, raw) in recipes) {
            val recipe = raw as Map<*, *>
            // Rebuilding the CLI alone must not leave an older decoder in the APK.
            val inputs = recipe["inputSha256"] as? Map<*, *>
            inputs?.forEach { (name, digest) ->
                val source = rootProject.file(name as String)
                if (!source.isFile || sha256(source) != digest) {
                    failures += "changed recipe input $name (rebuild and refresh third_party/manifest.json)"
                }
            }
            val script = rootProject.file(recipe["script"] as String)
            if (!script.isFile) {
                failures += "missing build recipe script ${recipe["script"]}"
                continue
            }
            if (sha256(script) != recipe["scriptSha256"] as String) {
                failures += "build recipe script hash mismatch for ${recipe["script"]} " +
                    "(update third_party/manifest.json scriptSha256 after intentional changes)"
            }
        }
        val outputs = (groovy.json.JsonSlurper().parse(thirdParty) as Map<*, *>)["outputs"] as List<Map<*, *>>
        val overrideIndex = pinyinDir?.resolve("assets/pinyin.fpy")
        if (overrideIndex != null && (!overrideIndex.isFile || sha256(overrideIndex) != sha256(pinyinIndex.get().asFile))) {
            failures += "FEELIME_PINYIN_DIR must use the audited pinyin.fpy"
        }
        var bound = 0
        for (entry in outputs) {
            val rel = entry["path"] as String
            val production = when {
                // Production copies: the app ships these bytes (the spike APK
                // reuses the same files via its sourceSets).
                rel.startsWith("app/src/main/assets/engine-data/") && !rel.endsWith("MANIFEST.json") ->
                    rootProject.file(rel)
                rel == "app/build/generated/feelimePinyin/assets/pinyin.fpy" -> pinyinIndex.get().asFile
                rel.startsWith("app/src/feelime/") || rel.startsWith("app/src/main/jniLibs/arm64-v8a/") ->
                    rootProject.file(rel)
                // x86_64 engine libraries are spike-only.
                rel.startsWith("spikes/native-engine-smoke/app/src/main/jniLibs/x86_64/") ->
                    rootProject.file(rel)
                else -> null
            } ?: continue
            bound += 1
            if (!production.isFile) {
                failures += "missing ${production.relativeTo(projectDir)}"
                continue
            }
            if (production.length() != (entry["bytes"] as Number).toLong() ||
                sha256(production) != entry["sha256"]
            ) {
                failures += "hash/size mismatch for ${production.relativeTo(projectDir)}"
            }
        }

        // Only the audited frequency index and JNI library ship by default.
        // In particular, never ship a model copied from a debug experiment.
        val bundleRoot = File(projectDir, "src/feelime")
        val generated = pinyinAssets.get().asFile
        val expected = setOf("app/build/generated/feelimePinyin/assets/pinyin.fpy",
            "app/src/feelime/jniLibs/arm64-v8a/libfeelime.so")
        val bundled = listOf(bundleRoot, generated).flatMap { dir ->
            dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(rootDir).invariantSeparatorsPath }
        }.toSet()
        val audited = outputs.map { it["path"] as String }.filter {
            it.startsWith("app/src/feelime/") || it.startsWith("app/build/generated/feelimePinyin/")
        }.toSet()
        if (bundled != expected || audited != expected) {
            failures += "unexpected Chinese engine files (bundled=$bundled, audited=$audited)"
        }

        val runtimeManifest = File(projectDir, "src/main/assets/engine-data/MANIFEST.json")
        val runtimeFiles =
            (groovy.json.JsonSlurper().parse(runtimeManifest) as Map<*, *>)["files"] as Map<*, *>
        for ((rel, meta) in runtimeFiles) {
            val f = File(projectDir, "src/main/assets/engine-data/$rel")
            val m = meta as Map<*, *>
            if (!f.isFile) {
                failures += "missing engine-data/$rel (runtime manifest)"
                continue
            }
            if (f.length() != (m["bytes"] as Number).toLong() || sha256(f) != m["sha256"]) {
                failures += "hash/size mismatch for engine-data/$rel (runtime manifest)"
            }
        }

        // 反向守卫：engine-data 下只允许运行时清单登记过的文件（外加清单
        // 自身）。上一条只核对「清单里有的文件」——多出来的文件静默打包
        // 进 APK。2026-11-09 #91 全链重编时，生成脚本把词库源
        // luna_pinyin.table.txt（18MB，当时 txt 在 noCompress 名单里）拷回
        // assets，APK 凭空胖 18MB，直到 1.4.12 查包体积才被发现；运行时
        // 部署只读 MANIFEST，这份文件从头到尾没被消费过。
        val engineDataDir = File(projectDir, "src/main/assets/engine-data")
        val listed = runtimeFiles.keys.map { it.toString().replace('\\', '/') }.toSet()
        engineDataDir.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = f.relativeTo(engineDataDir).invariantSeparatorsPath
            if (rel != "MANIFEST.json" && rel !in listed) {
                failures += "unlisted engine-data/$rel is packaged but not in runtime MANIFEST.json " +
                    "(move it out of assets or register it)"
            }
        }

        // 可加载键盘包：bundled/index.json + 每个 zip 必须自洽。构建期不
        // 重新编译 schema，但会核对包内每一份已编译产物、逐文件 SHA、
        // layout 分组投影、schema id 冲突与随包 table 配套。清单外文件与
        // 未登记的 zip 一律拒收。
        val addonsDir = File(projectDir, "src/main/assets/keyboard-addons")
        val bundledDir = File(addonsDir, "bundled")
        val indexFile = File(bundledDir, "index.json")
        if (!indexFile.isFile) {
            failures += "keyboard-addons/bundled/index.json: missing"
        } else {
            addonsDir.listFiles().orEmpty().filter { it.name != "bundled" }.forEach {
                failures += "keyboard-addons/${it.name}: unexpected entry (only bundled/ is packaged)"
            }
            val shippedTable =
                File(projectDir, "src/main/assets/engine-data/rime/luna_pinyin.table.bin")
            val shippedTableSha = sha256(shippedTable)
            val builtInSchemaIds = File(projectDir, "src/main/assets/engine-data/rime")
                .listFiles().orEmpty()
                .filter { it.name.endsWith(".schema.yaml") }
                .map { it.name.removeSuffix(".schema.yaml") }
                .toSet()
            val addonSchemaIds = mutableSetOf<String>()
            val index = groovy.json.JsonSlurper().parse(indexFile) as Map<*, *>
            if ((index["formatVersion"] as? Number)?.toInt() != 1) {
                failures += "bundled/index.json: unsupported formatVersion"
            }
            val packages = index["packages"] as? List<*> ?: emptyList<Any?>()
            if (packages.isEmpty()) failures += "bundled/index.json: no packages"
            val listedZips = mutableSetOf<String>()
            val coveredModes = mutableSetOf<String>()
            for (raw in packages) {
                val pkg = raw as? Map<*, *> ?: continue
                val id = pkg["id"] as? String ?: ""
                val versionCode = (pkg["versionCode"] as? Number)?.toInt() ?: 0
                val zipName = pkg["zip"] as? String ?: ""
                val wantSha = pkg["sha256"] as? String ?: ""
                val wantBytes = (pkg["bytes"] as? Number)?.toLong() ?: -1
                val zip = File(bundledDir, zipName)
                listedZips += zipName
                if (id.isEmpty() || versionCode < 1 || zipName.isEmpty()) {
                    failures += "bundled: package entry is incomplete"
                    continue
                }
                if (!zip.isFile) {
                    failures += "bundled: $zipName missing"
                    continue
                }
                if (sha256(zip) != wantSha || zip.length() != wantBytes) {
                    failures += "bundled/$zipName: index hash/size does not match the file"
                }
                ZipFile(zip).use { zf ->
                    val entries = zf.entries().toList()
                    val byName = entries.associateBy { it.name }
                    if (byName.size != entries.size) {
                        failures += "bundled/$zipName: duplicate zip entry"
                    }
                    val manifestEntry = byName["manifest.json"]
                    if (manifestEntry == null) {
                        failures += "bundled/$zipName: manifest.json missing"
                        return@use
                    }
                    val manifestBytes =
                        zf.getInputStream(manifestEntry).use { it.readBytes() }
                    val manifest = groovy.json.JsonSlurper().parse(manifestBytes) as Map<*, *>
                    if (manifest["id"] != id ||
                        (manifest["versionCode"] as? Number)?.toInt() != versionCode
                    ) {
                        failures += "bundled/$zipName: manifest id/version does not match index"
                    }
                    val mode = manifest["inputMode"] as? String ?: ""
                    if (mode !in listOf("pinyin", "double-pinyin")) {
                        failures += "bundled/$zipName: unsupported inputMode"
                    } else coveredModes += mode
                    val manifestFiles = (manifest["files"] as? List<*>)
                        ?.mapNotNull { it as? Map<*, *> }
                        ?.associateBy { it["path"] as? String ?: "" }
                        ?: emptyMap()
                    val variants = (manifest["variants"] as? List<*>)
                        ?.mapNotNull { it as? Map<*, *> } ?: emptyList()
                    if (variants.isEmpty()) failures += "bundled/$zipName: no variants"
                    val declared = mutableSetOf("manifest.json")
                    if (byName.containsKey("manifest.sig")) declared += "manifest.sig"
                    declared += manifestFiles.keys
                    for (name in byName.keys) {
                        if (name !in declared) failures += "bundled/$zipName: undeclared entry $name"
                    }
                    for ((path, item) in manifestFiles) {
                        val entry = byName[path]
                        if (entry == null) {
                            failures += "bundled/$zipName: payload $path missing"
                            continue
                        }
                        val bytes = zf.getInputStream(entry).use { it.readBytes() }
                        if (bytes.size.toLong() != (item["bytes"] as? Number)?.toLong()) {
                            failures += "bundled/$zipName: $path size mismatch"
                        }
                        val digest = MessageDigest.getInstance("SHA-256")
                            .digest(bytes).joinToString("") { "%02x".format(it) }
                        if (digest != item["sha256"]) {
                            failures += "bundled/$zipName: $path hash mismatch"
                        }
                    }
                    val layoutEntry = byName["layout.json"]
                    val layout = if (layoutEntry == null) null else groovy.json.JsonSlurper().parse(
                        zf.getInputStream(layoutEntry).use { it.readBytes() },
                    ) as Map<*, *>
                    if (layout == null) {
                        failures += "bundled/$zipName: layout.json missing"
                    } else {
                        if (layout["id"] != id || layout["inputMode"] != mode) {
                            failures += "bundled/$zipName: layout identity does not match manifest"
                        }
                    }
                    val mapping = mutableMapOf<Char, Char>()
                    val rows = (layout?.get("rows") as? List<*>)
                        ?.mapNotNull { it as? Map<*, *> } ?: emptyList()
                    rows.forEach { row ->
                        (row["keys"] as? List<*>)?.forEach { group ->
                            val letters = group.toString()
                            if (letters.isNotEmpty()) {
                                val rep = letters.first()
                                letters.forEach { mapping[it] = rep }
                            }
                        }
                    }
                    val source = "abcdefghijklmnopqrstuvwxyz"
                    val uncovered = source.filter { it !in mapping }
                    if (uncovered.isNotEmpty()) {
                        failures += "bundled/$zipName: layout rows miss letters $uncovered"
                    }
                    val formatVersion =
                        (manifest["formatVersion"] as? Number)?.toInt() ?: 1
                    if (formatVersion == 3) {
                        // v3 声明式包只带布局；schema/prism 由设备首次选
                        // 用时按当前词库生成，包内不得携带引擎产物。
                        if (manifestFiles.keys != setOf("layout.json")) {
                            failures += "bundled/$zipName: declarative package carries extra payload"
                        }
                        val expectedBases = when (mode) {
                            "pinyin" -> mapOf("pinyin" to "luna_pinyin")
                            "double-pinyin" -> mapOf(
                                "ziranma" to "ziranma_double_pinyin",
                                "flypy" to "double_pinyin_flypy",
                                "sogou" to "double_pinyin_sogou",
                                "ziguang" to "double_pinyin_ziguang",
                            )
                            else -> emptyMap()
                        }
                        val seenSchemes = mutableSetOf<String>()
                        for (variant in variants) {
                            val scheme = variant["scheme"] as? String ?: ""
                            val base = variant["base"] as? String ?: ""
                            if (expectedBases[scheme] != base || !seenSchemes.add(scheme)) {
                                failures += "bundled/$zipName: bad declarative variant $scheme/$base"
                            }
                        }
                        if (mode == "pinyin" && seenSchemes != setOf("pinyin")) {
                            failures += "bundled/$zipName: pinyin must declare the pinyin variant"
                        }
                    } else {
                    // 投影规则从 xlit 改成「保留原拼写 + derive 组码/全拼
                    // 别名」（T9 式逐段选音节要能用全拼收窄），生成器把
                    // 组映射写成 schema 顶部标记，审计按标记核对键行。
                    val expectedGroups = source.map { mapping[it] ?: it }.joinToString(separator = "")
                    val mask = Regex("# feelime-group-map: $source -> ([a-z]{26})")
                    for (variant in variants) {
                        val schemaId = variant["schemaId"] as? String ?: ""
                        val schemaPath = variant["schema"] as? String ?: ""
                        val prismPath = variant["prism"] as? String ?: ""
                        if (schemaId in builtInSchemaIds || !addonSchemaIds.add(schemaId)) {
                            failures += "bundled/$zipName: schema id $schemaId collides"
                        }
                        if (variant["baseTableSha256"] != shippedTableSha) {
                            failures += "bundled/$zipName: $schemaId targets a different table"
                        }
                        if (schemaPath !in manifestFiles || prismPath !in manifestFiles) {
                            failures += "bundled/$zipName: $schemaId payload not declared"
                        }
                        val schemaEntry = byName[schemaPath]
                        if (schemaEntry == null) {
                            failures += "bundled/$zipName: $schemaId schema missing"
                            continue
                        }
                        val text = String(
                            zf.getInputStream(schemaEntry).use { it.readBytes() }, Charsets.UTF_8,
                        )
                        if (!text.contains("schema_id: $schemaId") ||
                            !text.contains("prism: $schemaId")
                        ) {
                            failures += "bundled/$zipName: $schemaId schema prism/id mismatch"
                        }
                        val match = mask.findAll(text).lastOrNull()
                        if (match == null || match.groupValues[1] != expectedGroups) {
                            failures += "bundled/$zipName: $schemaId group map != layout rows"
                        }
                    }
                    val layoutVariants = layout?.get("variants") as? Map<*, *>
                    if (layoutVariants != null) {
                        for (variant in variants) {
                            val scheme = variant["scheme"] as? String ?: ""
                            if (layoutVariants[scheme] != variant["schemaId"]) {
                                failures += "bundled/$zipName: layout variant $scheme mismatch"
                            }
                        }
                    } else {
                        failures += "bundled/$zipName: layout variants missing"
                    }
                    }
                }
            }
            bundledDir.listFiles().orEmpty().filter { it.isFile }.forEach { file ->
                if (file.name != "index.json" && file.name !in listedZips) {
                    failures += "bundled/${file.name}: not listed in index.json"
                }
            }
            if ("pinyin" !in coveredModes || "double-pinyin" !in coveredModes) {
                failures += "bundled: packages must cover both pinyin and double-pinyin keyboards"
            }
        }

        if (failures.isNotEmpty()) {
            throw GradleException("engine artifact audit failed:\n  " + failures.joinToString("\n  "))
        }
        logger.lifecycle("engine artifact audit passed ($bound outputs bound, ${runtimeFiles.size} runtime files verified)")
    }
}

tasks.named("preBuild") { dependsOn(checkEngineArtifacts) }

// Embed a VERIFIED model manifest (real sha256/bytes
// computed from the local full model copies - the shared
// ~/.config/feelime/models-xasr tree or the legacy in-tree fallback, installed by
// scripts/setup-assets.sh) into assets for BOTH full and thin builds - the
// ModelStore downloader checks every byte it writes against these digests.
// The repo copy (models/manifest.json) carries mirror URL prefixes but
// placeholder digests; when no local model copies exist the repo copy is
// embedded as-is and downloads refuse to start (verified=false) instead of
// installing unverifiable bytes.
val modelManifestOut = layout.buildDirectory.dir("generated/modelManifest")
val devUrlsFile = rootProject.file("models/dev-urls.json")
val devModelUrlsOptIn =
    (properties["feelimeDevModels"] as? String).equals("true", ignoreCase = true)
val requestedTasks = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
val hasDirectDebugTask = requestedTasks.any { it.contains("DirectDebug", ignoreCase = true) }
val hasPlayOrReleaseTask = requestedTasks.any {
    it.contains("Play", ignoreCase = true) || it.contains("Release", ignoreCase = true)
}
if (devModelUrlsOptIn) {
    // startParameter.taskNames can contain a wrapper alias and therefore
    // cannot prove which variants the graph will execute. Inspect the real
    // graph before execution so an alias or a mixed invocation cannot route
    // this private LAN source into a Play/release manifest.
    gradle.taskGraph.whenReady {
        val forbidden = allTasks.filter { task ->
            task.project.path == ":app" && (
                task.name.contains("Play", ignoreCase = true) ||
                    task.name.contains("Release", ignoreCase = true)
                )
        }
        if (forbidden.isNotEmpty()) {
            throw GradleException(
                "feelimeDevModels=true is limited to directDebug tasks; " +
                "refusing a Play/release task so private model URLs cannot enter its manifest",
            )
        }
    }
}
val devModelUrlsRequested = devModelUrlsOptIn && hasDirectDebugTask && !hasPlayOrReleaseTask
val modelPack = (properties["feelimeModels"] as? String) ?: "full"

// Thin-build handwriting subtree (see sourceSets below): copied so the
// packaged asset path matches the full build exactly.
val thinInkAssetsDir = layout.buildDirectory.dir("generated/thinInkAssets")
val fullAssetsDir = layout.buildDirectory.dir("generated/fullModelAssets")

// M1 contextual reranker (ContextRerankStore, design/chinese-engines.md):
// every distribution (direct thin/full, Play) ships the CPU INT8 model and
// vocab under assets/pinyin-context/; the GPU fp16 model stays a post-install
// download. Source tree is machine-local (-PfeelimeM1AssetsDir or the shared
// env.sh FEELIME_M1_ASSETS_DIR, never committed); release builds fail loudly
// instead of silently shipping without M1.
val m1CpuModelFile = "electra-rtd-m1-cpu.int8.onnx"
val m1VocabFile = "context.vocab"
val m1CpuModelBytes = 13_104_085L
val m1VocabBytes = 109_540L
val m1AssetsDir = layout.buildDirectory.dir("generated/m1Assets")
val m1SourceDir = (project.findProperty("feelimeM1AssetsDir")?.toString()?.takeIf { it.isNotBlank() }
    ?: feelimeEnv("FEELIME_M1_ASSETS_DIR"))?.let { raw ->
    val dir = File(raw)
    // Accept either layout: <root>/pinyin-context/<files> or the
    // pinyin-context directory itself.
    when {
        dir.resolve("pinyin-context/$m1CpuModelFile").isFile -> dir
        dir.name == "pinyin-context" && dir.resolve(m1CpuModelFile).isFile -> dir.parentFile
        else -> dir
    }
}
val prepareM1Assets = tasks.register<Sync>("prepareM1Assets") {
    if (m1SourceDir != null) {
        from(m1SourceDir) { include("pinyin-context/$m1CpuModelFile", "pinyin-context/$m1VocabFile") }
    }
    into(m1AssetsDir)
}
tasks.named("preBuild") { dependsOn(prepareM1Assets) }
// Release/Play builds refuse to ship silently without the bundled M1 pair.
if (gradle.startParameter.taskNames.any {
        it.contains("Release", ignoreCase = true) || it.contains("Play", ignoreCase = true)
    }) {
    val cpu = m1SourceDir?.resolve("pinyin-context/$m1CpuModelFile")
    val vocab = m1SourceDir?.resolve("pinyin-context/$m1VocabFile")
    check(cpu != null && cpu.isFile && cpu.length() == m1CpuModelBytes &&
        vocab != null && vocab.isFile && vocab.length() == m1VocabBytes
    ) {
        "release builds must bundle M1 (assets/pinyin-context/$m1CpuModelFile + $m1VocabFile): " +
            "set -PfeelimeM1AssetsDir=<dir containing pinyin-context/> or FEELIME_M1_ASSETS_DIR in ~/.config/feelime/env.sh"
    }
}

// Keep exact stroke codes for characters the handwriting model cannot emit.
// Filter at build time so the first pen stroke never scans the full dictionary.
val inkStrokeDir = layout.buildDirectory.dir("generated/inkStrokeAssets")
val generateInkStrokes = tasks.register("generateInkStrokes") {
    val dict = file("src/main/assets/engine-data/rime/stroke.dict.yaml")
    val vocab = file("src/main/assets/ochwpro/vocab.json")
    val output = inkStrokeDir.get().file("ochwpro/strokes.tsv").asFile
    inputs.files(dict, vocab)
    outputs.file(output)
    doLast {
        val known = ((groovy.json.JsonSlurper().parse(vocab) as Map<*, *>)["chars"] as List<*>).toSet()
        output.parentFile.mkdirs()
        output.bufferedWriter().use { writer ->
            dict.forEachLine { line ->
                if ('\t' in line && '*' !in line && !line.startsWith('#')) {
                    val (text, code) = line.split('\t', limit = 3)
                    if (text !in known) writer.appendLine("$code\t$text")
                }
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(generateInkStrokes) }

// ASR model bytes live OUTSIDE the repo (never committed): the shared
// per-machine tree (~/.config/feelime/models-xasr, installed by
// scripts/setup-assets.sh) wins; the legacy in-tree copy stays a fallback
// so an existing checkout keeps building unchanged.
val repoModelsDir = File(projectDir, "src/modelAssets/full")
fun sharedModelsDir(): File =
    File(
        feelimeEnv("FEELIME_MODELS_DIR")
            ?: (System.getProperty("user.home") + "/.config/feelime/models-xasr"),
    )
val modelsDir = when {
    sharedModelsDir().isDirectory -> sharedModelsDir()
    repoModelsDir.isDirectory -> repoModelsDir
    else -> null
}
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    systemProperty("feelime.modelsDir", File((modelsDir ?: repoModelsDir).canonicalFile.parentFile, "models-test").absolutePath)
}
val releaseKeystorePath = feelimeEnv("FEELIME_RELEASE_KEYSTORE").orEmpty()
val releaseStorePassword = feelimeEnv("FEELIME_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = feelimeEnv("FEELIME_RELEASE_KEY_ALIAS").orEmpty()
val releaseKeyPassword = feelimeEnv("FEELIME_RELEASE_KEY_PASSWORD")
val releaseSigningConfigured =
    releaseKeystorePath.isNotEmpty() &&
        releaseStorePassword != null &&
        releaseKeyAlias.isNotEmpty() &&
        releaseKeyPassword != null &&
        File(releaseKeystorePath).isFile
val generateModelManifest = tasks.register("generateModelManifest") {
    outputs.dir(modelManifestOut)
    val vad = File(feelimeEnv("FEELIME_ANDROID_DIR")
        ?: (System.getProperty("user.home") + "/.config/feelime/android"), "silero_vad.onnx")
    inputs.file(vad)
    // Without declared inputs the task goes UP-TO-DATE
    // across manifest/dev-urls/model-file edits and ships a stale digest
    // table (silent device-side sha mismatches). The models dir is declared
    // as an input ONLY (not an input dir of the asset merge), so a model
    // byte change reruns digesting without repackaging anything else.
    inputs.file(rootProject.file("models/manifest.json"))
    inputs.file(rootProject.file("models/tinyasr.json"))
    // LAN mirrors are an explicit directDebug-only opt-in. Including this
    // file merely because it exists would leak a private hostname into a
    // release/Play manifest and could make a production build prefer it.
    inputs.property("devModelUrlsRequested", devModelUrlsRequested)
    inputs.property("devModelUrlsPresent", devUrlsFile.isFile)
    if (devModelUrlsRequested && devUrlsFile.isFile) inputs.file(devUrlsFile)
    inputs.property("modelPack", modelPack)
    modelsDir?.let { inputs.dir(it) }
    doLast {
        val outDir = modelManifestOut.get().asFile.resolve("models")
        outDir.mkdirs()
        val manifest = groovy.json.JsonSlurper().parse(rootProject.file("models/manifest.json")) as Map<*, *>
        // When explicitly enabled, prepend LAN mirror prefixes so device
        // tests download from the local nginx instead of the HF mirrors.
        val devUrls = if (devModelUrlsRequested && devUrlsFile.isFile) {
            groovy.json.JsonSlurper().parse(devUrlsFile) as List<*>
        } else {
            null
        }
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        check(sha256(vad) == "2623a2953f6ff3d2c1e61740c6cdb7168133479b267dfef114a4a3cc5bdd788f") {
            "Corrupt Silero VAD model. Run scripts/setup-assets.sh."
        }
        vad.copyTo(outDir.parentFile.resolve(vad.name), overwrite = true)
        var filled = 0
        for (model in manifest["models"] as List<MutableMap<Any?, Any?>>) {
            val files = model["files"] as List<Map<*, *>>
            val modelDir = (files.first()["path"] as String).substringBefore('/')
            if (devUrls != null) {
                val existing = (model["urls"] as? List<*>)?.filterIsInstance<String>().orEmpty()
                // dev-models.sh serves the local, engine-shaped tree
                // (asr-model/, final-model/, punctuation/). Keep the public
                // mirrors at repository root names via downloadPath, while
                // scoping this one LAN prefix to the matching local folder.
                // gzip-backed files (gunzip=true, e.g. the streaming encoder)
                // cannot be served raw here - download them via the public
                // gitee/github sources instead.
                val devPrefixes = devUrls.filterIsInstance<String>().map { raw ->
                    val prefix = if (raw.endsWith('/')) raw else "$raw/"
                    if (prefix.endsWith("$modelDir/")) prefix else "$prefix$modelDir/"
                }
                model["urls"] = devPrefixes + existing
            }
            val bundledLocally = File(modelsDir ?: repoModelsDir, modelDir).isDirectory
            check(model["bundled"] == true || model["role"] == "asr-xasr-streaming" || !bundledLocally) {
                "Unexpected legacy model $modelDir. Run scripts/setup-assets.sh in a clean model directory."
            }
            for (file in model["files"] as List<MutableMap<Any?, Any?>>) {
                val local = File(modelsDir ?: repoModelsDir, "${file["path"]}")
                if (model["bundled"] == true && modelPack == "full") {
                    check(local.isFile && local.length() == (file["bytes"] as Number).toLong() &&
                        sha256(local) == file["sha256"]) {
                        "Missing or corrupt X-ASR model ${file["path"]}. Run scripts/setup-assets.sh."
                    }
                    filled += 1
                }
                // gunzip 文件的 downloadSha256/downloadBytes 是 distribution
                // 已发布 .gz 附件的静态指纹（gzip 头含实现差异，本地无法离线
                // 复现）；只做 schema 完整性检查。指纹与附件的对应关系由
                // ModelManifestTest 的 pin 测试守住：encoder 换版必须重发布。
                if (file["gunzip"] == true) {
                    val wireSha = file["downloadSha256"] as? String
                    val wireBytes = (file["downloadBytes"] as? Number)?.toLong()
                    check(modelPack != "full" || model["bundled"] != true || local.isFile) { "gunzip file ${file["path"]} missing from local model tree" }
                    check(!wireSha.isNullOrEmpty() && wireSha.length == 64 && wireBytes != null && wireBytes > 0) {
                        "gunzip file ${file["path"]} needs static downloadSha256/downloadBytes"
                    }
                }
            }
        }
        // TinyASR language packs are always optional, even in full builds.
        val tiny = groovy.json.JsonSlurper().parse(rootProject.file("models/tinyasr.json")) as Map<*, *>
        val languages = mutableSetOf<String>()
        for (file in tiny["files"] as List<Map<String, Any>>) {
            val path = (file.getValue("downloadPath") as String).removeSuffix(".gz")
            val id = "tinyasr-" + path.removeSuffix(".tzf")
            val codes = file.getValue("languages") as List<String>
            check(codes.isNotEmpty() && codes.all { languages.add(it) })
            val spec = file - "languages" + mapOf("path" to "$id/$path", "gunzip" to true)
            (manifest["models"] as MutableList<Any>).add(mapOf(
                "id" to id, "role" to id, "title" to "TinyASR · $path",
                "version" to file["sha256"], "sources" to tiny["sources"],
                "languages" to codes, "files" to listOf(spec),
            ))
        }
        File(outDir, "manifest.json").writeText(
            groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(manifest)),
        )
        logger.lifecycle(
            "model manifest: $filled bundled files verified" +
                if (devUrls != null) " (directDebug LAN URLs explicitly enabled)" else "",
        )
    }
}
tasks.named("preBuild") { dependsOn(generateModelManifest) }

// Release always uses the audited in-tree assets. Debug can override the
// whole directory to exercise a rebuilt decoder or an optional neural model.
val bundledChineseEngine = file("src/feelime")
val pinyinDir = feelimeEnv("FEELIME_PINYIN_DIR")?.let { file(it) }
android {
    namespace = "com.feelime.ime"
    compileSdk = 36
    // AGP's assetPacks set is bundle-global rather than flavor-scoped. Keep
    // the install-time pack declared unconditionally so every Play bundle
    // entry point (bundlePlay*, bundleRelease, and wrapper/CI invocations)
    // carries the model bytes. Direct distribution is shipped as APK only;
    // direct AAB tasks are rejected below instead of producing an ambiguous
    // AAB with a Play asset-pack dependency.
    assetPacks += listOf(":feelime-models")

    // Thin build (design §12.3): -PfeelimeModels=thin excludes the ~200MB ASR
    // models from assets (276MB -> 64MB APK); they then come from a
    // download source (ModelStore) instead of being packaged.
    // Default "full" keeps every existing script/output path unchanged;
    // the model files live in ~/.config/feelime/models-xasr (installed by
    // scripts/setup-assets.sh, never committed; in-tree fallback:
    // src/modelAssets/full).
    // The direct asset merge below declares this property and clears its
    // output when it changes, so full↔thin transitions cannot retain stale
    // model bytes in an incremental build.
    defaultConfig {
        applicationId = "com.feelime.ime"
        if (project.findProperty("feelimeEngineBench") == "true") {
            testInstrumentationRunner = "com.feelime.ime.engine.EngineBenchmark"
        }
        minSdk = 26
        targetSdk = 36
        val manifest = groovy.json.JsonSlurper().parse(rootProject.file("third_party/manifest.json")) as Map<*, *>
        val index = (manifest["outputs"] as List<*>).filterIsInstance<Map<*, *>>()
            .single { it["apkPath"] == "assets/pinyin.fpy" }
        buildConfigField("long", "PINYIN_BYTES", index["bytes"].toString() + "L")
        buildConfigField("String", "PINYIN_SHA256", "\"" + index["sha256"] + "\"")
        buildConfigField("boolean", "FEELIME_ONLY", "false")
        buildConfigField("boolean", "PINYIN_NEURAL", "false")
        versionCode = 92
        // versionName 在 debug 构建追加北京时间和 commit 后缀（androidComponents
        // 段）：测试包连续重装时 OS/安装器不再识别成同一版本（用户
        // 2026-10-04 裁定）。release 恒纯净版本号。
        versionName = "1.8.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("direct") {
            dimension = "distribution"
            buildConfigField("boolean", "PLAY_DISTRIBUTION", "false")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "PLAY_DISTRIBUTION", "true")
        }
    }

    sourceSets {
        if (modelPack == "full") {
            // Full model bytes belong to direct APKs only.  Play receives the
            // same tree through the install-time PAD pack below; keeping this
            // source set flavor-specific prevents duplicate bundle assets.
            getByName("direct") { assets.srcDir(fullAssetsDir) }
        } else {
            // Thin build ships the 6.6MB handwriting model (issue #32: small
            // enough to bundle, saves every thin user the first-run download);
            // the ~200MB ASR tree stays excluded and downloads on demand. The
            // subtree is copied into a generated dir to keep the packaged
            // path `handwriting/model.onnx` identical to the full build.
            modelsDir?.let { getByName("direct").assets.srcDir(thinInkAssetsDir) }
        }
        getByName("main") {
            // The sha-verified model manifest travels with
            // both build flavours (see generateModelManifest).
            assets.srcDir(modelManifestOut)
            assets.srcDir(inkStrokeDir)
            assets.srcDir(m1AssetsDir)
        }
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("feelimeRelease") {
                storeFile = File(releaseKeystorePath)
                storePassword = releaseStorePassword!!
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword!!
            }
        }
    }

    buildTypes {
        debug {
            if (project.findProperty("feelimeOnly") == "true") {
                buildConfigField("boolean", "FEELIME_ONLY", "true")
            }
            (pinyinDir ?: bundledChineseEngine).let { dir ->
                check((pinyinDir == null || dir.resolve("assets/pinyin.fpy").isFile) &&
                    dir.resolve("jniLibs/arm64-v8a/libfeelime.so").isFile) {
                    "Run libfeelime/tools/prepare-android.sh before enabling FEELIME_PINYIN_DIR"
                }
                val neural = dir.resolve("assets/pinyin.onnx").isFile
                check(neural == dir.resolve("assets/pinyin.vocab").isFile) { "Incomplete pinyin model" }
                buildConfigField("boolean", "PINYIN_NEURAL", neural.toString())
                sourceSets.getByName("debug").apply {
                    assets.srcDir(pinyinDir?.resolve("assets") ?: pinyinAssets)
                    jniLibs.srcDir(dir.resolve("jniLibs"))
                }
            }
            // 与正式包共存（Play/直装 release 是 com.feelime.ime）：debug
            // 加 .dev 后缀 + 名称带 Dev（下面的 devNameRes 覆盖 app_name /
            // ime_name，locale 语义正确），装机互不覆盖——Play 灰度装正式包后
            // 真机仍能装 debug 迭代，两套数据目录独立。verify 套件的 PKG 解析
            // 跟随（device_verify.py 探测逻辑）。
            //
            // 同一台设备上几个分支的验收包并存：FEELIME_APP_ID_SUFFIX=.dev2
            // 换掉后缀，包名、数据目录、输入法 id 都跟着变，名称用同一个
            // 后缀（Feelime Dev2）。套件要显式给 FEELIME_PKG（默认只探测 .dev）。
            val appIdSuffix = feelimeEnv("FEELIME_APP_ID_SUFFIX") ?: ".dev"
            check(appIdSuffix.matches(Regex("\\.[A-Za-z0-9_]+"))) { "FEELIME_APP_ID_SUFFIX must look like .dev2" }
            applicationIdSuffix = appIdSuffix
            // resValue 不能带 locale：输入法名称中英各一份，这里生成一个 debug
            // 资源目录。只在内容变化时写，免得每次配置都让资源合并重跑。
            val devLabel = "Feelime " + appIdSuffix.substring(1).replaceFirstChar { it.uppercaseChar() }
            val devRes = layout.buildDirectory.dir("generated/devNameRes").get().asFile
            mapOf(
                "values" to "$devLabel 中英语音输入法",
                "values-en" to "$devLabel Chinese-English voice keyboard",
            ).forEach { (locale, imeName) ->
                val xml = "<resources>\n" +
                    "    <string name=\"app_name\">$devLabel</string>\n" +
                    "    <string name=\"ime_name\">$imeName</string>\n" +
                    "</resources>\n"
                val file = File(devRes, "$locale/strings.xml")
                if (!file.isFile || file.readText() != xml) {
                    file.parentFile.mkdirs()
                    file.writeText(xml)
                }
            }
            sourceSets.getByName("debug").res.srcDir(devRes)
            val debugKeystore = feelimeEnv("FEELIME_DEBUG_KEYSTORE")
            val debugStorePassword = feelimeEnv("FEELIME_DEBUG_STORE_PASSWORD")
            val debugKeyAlias = feelimeEnv("FEELIME_DEBUG_KEY_ALIAS")
            val debugKeyPassword = feelimeEnv("FEELIME_DEBUG_KEY_PASSWORD")
            if (debugKeystore != null && debugStorePassword != null &&
                debugKeyAlias != null && debugKeyPassword != null &&
                File(debugKeystore).isFile
            ) {
                val config = signingConfigs.create("feelimeDebug") {
                    storeFile = File(debugKeystore)
                    storePassword = debugStorePassword
                    keyAlias = debugKeyAlias
                    keyPassword = debugKeyPassword
                }
                config.enableV1Signing = true
                config.enableV2Signing = true
                signingConfig = config
            } else {
                // Keep the known-good debug signing setup used by asr-demo. AGP
                // emits a v2-signed APK for this minSdk, accepted by the test phone.
                signingConfig = signingConfigs.getByName("debug").apply {
                    enableV1Signing = true
                    enableV2Signing = true
                }
            }
        }
        release {
            sourceSets.getByName("release").apply {
                assets.srcDir(pinyinAssets)
                jniLibs.srcDir(bundledChineseEngine.resolve("jniLibs"))
            }
            // R8 minify + 资源收缩（Play App optimization）：keep 规则只保
            // 按名字/注解反射找代码的面（JNI 符号绑定、JS bridge、sherpa）。
            isMinifyEnabled = true
            isShrinkResources = true
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("feelimeRelease")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    androidResources {
        // Keep the audited Mozc source for offline tests, omit it from all APKs.
        ignoreAssetsPatterns.add("mozc.data")
        noCompress += listOf("onnx", "tokens.txt", "vocab")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // 仅 x86 ABI 需要：sherpa static-link 变体只在该 ABI 仍带
            // libonnxruntime.so（arm64/armv7/x86_64 都已静态化），而
            // abiFilters 只出 arm64-v8a——merge 任务仍会撞名，兜底去重。
            pickFirsts += "**/libonnxruntime.so"
        }
    }
}

if (project.findProperty("feelimeOnly") == "true") {
    androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
        variant.packaging.jniLibs.excludes.addAll("**/libfeelime_rime.so", "**/libfeelime_smoke.so")
    }
}

// AGP's mergeAssets task does not treat an arbitrary Gradle property as an
// input. Bind the model mode explicitly and clear the merge output before a
// mode-changing execution; this makes a thin build safe immediately after a
// full build without requiring a manual clean.
// Both APK and Play must exclude cached streaming files from earlier releases.
val prepareFullModelAssets = tasks.register<Sync>("prepareFullModelAssets") {
    from(modelsDir ?: repoModelsDir) {
        include("xasr-punct-final/**", "handwriting/**")
    }
    into(fullAssetsDir)
}

tasks.register<Sync>("prepareThinInkAssets") {
    // Sync (not Copy): files removed from the source tree (e.g. stale
    // model backups) must not linger in the generated dir and ride along
    // into the APK for the rest of the build tree's life.
    val models = modelsDir
    if (models != null) {
        from(File(models, "handwriting")) { into("handwriting") }
        into(thinInkAssetsDir)
    }
}

tasks.configureEach {
    if (name == "mergeDirectDebugAssets" || name == "mergeDirectReleaseAssets" ||
        name == "packageDirectDebug" || name == "packageDirectRelease"
    ) {
        inputs.property("feelimeModels", modelPack)
    }
    if (name.startsWith("mergeDirect") || name.startsWith("packageDirect") ||
        name.contains("LintVitalReportModel")
    ) {
        if (modelPack == "thin") dependsOn("prepareThinInkAssets")
        else dependsOn(prepareFullModelAssets)
    }
}

// AGP 8.10's CLEAN packager still opens an existing ZIP; removed model
// entries leave large unused regions. Recreate only the APK and package
// state on a model-mode switch. Ordinary asset edits keep incremental merge.
tasks.withType<com.android.build.gradle.tasks.PackageAndroidArtifact>().configureEach {
    if (name == "packageDirectDebug" || name == "packageDirectRelease") {
        val modeStamp = layout.buildDirectory.file("intermediates/feelime-model-mode/$name.txt")
        outputs.file(modeStamp).withPropertyName("feelimeModelMode")
        doFirst {
            val stamp = modeStamp.get().asFile
            if (!stamp.isFile || stamp.readText().trim() != modelPack) {
                outputDirectory.get().asFile.walkTopDown()
                    .filter { it.isFile && (it.extension == "apk" || it.name.endsWith(".apk.idsig")) }
                    .forEach { check(it.delete()) { "Cannot remove stale APK: $it" } }
                val state = incrementalFolder.get().asFile
                check(!state.exists() || state.deleteRecursively()) {
                    "Cannot reset APK packaging state: $state"
                }
                logger.lifecycle("$name: rebuilding APK for model mode $modelPack")
            }
        }
        doLast {
            modeStamp.get().asFile.apply {
                parentFile.mkdirs()
                writeText(modelPack)
            }
        }
    }
}

// Keep the pre-flavor verification command usable. AGP's flavor-aware
// variants are the source of truth; this lifecycle task deliberately runs
// both debug test suites so a generic `testDebugUnitTest` cannot silently
// validate only one distribution.
tasks.register("testDebugUnitTest") {
    group = "verification"
    description = "Runs directDebug and playDebug JVM unit tests."
    dependsOn("testDirectDebugUnitTest", "testPlayDebugUnitTest")
}

// `assembleDebug` remains AGP's aggregate task for both flavors.  Preserve
// the historical APK path consumed by the device scripts by copying the
// direct debug artifact after both flavor APKs have been assembled.  The
// flavor-specific paths remain the canonical outputs.
tasks.matching { it.name == "assembleDebug" }.configureEach {
    doLast {
        val directApk = layout.buildDirectory
            .file("outputs/apk/direct/debug/app-direct-debug.apk")
            .get().asFile
        check(directApk.isFile) { "missing direct debug APK: $directApk" }
        val legacyApk = layout.buildDirectory
            .file("outputs/apk/debug/app-debug.apk")
            .get().asFile
        legacyApk.parentFile.mkdirs()
        directApk.copyTo(legacyApk, overwrite = true)
        logger.lifecycle("legacy debug APK: ${legacyApk.relativeTo(projectDir)} (from directDebug)")
    }
}

tasks.configureEach {
    if (name == "bundleDirectDebug" || name == "bundleDirectRelease" ||
        name == "packageDirectDebugBundle" || name == "packageDirectReleaseBundle"
    ) {
    doFirst {
        throw GradleException(
            "direct AAB is unsupported: build :app:assembleDirectDebug/Release; " +
                "the install-time model pack is reserved for Play bundles",
        )
    }
    }
}

tasks.register("checkReleaseSigning") {
    group = "verification"
    description = "Fails unless release signing credentials are supplied through FEELIME_RELEASE_* environment variables."
    doLast {
        check(releaseSigningConfigured) {
            "Release signing is not configured; set FEELIME_RELEASE_KEYSTORE, " +
                "FEELIME_RELEASE_STORE_PASSWORD, FEELIME_RELEASE_KEY_ALIAS, and " +
                "FEELIME_RELEASE_KEY_PASSWORD. The current release artifact is unsigned and not publishable."
        }
        logger.lifecycle("release signing configured from FEELIME_RELEASE_* (keystore path withheld)")
    }
}

dependencies {
    // sherpa-onnx 必须「static-link-onnxruntime」变体：它把 onnxruntime 1.27.1
    // 静态链进 libsherpa-onnx-jni.so，APK 里不再有 sherpa 版的
    // libonnxruntime.so。普通变体与 onnxruntime-android 的同名 so 不能共存——
    // 两边都带 GNU symbol version（OrtGetApiBase@VERS_1.27.1 vs @VERS_1.27.0，
    // Maven 无 1.27.1），dlopen 会因版本失配报 cannot locate symbol
    // （真机实测 2026-09-21）。手写识别（issue #28）因此只能用本变体。
    val aarName = "sherpa-onnx-static-link-onnxruntime-1.13.6-feelime-context1.aar"
    val sharedAarDir = File(
        feelimeEnv("FEELIME_ANDROID_DIR")
            ?: (System.getProperty("user.home") + "/.config/feelime/android"),
    )
    val sherpaAar = sequenceOf(File(sharedAarDir, aarName), File(projectDir, "libs/$aarName"))
        .firstOrNull { it.isFile }
        ?: throw GradleException(
            "$aarName not found - run scripts/setup-assets.sh (installs to " +
                "~/.config/feelime/android) or place a copy in app/libs/",
        )
    implementation(files(sherpaAar))
    // 手写识别推理（design/handwriting.md §1）：Maven Central 没有 1.27.1
    // （1.27.0 直跳 1.28.0），取 1.27.0——APK 里唯一的 libonnxruntime.so
    // 就是它，配合 onnxruntime4j_jni（VERS_1.27.0）成对加载。
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")
    implementation("androidx.autofill:autofill:1.1.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // JVM tests cover org.json-based parsers (GithubReleaseSource) - the
    // spike project established this pattern.
    testImplementation("org.json:json:20240303")
}

// 同一次构建的 direct / play 共用时间戳。只有 Dev 包追加版本后缀。
androidComponents {
    val buildTime = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)
        .withZone(ZoneId.of("Asia/Shanghai")).format(Instant.now())
    val shortCommit = providers.exec {
        commandLine("git", "rev-parse", "--short", "HEAD")
    }.standardOutput.asText.map { it.trim() }

    onVariants(selector().withBuildType("debug")) { variant ->
        val output = variant.outputs.single()
        val version = "${output.versionName.get()}.$buildTime.${shortCommit.get()}"
        output.versionName.set(version)

        // 保留 AGP 的固定装机路径，另给每个渠道输出一份可直接分享的 APK。
        val channel = variant.flavorName
        val label = variant.applicationId.get().substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
        val fileName = "Feelime-$label-$version-$channel-$modelPack.apk"
        val apkDir = variant.artifacts.get(SingleArtifact.APK)
        val suffix = variant.name.replaceFirstChar { it.uppercaseChar() }
        val export = tasks.register<Sync>("export${suffix}Apk") {
            from(apkDir) { include("*.apk") }
            into(layout.buildDirectory.dir("outputs/dev/$channel/$modelPack"))
            rename { fileName }
            doLast { logger.lifecycle("Dev APK: ${destinationDir.resolve(fileName)}") }
        }
        tasks.matching { it.name == "assemble$suffix" }.configureEach { dependsOn(export) }
    }
}
