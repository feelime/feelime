package com.feelime.ime.engine

import java.io.File

/** Header subset shared by the two base dictionary compilers. */
internal object DictColumns {
    fun read(file: File): List<String> {
        file.bufferedReader(Charsets.UTF_8).useLines { seq ->
            val cols = mutableListOf<String>()
            var first = true
            var inColumns = false
            var header = false
            for (raw in seq) {
                var line = raw.trimEnd()
                if (first) { line = line.trimStart('﻿'); first = false }
                if (line == "...") break
                if (line == "---") { header = true; continue }
                if (!header && !line.startsWith("#") && '\t' in raw) break
                val t = line.trim()
                if (!inColumns) {
                    if (t == "columns:") { inColumns = true; continue }
                    // inline 形态：columns: [text, weight]
                    if (t.startsWith("columns:")) {
                        val rest = t.removePrefix("columns:").trim()
                        if (rest.startsWith("[") && rest.endsWith("]")) {
                            rest.removeSurrounding("[", "]").split(',')
                                .map { it.trim().trim('"').trim('\'') }
                                .filter { it.isNotEmpty() }
                                .forEach { cols.add(it) }
                            break
                        }
                    }
                    continue
                }
                if (t.isEmpty() || t.startsWith("#")) continue
                val item = Regex("^-\\s*(.+?)\\s*$").find(t) ?: break
                cols.add(item.groupValues[1].trim().trim('"').trim('\''))
            }
            return cols.ifEmpty { listOf("text", "code", "weight") }
        }
    }
}
