package com.feelime.ime.engine

import android.content.Context
import com.feelime.ime.nativeengine.NativeSmoke
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray

/**
 * v3 声明式引擎键盘：包里只有键位分组，没有 schema/prism。
 *
 * 键面点按发送的是「组代表码」，引擎侧要有一份把音节拼写投影到这些码的
 * prism。用户首次选用该键盘时按当前随包 table 现场生成（安装不生成，
 * 装而不用不付代价）：从配套 base prism 取出
 * 全部拼写，把每个字母换成它所在组的代表码，再加一条 `<X>音节` 的精确
 * 选音节别名，最后写出 `<schemaId>.prism.bin` 与改好 schema_id/prism 引用
 * 的 schema yaml。这样用户可以自由定义任意分组（14 键、18 键……），不必
 * 随包发行预编译产物，也不会遇到换表后音节编号错配。
 *
 * 拾取别名用大写 X 作前缀：它在物理码集合（a-z、`;`）之外，任何分组都
 * 不会和投影码撞车；旧 v1 包的 `vv` 前缀会继承源拼写的缩写扇出（vvai
 * 会先给「啊」），生成器逐个音节写的别名则是精确的。
 */
object DeclarativeKeyboard {
    const val FORMAT_VERSION = 3
    const val PICK_PREFIX = "X"
    /** 生成规则版本：builder 语义/别名策略变化时 bump，让 .gen 失效重编。 */
    private const val GEN_VERSION = 3

    /** base prism 可能用到的键字符；不含 X，避免把拾取别名当源拼写枚举。 */
    private const val BASE_ALPHABET = "abcdefghijklmnopqrstuvwxyz;"

    private val SCHEME_BASE = mapOf(
        "pinyin" to "luna_pinyin",
        "ziranma" to "ziranma_double_pinyin",
        "flypy" to "double_pinyin_flypy",
        "sogou" to "double_pinyin_sogou",
        "ziguang" to "double_pinyin_ziguang",
    )

    private val lock = Any()

    /** 包声明的方案必须落在随包 base 范围内；T9 不走 v3。 */
    fun baseFor(mode: InputMode, scheme: String): String? = when (mode) {
        InputMode.PINYIN -> SCHEME_BASE[scheme].takeIf { scheme == "pinyin" }
        InputMode.DOUBLE_PINYIN -> SCHEME_BASE[scheme].takeIf { scheme != "pinyin" }
        else -> null
    }

    fun schemaId(packageId: String, versionCode: Int, scheme: String): String =
        "kb_" + sha256(packageId.toByteArray()).take(10) + "_v" + versionCode + "_" + scheme

    /** 会话实际可用的点选别名前缀；null=该键盘没有别名通道。
     *  v1 builtin（26 键重排，引用随包原 schema）没有预编译 vv 别名，
     *  仍按普通 26 键解析；有自编译变体的 v1 分组包才走 vv。 */
    fun pickPrefix(addon: InstalledKeyboard): String? = when {
        addon.formatVersion >= FORMAT_VERSION -> PICK_PREFIX
        addon.variants.values.any { !it.builtin } -> "vv"
        else -> null
    }

    fun schemaId(addon: InstalledKeyboard, scheme: String): String =
        schemaId(addon.id, addon.versionCode, scheme)

    /** 布局分组 → 26 个字母各自的代表码（组首字母）。 */
    fun mapping(rows: JSONArray): String {
        val map = HashMap<Char, Char>()
        for (r in 0 until rows.length()) {
            val keys = rows.getJSONObject(r).optJSONArray("keys") ?: continue
            for (k in 0 until keys.length()) {
                // 混排的直出键（emoji/系统键）不参与字母投影。
                val group = keys.opt(k) as? String ?: continue
                if (group.isEmpty()) {
                    throw AddonException("BAD_LAYOUT", "empty key group")
                }
                val rep = group[0]
                for (c in group) {
                    if (map.put(c, rep) != null) {
                        throw AddonException("BAD_LAYOUT", "letter $c appears more than once")
                    }
                }
            }
        }
        val missing = ('a'..'z').filter { it !in map }
        if (missing.isNotEmpty()) {
            throw AddonException("BAD_LAYOUT", "layout must cover a-z exactly once")
        }
        return ('a'..'z').map { map[it]!! }.joinToString("")
    }

    /**
     * 生成并落位全部 variant 的 schema/prism。环境未就绪（引擎数据还没部署）
     * 返回 false，由下一次 resolve 重试；真正的构建错误抛 AddonException，
     * 让安装事务回滚。
     */
    fun ensure(
        context: Context,
        addon: InstalledKeyboard,
        schemes: Set<String>? = null,
    ): Boolean = synchronized(lock) {
        if (addon.formatVersion != FORMAT_VERSION) return true
        // 自定义基底的表与随包 prism 不配套，投影会静默错位；目录侧已
        // 标不可用，这里再兜一层，避免安装/校验路径绕过。
        if (File(context.filesDir, "rime-user/build/luna_pinyin.table.bin").isFile) return false
        val table = EngineDataStore.readyFile(context, "rime/luna_pinyin.table.bin")
            ?: return false
        val build = File(context.filesDir, "rime-user/build").apply { mkdirs() }
        val map = runCatching { mapping(addon.rows) }.getOrElse {
            throw AddonException("BAD_LAYOUT", it.message ?: "layout cannot be projected")
        }
        for (scheme in schemes ?: addon.variants.keys) {
            if (scheme !in addon.variants) {
                throw AddonException("BAD_MANIFEST", "scheme $scheme is not declared")
            }
            val declared = baseFor(addon.inputMode, scheme)
                ?: throw AddonException("BAD_MANIFEST", "scheme $scheme is not supported")
            // 全拼跟随模糊音设置：有激活变体就以它为基础投影，分组键盘
            // 与 26 键全拼的容错行为一致；双拼不套模糊音。
            val base = if (declared == "luna_pinyin") {
                EngineDataStore.fuzzySchemaId(context) ?: declared
            } else {
                declared
            }
            val basePrism = EngineDataStore.readyFile(context, "rime/$base.prism.bin")
                ?: return false
            val baseSchema = EngineDataStore.readyFile(context, "rime/$base.schema.yaml")
                ?: return false
            val id = schemaId(addon, scheme)
            val prismFile = File(build, "$id.prism.bin")
            val schemaFile = File(build, "$id.schema.yaml")
            val markerFile = File(build, "$id.gen")
            // table/prism 的替换会改变音节编号与拼写空间；用长度+修改时间
            // 判断部署是否换代，避免每次切键盘都重算 19MB 表的哈希。
            // 输入内容摘要 + 生成器版本一起进 marker：同长同 mtime 换内容
            // （只改 YAML/升级 builder）也必须重编；产物只算「存在且非空」
            // 不足以证明是完整一代。
            val marker = listOf(
                table.length(), table.lastModified(),
                base, basePrism.length(), basePrism.lastModified(),
                sha256(baseSchema.readBytes()).take(16), GEN_VERSION,
                map, PICK_PREFIX,
            ).joinToString("|")
            if (markerFile.isFile && prismFile.isFile && prismFile.length() > 0 &&
                schemaFile.isFile && schemaFile.length() > 0 &&
                runCatching { markerFile.readText() }.getOrDefault("") == marker
            ) {
                continue
            }
            val tmpPrism = File(build, "$id.prism.tmp")
            tmpPrism.delete()
            val message = runCatching {
                NativeSmoke.buildKeyboardPrism(
                    table.path, basePrism.path, tmpPrism.path, map, PICK_PREFIX, BASE_ALPHABET,
                )
            }.getOrElse {
                tmpPrism.delete()
                throw AddonException("GENERATE_FAILED", it.message ?: "native prism build failed")
            }
            if (!message.startsWith("ok")) {
                tmpPrism.delete()
                throw AddonException("GENERATE_FAILED", message)
            }
            val schemaText = rewriteSchema(baseSchema.readText(), id)
            val tmpSchema = File(build, "$id.schema.yaml.tmp")
            val tmpMarker = File(build, "$id.gen.tmp")
            try {
                tmpSchema.writeText(schemaText)
                tmpMarker.writeText(marker)
                if (!tmpPrism.renameTo(prismFile)) {
                    throw AddonException("GENERATE_FAILED", "cannot deploy $id.prism.bin")
                }
                if (!tmpSchema.renameTo(schemaFile)) {
                    throw AddonException("GENERATE_FAILED", "cannot deploy $id.schema.yaml")
                }
                if (!tmpMarker.renameTo(markerFile)) {
                    throw AddonException("GENERATE_FAILED", "cannot record $id generation")
                }
            } finally {
                tmpPrism.delete()
                tmpSchema.delete()
                tmpMarker.delete()
            }
        }
        return true
    }

    /** 删除本包生成的全部产物（只按包自身的 schema id 作用域）。 */
    fun delete(context: Context, addon: InstalledKeyboard) {
        if (addon.formatVersion != FORMAT_VERSION) return
        val build = File(context.filesDir, "rime-user/build")
        for (scheme in addon.variants.keys) {
            val id = schemaId(addon, scheme)
            File(build, "$id.schema.yaml").delete()
            File(build, "$id.prism.bin").delete()
            File(build, "$id.gen").delete()
            File(build, "$id.schema.yaml.tmp").delete()
            File(build, "$id.prism.tmp").delete()
            File(build, "$id.gen.tmp").delete()
        }
    }

    /** 会话 schema 是否属于该包（v3 不把生成 id 存进 registry）。 */
    fun ownsSchema(addon: InstalledKeyboard, schemaId: String?): Boolean {
        if (schemaId == null) return false
        if (addon.formatVersion != FORMAT_VERSION) {
            return addon.variants.values.any { it.schemaId == schemaId }
        }
        return addon.variants.keys.any { schemaId(addon, it) == schemaId }
    }

    /**
     * 把 base schema 改成生成版本：只动 schema_id、translator 的 prism 引用
     * 与 speller 字母表（加入拾取前缀 X）。其余（词典、algebra、过滤器）
     * 原样保留；运行时分段查 prism，不重跑 algebra。
     */
    internal fun rewriteSchema(text: String, schemaId: String): String {
        val lines = text.split("\n").toMutableList()
        // 随包方案把大写开头的整串标为英文。内部点选码 Xni'gao 也会
        // 命中这条规则，绕开拼音翻译器；X 在生成方案里必须留给点选。
        // 其他大写字母的英文识别保留，内置 26 键方案完全不改。
        runCatching { blockRange(lines, "recognizer:") }.getOrNull()?.let { range ->
            for (i in range.first + 1 until range.second) {
                if (lines[i].trimStart().startsWith("uppercase:")) {
                    lines[i] = lines[i].replaceFirst("[A-Z]", "[A-WY-Z]")
                }
            }
        }
        val schemaRange = blockRange(lines, "schema:")
        var schemaLine = -1
        for (i in schemaRange.first + 1 until schemaRange.second) {
            if (lines[i].trimStart().startsWith("schema_id:")) schemaLine = i
        }
        if (schemaLine >= 0) {
            lines[schemaLine] = "  schema_id: $schemaId"
        } else {
            lines.add(schemaRange.first + 1, "  schema_id: $schemaId")
        }
        // 自造词/英文词表的码列没有随分组投影：14 键上物理键 hao 发出
        // 的是代表码 gao，原码 hao 永远查不到。为每份生成 schema 单独
        // 落一份按当前布局投影过的 custom_phrase 副本（CustomPhraseStore
        // 派生），这里只切 user_dict 名，不把投影码塞进全局表污染 26 键。
        runCatching {
            val custom = blockRange(lines, "custom_phrase:")
            for (i in custom.first + 1 until custom.second) {
                if (lines[i].trimStart().startsWith("user_dict:")) {
                    val indent = lines[i].takeWhile { it == ' ' }
                    lines[i] = "${indent}user_dict: custom_phrase_$schemaId"
                }
            }
        }
        val translator = blockRange(lines, "translator:")
        var prismLine = -1
        for (i in translator.first + 1 until translator.second) {
            if (lines[i].trimStart().startsWith("prism:")) prismLine = i
        }
        if (prismLine >= 0) {
            lines[prismLine] = "  prism: $schemaId"
        } else {
            var dictionaryLine = -1
            for (i in translator.first + 1 until translator.second) {
                if (lines[i].trimStart().startsWith("dictionary:")) dictionaryLine = i
            }
            if (dictionaryLine < 0) {
                throw AddonException("BAD_SCHEMA", "translator has no dictionary")
            }
            lines.add(dictionaryLine + 1, "  prism: $schemaId")
        }
        val speller = blockRange(lines, "speller:")
        var alphabetLine = -1
        var initialsLine = -1
        for (i in speller.first + 1 until speller.second) {
            when {
                lines[i].trimStart().startsWith("alphabet:") -> alphabetLine = i
                lines[i].trimStart().startsWith("initials:") -> initialsLine = i
            }
        }
        if (alphabetLine < 0) {
            throw AddonException("BAD_SCHEMA", "speller has no alphabet")
        }
        val alphabetIndent = lines[alphabetLine].takeWhile { it == ' ' }
        val alphabet = lines[alphabetLine].substringAfter("alphabet:").trim().trim('"')
        if (PICK_PREFIX !in alphabet) {
            lines[alphabetLine] =
                "${alphabetIndent}alphabet: \"$alphabet$PICK_PREFIX\""
        }
        // 搜狗/紫光显式声明了 initials，拾取前缀不是声母，必须一起加进去，
        // 否则组合开头会被 speller 拒收（expecting_an_initial）。
        if (initialsLine >= 0) {
            val initialsIndent = lines[initialsLine].takeWhile { it == ' ' }
            val initials = lines[initialsLine].substringAfter("initials:").trim().trim('"')
            if (PICK_PREFIX !in initials) {
                lines[initialsLine] =
                    "${initialsIndent}initials: \"$initials$PICK_PREFIX\""
            }
        }
        return lines.joinToString("\n")
    }

    /** 顶层块 [key] 的 (标题行, 下一条顶层键行)，与生成器同款缩进判定。 */
    private fun blockRange(lines: List<String>, key: String): Pair<Int, Int> {
        val start = lines.indexOf(key)
        if (start < 0) throw AddonException("BAD_SCHEMA", "schema has no $key block")
        var end = start + 1
        while (end < lines.size) {
            val line = lines[end]
            if (line.isNotEmpty() && !line[0].isWhitespace()) break
            end++
        }
        return start to end
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
