package com.feelime.ime.engine

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Publish only complete files. The lock also protects a concurrent IME process. */
internal object DictionaryFile {
    fun install(
        target: File, bytes: Long, sha256: String,
        progress: (Int) -> Unit = {}, open: () -> InputStream,
    ): File {
        val dir = checkNotNull(target.parentFile)
        check(dir.mkdirs() || dir.isDirectory)
        File(dir, ".install.lock").outputStream().use { lock ->
            lock.channel.lock().use {
                val tmp = File(dir, ".install.tmp")
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    var count = 0L
                    tmp.outputStream().use { out ->
                        open().use { input ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                count += n
                                check(count <= bytes)
                                digest.update(buffer, 0, n)
                                out.write(buffer, 0, n)
                                progress((count * 100 / bytes).toInt())
                            }
                        }
                        check(count == bytes && digest.digest().joinToString("") { "%02x".format(it) } == sha256)
                        out.fd.sync()
                    }
                    check(tmp.renameTo(target))
                } finally {
                    tmp.delete()
                }
            }
        }
        return target
    }
}
