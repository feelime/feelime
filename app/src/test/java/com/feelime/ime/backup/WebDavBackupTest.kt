package com.feelime.ime.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.time.LocalDateTime

/**
 * WebDAV 传输层纯函数（#43）：PROPFIND 解析的命名前缀容忍、目录跳过、
 * 时间戳文件名（不覆盖历史语义的根基）、地址规整。
 */
class WebDavBackupTest {
    private val propfind = """<?xml version="1.0" encoding="utf-8" ?>
<d:multistatus xmlns:d="DAV:">
 <d:response>
  <d:href>/dav/feelime/</d:href>
  <d:propstat><d:prop>
   <d:resourcetype><d:collection/></d:resourcetype>
  </d:prop></d:propstat>
 </d:response>
 <d:response>
  <d:href>/dav/feelime/feelime-backup-20261009-213905.json</d:href>
  <d:propstat><d:prop>
   <d:getcontentlength>57198</d:getcontentlength>
   <d:getlastmodified>Thu, 09 Oct 2026 21:39:05 GMT</d:getlastmodified>
  </d:prop></d:propstat>
 </d:response>
 <d:response>
  <d:href>/dav/feelime/feelime-backup-20261008-060025.json</d:href>
  <d:propstat><d:prop>
   <d:getcontentlength>12</d:getcontentlength>
  </d:prop></d:propstat>
 </d:response>
 <d:response>
  <d:href>/dav/feelime/notes.txt</d:href>
  <d:propstat><d:prop>
   <d:getcontentlength>999</d:getcontentlength>
  </d:prop></d:propstat>
 </d:response>
</d:multistatus>
"""

    @Test
    fun parsesEntriesSkipsDirectoriesAndForeignFiles() {
        val entries = checkNotNull(WebDavBackup.parsePropfind(propfind))
        // 目录不入列，非备份文件由 list 按文件名过滤。
        val names = entries.map { it.name }
        assertTrue(names.contains("feelime-backup-20261009-213905.json"))
        assertTrue(names.contains("feelime-backup-20261008-060025.json"))
        assertTrue(names.contains("notes.txt"))
        assertFalse(names.any { it.isEmpty() })
        val head = entries.first { it.name.startsWith("feelime-backup-20261009") }
        assertEquals(57198L, head.size)
        assertEquals("Thu, 09 Oct 2026 21:39:05 GMT", head.modified)
    }

    @Test
    fun toleratesUnprefixedAndLowercaseNamespaces() {
        val bare = """
            <multistatus>
             <response><href>/dav/f/feelime-backup-20261001-010101.json</href>
              <propstat><prop><getcontentlength>5</getcontentlength></prop></propstat></response>
            </multistatus>
        """.trimIndent()
        val entries = checkNotNull(WebDavBackup.parsePropfind(bare))
        assertEquals(1, entries.size)
        assertEquals("feelime-backup-20261001-010101.json", entries[0].name)
        assertEquals(5L, entries[0].size)
    }

    @Test
    fun readsDavAttributesOptionalSizeAndEncodedNames() {
        val xml = """<multistatus xmlns="DAV:">
          <response xmlns:x="urn:extra"><href>https://dav.example/files/feelime-backup-%E4%B8%AD.json</href>
            <propstat><prop><resourcetype/><getcontentlength/></prop></propstat></response>
          <response><href>/files/dir</href><propstat><prop>
            <resourcetype><collection/></resourcetype><getcontentlength>0</getcontentlength>
          </prop></propstat></response>
          <response><href>/files/missing.json</href><status>HTTP/1.1 404 Not Found</status></response>
          <response><href>/files/bad%xx</href></response>
          <response><href>/files/feelime-backup-a%2Fb.json</href></response>
          <response><href>/files/feelime-backup-a&amp;b.json</href>
            <propstat><prop><getcontentlength>42</getcontentlength></prop></propstat></response>
        </multistatus>"""
        assertEquals(listOf(
            WebDavBackup.Entry("feelime-backup-中.json", -1, ""),
            WebDavBackup.Entry("feelime-backup-a&b.json", 42, "")
        ), WebDavBackup.parsePropfind(xml))
    }

    @Test
    fun listsAndDownloadsBackupWithoutSizeAndRejectsInvalidDirectories() {
        MockWebServer().use { server ->
            val file = "feelime-backup-20261229-123456.json"
            val dir = "/dav/feelime-backup/"
            val payload = """{"test":true}"""
            val listing = """<D:multistatus xmlns:D="DAV:"><D:response xmlns:extra="urn:example">
                  <D:href>$dir$file</D:href><D:propstat><D:prop><D:resourcetype/></D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response></D:multistatus>"""
            fun listResponse(xml: String) {
                server.enqueue(MockResponse().setResponseCode(207).setBody(xml))
                server.enqueue(MockResponse().setResponseCode(207).setBody("<multistatus/>"))
            }
            listResponse(listing)
            server.enqueue(MockResponse().setBody(payload))
            val config = WebDavBackup.Config(server.url("/dav").toString(), "u", "p")
            val files = WebDavBackup.list(config) as WebDavBackup.Outcome.Ok
            assertEquals(file, files.value.single().name)
            val restored = WebDavBackup.get(config, file) as WebDavBackup.Outcome.Ok
            assertEquals(payload, restored.value.decodeToString())
            assertEquals(dir, server.takeRequest().path)
            assertEquals("/dav", server.takeRequest().path)
            assertEquals(dir + file, server.takeRequest().path)
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(207).setBody(listing.replace(dir, "/dav/")))
            assertEquals(files, WebDavBackup.list(config))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setBody(payload))
            val legacy = WebDavBackup.get(config, file) as WebDavBackup.Outcome.Ok
            assertEquals(payload, legacy.value.decodeToString())
            repeat(3) { server.takeRequest() }
            assertEquals("/dav/$file", server.takeRequest().path)
            for (invalid in listOf("<html/>", "<multistatus>", "<!DOCTYPE x><multistatus/>", "")) {
                listResponse(invalid)
                assertEquals(WebDavBackup.Outcome.Fail("BAD_LIST"), WebDavBackup.list(config))
            }
            listResponse("<multistatus/>")
            assertEquals(WebDavBackup.Outcome.Ok(emptyList<WebDavBackup.Entry>()), WebDavBackup.list(config))
        }
    }

    @Test
    fun backupFileNameCarriesSecondResolutionStamp() {
        val name = WebDavBackup.backupFileName(LocalDateTime.of(2026, 10, 9, 21, 39, 5))
        assertEquals("feelime-backup-20261009-213905.json", name)
        // 同秒才撞名：两次相邻调用时间戳不同 → 新文件（不覆盖历史）。
        val other = WebDavBackup.backupFileName(LocalDateTime.of(2026, 10, 9, 21, 39, 6))
        assertTrue(name != other)
    }

    @Test
    fun configNormalizesBaseAndValidatesScheme() {
        val config = WebDavBackup.Config(" https://dav.example.com/dav/feelime/ ", "u", "p")
        assertEquals("https://dav.example.com/dav/feelime", config.base)
        assertTrue(config.valid)
        assertFalse(WebDavBackup.Config("ftp://x", "", "").valid)
        assertFalse(WebDavBackup.Config("", "", "").valid)
    }

    /** 坚果云根目录 404 修复（2026-10-10）：文件一律进固定子目录。 */
    @Test
    fun putAndDirUrlsTargetTheFixedSubdirectory() {
        val config = WebDavBackup.Config("https://dav.jianguoyun.com/dav/", "u", "p")
        assertEquals("https://dav.jianguoyun.com/dav/feelime-backup/",
            WebDavBackup.dirUrl(config))
        assertEquals("https://dav.jianguoyun.com/dav/feelime-backup/feelime-backup-20261010-120000.json",
            WebDavBackup.fileUrl(config, "feelime-backup-20261010-120000.json"))
        // 用户自命名（校验层已拒空白/加号，这里只证编码安全）：中文名
        // 走百分号编码，不裸拼进 URL。
        assertTrue(WebDavBackup.fileUrl(config, "feelime-backup-备份.json")
            .endsWith("/" + java.net.URLEncoder.encode("feelime-backup-备份.json", "UTF-8")))
    }

    /** 子目录用户可改（验收 2026-10-10）：规整规则 + 自定义目录路径。 */
    @Test
    fun customSubdirDrivesUrlsWithEncodedSegments() {
        // 含空白段整体回退默认——URL 表单编码下空格不可靠往返。
        assertEquals(WebDavBackup.DIR_NAME, WebDavBackup.normalizeDir("我的 备份/x"))
        val ok = WebDavBackup.Config("https://dav.example.com/dav", "u", "p",
            WebDavBackup.normalizeDir("手机/2026"))
        assertEquals("https://dav.example.com/dav/" +
            java.net.URLEncoder.encode("手机", "UTF-8") + "/" + "2026" + "/",
            WebDavBackup.dirUrl(ok))
    }

    @Test
    fun normalizeDirTrimsRejectsTraversalAndDefaults() {
        assertEquals("feelime-backup", WebDavBackup.normalizeDir(null))
        assertEquals("feelime-backup", WebDavBackup.normalizeDir("/feelime-backup///"))
        assertEquals("", WebDavBackup.normalizeDir("  "))                    // 空=写根（显式选择）
        assertEquals(WebDavBackup.DIR_NAME, WebDavBackup.normalizeDir("a/../b"))
        assertEquals(WebDavBackup.DIR_NAME, WebDavBackup.normalizeDir("a+b"))
        assertEquals("a/b", WebDavBackup.normalizeDir(" a / b "))
        // 空=写根时，文件 URL 与根直写同路径。
        val root = WebDavBackup.Config("https://d.example/dav/", "u", "p", "")
        assertEquals("https://d.example/dav/f.json", WebDavBackup.fileUrl(root, "f.json"))
    }
}
