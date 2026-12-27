package com.feelime.ime.engine

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ReadOnlyRimeSchemaTest {
    @Test fun everyBundledChineseSchemaDisablesLearning() {
        val schemas = File("src/main/assets/engine-data/rime").listFiles().orEmpty()
            .filter { it.name.endsWith(".schema.yaml") }
        assertTrue(schemas.size >= 10)
        for (file in schemas) {
            val yaml = ReadOnlyRimeSchema.render(file.readText(), "private_test")
            assertTrue(file.name, "  schema_id: private_test" in yaml)
            assertFalse(file.name, "table_translator@custom_phrase" in yaml)
            val fields = yaml.substringAfter("\ntranslator:\n").lines().takeWhile { it.startsWith(" ") }
            assertEquals(file.name, listOf("  enable_user_dict: false"),
                fields.filter { "enable_user_dict:" in it })
            assertFalse(file.name, fields.any { it.startsWith("  user_dict:") })
        }
    }

    @Test fun unknownLearningChannelIsRejected() {
        val yaml = File("src/main/assets/engine-data/rime/luna_pinyin.schema.yaml").readText()
        assertThrows(IllegalStateException::class.java) {
            ReadOnlyRimeSchema.render(yaml.replace("script_translator", "script_translator@unknown"), "private_test")
        }
    }
}
