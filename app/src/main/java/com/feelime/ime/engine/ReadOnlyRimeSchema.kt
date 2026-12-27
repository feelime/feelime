package com.feelime.ime.engine

import java.io.File

/** Only for the compiled schemas emitted by our pinned builder. Rime's
 * Memory::OnCommit skips learning when no user dictionary was created.
 * Disabling lookup alone would still allow commits to update the database. */
internal object ReadOnlyRimeSchema {
    fun install(build: File, id: String, shared: () -> File?): String {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        val source = File(build, "$id.schema.yaml").takeIf { it.isFile } ?: checkNotNull(shared())
        val privateId = "feelime_readonly_$id"
        val yaml = render(source.readText(), privateId)
        val target = File(build, "$privateId.schema.yaml")
        if (!target.isFile || target.readText() != yaml) {
            val tmp = File.createTempFile("readonly-", ".tmp", build)
            try {
                tmp.writeText(yaml)
                check(tmp.renameTo(target))
            } finally {
                tmp.delete()
            }
        }
        return privateId
    }

    fun render(source: String, privateId: String): String {
        val lines = source.lines().toMutableList()
        val id = lines.indices.single { lines[it].startsWith("  schema_id:") }
        lines[id] = "  schema_id: $privateId"
        // Keep dictionary/prism names and speller rules unchanged. Omit custom
        // phrases and reject unknown translators instead of risking learning.
        val start = lines.indices.single { lines[it] == "  translators:" } + 1
        val entries = lines.drop(start).takeWhile { it.startsWith("    - ") }
        val translators = entries.map { it.substring(6).trim('"') }
        check(translators.count { it == "script_translator" || it == "table_translator" } == 1)
        check(translators.all { it in setOf("script_translator", "table_translator",
            "punct_translator", "reverse_lookup_translator", "table_translator@custom_phrase") })
        lines.subList(start, start + entries.size).removeAll { "@custom_phrase" in it }
        val pos = lines.indices.single { lines[it] == "translator:" } + 1
        val fields = lines.drop(pos).takeWhile { it.startsWith(" ") }
        check(fields.any { it.startsWith("  dictionary:") })
        lines.subList(pos, pos + fields.size).removeAll {
            it.startsWith("  enable_user_dict:") || it.startsWith("  user_dict:")
        }
        lines.add(pos, "  enable_user_dict: false")
        return lines.joinToString("\n")
    }
}
