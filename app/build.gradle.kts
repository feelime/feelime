import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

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

// fail-fast audit binding the production engine artifacts in this
// tree to the audited third_party/manifest.json outputs, and the runtime
// engine-data/MANIFEST.json entries, before anything is packaged.
val checkEngineArtifacts = tasks.register("checkEngineArtifacts") {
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
        var bound = 0
        for (entry in outputs) {
            val rel = entry["path"] as String
            val production = when {
                // Production copies: the app ships these bytes (the spike APK
                // reuses the same files via its sourceSets).
                rel.startsWith("app/src/main/assets/engine-data/") && !rel.endsWith("MANIFEST.json") ->
                    rootProject.file(rel)
                rel.startsWith("app/src/main/jniLibs/arm64-v8a/") ->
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
        // luna_pinyin.table.txt（18MB，txt 还在 noCompress 名单里）拷回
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

        // 可加载键位策略（14 键等外挂）：layout/manifest 必须与产物一致，
        // 且 manifest 登记的 table 哈希必须就是随包 table——prism 的音节
        // 编号与 table 耦合，源漂移会静默错词。清单外的 .schema.yaml/
        // .prism.bin 一律拒收，防止生成器换名后旧产物混进 APK。
        val addonsDir = File(projectDir, "src/main/assets/keyboard-addons")
        // 随包 demo 必须在，否则「键盘布局=14」会静默回落 26。放在
        // isDirectory 之外：整个目录缺失时同样要拦住。
        if (!File(addonsDir, "kb14").isDirectory) {
            failures += "keyboard-addons/kb14: demo add-on missing"
        }
        if (addonsDir.isDirectory) {
            // 目录直属杂文件（非外挂目录）也会被打包。
            addonsDir.listFiles().orEmpty().filter { it.isFile }.forEach {
                failures += "keyboard-addons/${it.name}: stray file at addon root"
            }
            val shippedTable = File(projectDir, "src/main/assets/engine-data/rime/luna_pinyin.table.bin")
            val shippedTableSha = sha256(shippedTable)
            val builtInSchemaIds = File(projectDir, "src/main/assets/engine-data/rime")
                .listFiles().orEmpty()
                .filter { it.name.endsWith(".schema.yaml") }
                .map { it.name.removeSuffix(".schema.yaml") }
                .toSet()
            val addonSchemaIds = mutableSetOf<String>()
            addonsDir.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                val manifestFile = File(dir, "manifest.json")
                val layoutFile = File(dir, "layout.json")
                if (!manifestFile.isFile || !layoutFile.isFile) {
                    failures += "keyboard-addon ${dir.name}: missing manifest.json/layout.json"
                    return@forEach
                }
                val manifest = groovy.json.JsonSlurper().parse(manifestFile) as Map<*, *>
                val layout = groovy.json.JsonSlurper().parse(layoutFile) as Map<*, *>
                val id = manifest["id"] as? String
                if (id != dir.name || layout["id"] != id) {
                    failures += "keyboard-addon ${dir.name}: id mismatch in manifest/layout"
                }
                val version = manifest["version"] as? String
                if (version.isNullOrBlank() || version != layout["version"]) {
                    failures += "keyboard-addon ${dir.name}: version missing or mismatched manifest/layout"
                }
                if ((manifest["formatVersion"] as? Number)?.toInt() != 1 ||
                    (layout["formatVersion"] as? Number)?.toInt() != 1
                ) {
                    failures += "keyboard-addon ${dir.name}: unsupported formatVersion"
                }
                if (manifest["tableSha256"] != shippedTableSha) {
                    failures += "keyboard-addon ${dir.name}: tableSha256 does not match shipped luna_pinyin.table.bin"
                }
                val entries = manifest["schemas"] as List<Map<*, *>>
                if (entries.isEmpty()) {
                    failures += "keyboard-addon ${dir.name}: manifest declares no schemas"
                }
                val slots = entries.map { it["slot"] as String }
                if (slots.size != slots.toSet().size) {
                    failures += "keyboard-addon ${dir.name}: duplicate schema slot in manifest"
                }
                val layoutSchemas = layout["schemas"] as Map<*, *>
                // 整份 slot→id 映射必须逐项相等：只比 slot 集合会放过
                // 「自然码/小鹤的值互换」（两项都在、都不冲突）。
                val manifestMap = entries.associate {
                    (it["slot"] as String) to (it["id"] as String)
                }
                val layoutMap = layoutSchemas.entries.associate {
                    it.key.toString() to it.value.toString()
                }
                if (layoutMap != manifestMap) {
                    failures += "keyboard-addon ${dir.name}: layout slot→id $layoutMap " +
                        "!= manifest $manifestMap"
                }
                val modes = (layout["modes"] as List<*>).map { it.toString() }.toSet()
                if ("pinyin" in modes && "pinyin" !in slots) {
                    failures += "keyboard-addon ${dir.name}: pinyin mode declared but no pinyin slot"
                }
                if ("double-pinyin" in modes) {
                    for (scheme in listOf("ziranma", "flypy", "sogou", "ziguang")) {
                        if (scheme !in slots) {
                            failures += "keyboard-addon ${dir.name}: double-pinyin mode needs slot $scheme"
                        }
                    }
                }
                val listed = mutableSetOf<String>()
                for (entry in entries) {
                    val schemaId = entry["id"] as String
                    if (schemaId in builtInSchemaIds || !addonSchemaIds.add(schemaId)) {
                        failures += "keyboard-addon ${dir.name}: schema id $schemaId collides " +
                            "with a built-in schema or another add-on"
                    }
                    val schema = File(dir, "schemas/$schemaId.schema.yaml")
                    val prism = File(dir, "schemas/$schemaId.prism.bin")
                    listed += schema.name
                    listed += prism.name
                    for ((file, key) in listOf(schema to "schemaSha256", prism to "prismSha256")) {
                        if (!file.isFile) {
                            failures += "keyboard-addon ${dir.name}: missing ${file.name}"
                            continue
                        }
                        if (sha256(file) != entry[key] as String) {
                            failures += "keyboard-addon ${dir.name}: ${file.name} hash mismatch"
                        }
                    }
                    if (prism.isFile &&
                        prism.length() != (entry["prismBytes"] as Number).toLong()
                    ) {
                        failures += "keyboard-addon ${dir.name}: ${prism.name} size mismatch"
                    }
                    // 零字节产物配上自洽的空哈希也能过上面几关。
                    if (schema.isFile && schema.length() == 0L) {
                        failures += "keyboard-addon ${dir.name}: empty ${schema.name}"
                    }
                    if (prism.isFile && prism.length() == 0L) {
                        failures += "keyboard-addon ${dir.name}: empty ${prism.name}"
                    }
                    // schema 里的分组投影必须等于 layout rows 推出的映射：
                    // 只换 rows 不重生成时，键面发的代表码与 prism 对不上。
                    if (schema.isFile) {
                        val mapping = mutableMapOf<Char, Char>()
                        val rows = layout["rows"] as List<Map<*, *>>
                        rows.forEach { row ->
                            val groups = row["keys"] as? List<*>
                            if (groups == null) {
                                failures += "keyboard-addon ${dir.name}: rows[].keys " +
                                    "must be an array of group strings"
                            } else groups.forEach { group ->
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
                            failures += "keyboard-addon ${dir.name}: layout rows miss " +
                                "letters $uncovered"
                        }
                        val expected = source.map { mapping[it] ?: it }.joinToString(separator = "")
                        // 取最后一条同源规则：生成器追加在 algebra 末尾，
                        // 基底自己的同源小写映射不能冒充分组投影。
                        val match = Regex("xlit/$source/([a-z]{26})/")
                            .findAll(schema.readText()).lastOrNull()
                        if (match == null) {
                            failures += "keyboard-addon ${dir.name}: ${schema.name} missing grouped xlit"
                        } else if (match.groupValues[1] != expected) {
                            failures += "keyboard-addon ${dir.name}: ${schema.name} xlit " +
                                "${match.groupValues[1]} != layout rows $expected"
                        }
                    }
                }
                for (schemaId in layoutSchemas.values.map { it.toString() }) {
                    if (entries.none { it["id"] == schemaId }) {
                        failures += "keyboard-addon ${dir.name}: layout schema $schemaId not in manifest"
                    }
                }
                // 递归核对整份外挂目录（不只 schemas/）：清单外文件一律拒收。
                dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(dir).invariantSeparatorsPath
                    val ok = rel == "layout.json" || rel == "manifest.json" ||
                        (rel.startsWith("schemas/") && rel.removePrefix("schemas/") in listed)
                    if (!ok) {
                        failures += "keyboard-addon ${dir.name}: unlisted $rel"
                    }
                }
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
// ~/.config/feelime/models tree or the legacy in-tree fallback, installed by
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

// ASR model bytes live OUTSIDE the repo (never committed): the shared
// per-machine tree (~/.config/feelime/models, installed by
// scripts/setup-assets.sh) wins; the legacy in-tree copy stays a fallback
// so an existing checkout keeps building unchanged.
val repoModelsDir = File(projectDir, "src/modelAssets/full")
fun sharedModelsDir(): File =
    File(
        feelimeEnv("FEELIME_MODELS_DIR")
            ?: (System.getProperty("user.home") + "/.config/feelime/models"),
    )
val modelsDir = when {
    sharedModelsDir().isDirectory -> sharedModelsDir()
    repoModelsDir.isDirectory -> repoModelsDir
    else -> null
}
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    systemProperty("feelime.modelsDir", (modelsDir ?: repoModelsDir).absolutePath)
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
    // Without declared inputs the task goes UP-TO-DATE
    // across manifest/dev-urls/model-file edits and ships a stale digest
    // table (silent device-side sha mismatches). The models dir is declared
    // as an input ONLY (not an input dir of the asset merge), so a model
    // byte change reruns digesting without repackaging anything else.
    inputs.file(rootProject.file("models/manifest.json"))
    // LAN mirrors are an explicit directDebug-only opt-in. Including this
    // file merely because it exists would leak a private hostname into a
    // release/Play manifest and could make a production build prefer it.
    inputs.property("devModelUrlsRequested", devModelUrlsRequested)
    inputs.property("devModelUrlsPresent", devUrlsFile.isFile)
    if (devModelUrlsRequested && devUrlsFile.isFile) inputs.file(devUrlsFile)
    inputs.dir(modelsDir ?: repoModelsDir).skipWhenEmpty()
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
            // Download-only models (X-ASR, issue #120) never sit in the local
            // tree - that would package them into full APKs; the static
            // digests in the repo manifest are what ships for them.
            val bundledLocally = File(modelsDir ?: repoModelsDir, modelDir).isDirectory
            // A download-only set (issue #120: assembled from several upstream
            // models, nothing to import) must never sit in the local tree:
            // full builds package that tree as-is.
            check(model["importable"] != false || !bundledLocally) {
                "download-only model ${model["id"]} must not be in the local model tree ($modelDir/)"
            }
            for (file in model["files"] as List<MutableMap<Any?, Any?>>) {
                val local = File(modelsDir ?: repoModelsDir, "${file["path"]}")
                if (local.isFile) {
                    file["bytes"] = local.length()
                    file["sha256"] = sha256(local)
                    filled += 1
                }
                // gunzip 文件的 downloadSha256/downloadBytes 是 distribution
                // 已发布 .gz 附件的静态指纹（gzip 头含实现差异，本地无法离线
                // 复现）；只做 schema 完整性检查。指纹与附件的对应关系由
                // ModelManifestTest 的 pin 测试守住：encoder 换版必须重发布。
                if (file["gunzip"] == true) {
                    val wireSha = file["downloadSha256"] as? String
                    val wireBytes = (file["downloadBytes"] as? Number)?.toLong()
                    check(!bundledLocally || local.isFile) { "gunzip file ${file["path"]} missing from local model tree" }
                    check(!wireSha.isNullOrEmpty() && wireSha.length == 64 && wireBytes != null && wireBytes > 0) {
                        "gunzip file ${file["path"]} needs static downloadSha256/downloadBytes"
                    }
                }
            }
        }
        File(outDir, "manifest.json").writeText(
            groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(manifest)),
        )
        logger.lifecycle(
            "model manifest: $filled file digests filled from local copies" +
                if (devUrls != null) " (directDebug LAN URLs explicitly enabled)" else "",
        )
    }
}
tasks.named("preBuild") { dependsOn(generateModelManifest) }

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
    // the model files live in ~/.config/feelime/models (installed by
    // scripts/setup-assets.sh, never committed; in-tree fallback:
    // src/modelAssets/full).
    // The direct asset merge below declares this property and clears its
    // output when it changes, so full↔thin transitions cannot retain stale
    // model bytes in an incremental build.
    defaultConfig {
        applicationId = "com.feelime.ime"
        minSdk = 26
        targetSdk = 36
        versionCode = 83
        // versionName 在 debug 构建追加 commit 后缀（androidComponents
        // 段）：测试包连续重装时 OS/安装器不再识别成同一版本（用户
        // 2026-10-04 裁定）。release 恒纯净版本号。
        versionName = "1.5.0"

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
            getByName("direct") { modelsDir?.let { assets.srcDirs(it) } }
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
        noCompress += listOf("onnx", "txt", "vocab")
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

// AGP's mergeAssets task does not treat an arbitrary Gradle property as an
// input. Bind the model mode explicitly and clear the merge output before a
// mode-changing execution; this makes a thin build safe immediately after a
// full build without requiring a manual clean.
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
    // Anything consuming main/direct assets (merge, package, lint model
    // writers) must see the copied handwriting subtree first in thin mode.
    if (modelPack == "thin" &&
        (name.startsWith("mergeDirect") || name.startsWith("packageDirect") ||
            name.contains("LintVitalReportModel"))
    ) {
        dependsOn("prepareThinInkAssets")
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    // JVM tests cover org.json-based parsers (GithubReleaseSource) - the
    // spike project established this pattern.
    testImplementation("org.json:json:20240303")
}

// debug 构建 versionName 追加 commit 后缀（2026-10-04 用户裁定）：
// dev 测试包连发时 OS/安装器不再识别成同一版本（同 versionName 重装
// 在部分 ROM 上会复用缓存/提示异常）。git 不可用（源码包场景）时静默
// 回落纯净版本号。release 不动。
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        val short = providers.exec {
            commandLine("git", "rev-parse", "--short", "HEAD")
        }.standardOutput.asText.get().trim()
        if (short.isNotEmpty()) {
            variant.outputs.forEach { output ->
                output.versionName.set(output.versionName.get() + "." + short)
            }
        }
    }
}
