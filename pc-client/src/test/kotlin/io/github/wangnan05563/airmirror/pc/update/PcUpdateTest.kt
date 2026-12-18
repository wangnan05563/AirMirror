package io.github.wangnan05563.airmirror.pc.update

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcUpdateTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---------- 版本比较 ----------

    @Test
    fun `same version is not newer`() {
        assertFalse(PcVersionOrder.isNewer("0.1.0-m0.20261202-003", "0.1.0-m0.20261202-003"))
        assertFalse(PcVersionOrder.isNewer("v0.1.0-m0", "0.1.0-m0"))
    }

    @Test
    fun `patch build is newer than milestone`() {
        assertTrue(PcVersionOrder.isNewer("v0.1.0-m0.20261202-003", "0.1.0-m0"))
        assertTrue(PcVersionOrder.isNewer("0.1.0-m0.20261203-001", "0.1.0-m0.20261202-003"))
        assertFalse(PcVersionOrder.isNewer("0.1.0-m0.20261201-009", "0.1.0-m0.20261202-003"))
    }

    @Test
    fun `numeric segment wins over alphanumeric one`() {
        // 1.0.1 > 1.0.0-rc：预发布包不该因为字符串更长就压过正式版
        assertTrue(PcVersionOrder.isNewer("1.0.1", "1.0.0-rc"))
        assertFalse(PcVersionOrder.isNewer("1.0.0-rc", "1.0.1"))
    }

    @Test
    fun `blank or malformed version never counts as newer`() {
        assertFalse(PcVersionOrder.isNewer("", "0.1.0"))
        assertFalse(PcVersionOrder.isNewer("0.1.0", ""))
    }

    @Test
    fun `version code follows build script formula`() {
        assertEquals(261202003L, PcVersionOrder.versionCodeFromTag("v0.1.0-m0.20261202-003"))
        assertEquals(261202003L, PcVersionOrder.versionCodeFromTag("0.1.0-m0.20261202-003"))
        assertNull(PcVersionOrder.versionCodeFromTag("0.1.0-m0"))
    }

    // ---------- Release 解析 ----------

    @Test
    fun `installer wins over zip and apk is ignored`() {
        val release = PcReleaseParser.parse(RELEASE_JSON)
        assertNotNull(release)
        assertEquals("AirMirror-PC-0.1.0-m0.20261202-003-win-x64-setup.exe", release!!.asset.name)
        assertTrue(release.asset.isInstaller)
        assertEquals(35_630_221L, release.asset.sizeBytes)
        assertEquals("v0.1.0-m0.20261202-003", release.tag)
        assertTrue(release.notes.contains("变更"))
    }

    @Test
    fun `zip is used when no installer was uploaded`() {
        // 刻意不用字符串替换构造：缩进一变就匹配不上，会变成一条永远绿的空测试
        val body = """
            {"tag_name": "v0.1.0-m0.20261202-003", "assets": [
              {"name": "AirMirror-PC-0.1.0-m0.20261202-003-win-x64.zip",
               "browser_download_url": "https://github.com/o/r/releases/download/v1/y.zip",
               "size": 38299470}
            ]}
        """.trimIndent()
        val release = PcReleaseParser.parse(body)
        assertNotNull(release)
        assertEquals("AirMirror-PC-0.1.0-m0.20261202-003-win-x64.zip", release!!.asset.name)
        assertFalse(release.asset.isInstaller)
        assertEquals(38_299_470L, release.asset.sizeBytes)
    }

    @Test
    fun `release parser keeps github asset sha256 digest`() {
        val digest = "sha256:" + "a".repeat(64)
        val body = """
            {"tag_name": "v1.0.0", "assets": [
              {"name": "AirMirror-PC-1.0.0-win-x64-setup.exe",
               "browser_download_url": "https://github.com/o/r/releases/download/v1.0.0/s.exe","size":3,
               "digest": "$digest"}]}
        """.trimIndent()
        assertEquals(digest, PcReleaseParser.parse(body)?.asset?.digest)
    }

    @Test
    fun `release with only android assets is unusable on pc`() {
        val body = """
            {"tag_name":"v1.0.0","assets":[
              {"name":"AirMirror-1.0.0-universal-release.apk",
               "browser_download_url":"https://github.com/o/r/releases/download/v1.0.0/a.apk","size":1}]}
        """
        assertNull(PcReleaseParser.parse(body))
    }

    @Test
    fun `unsigned assets are skipped`() {
        val body = """
            {"tag_name":"v1.0.0","assets":[
              {"name":"AirMirror-PC-1.0.0-win-x64-unsigned-setup.exe",
               "browser_download_url":"https://github.com/o/r/releases/download/v1.0.0/u.exe","size":2},
              {"name":"AirMirror-PC-1.0.0-win-x64-setup.exe",
               "browser_download_url":"https://github.com/o/r/releases/download/v1.0.0/s.exe","size":3}]}
        """
        assertEquals(
            "AirMirror-PC-1.0.0-win-x64-setup.exe",
            PcReleaseParser.parse(body)?.asset?.name,
        )
    }

    @Test
    fun `broken json yields null instead of throwing`() {
        assertNull(PcReleaseParser.parse("{not json"))
        assertNull(PcReleaseParser.parse("[]"))
    }

    // ---------- 检查器 ----------

    @Test
    fun `available when remote tag is newer`() {
        val checker = PcUpdateChecker({ _, _ -> RELEASE_JSON }, "0.1.0-m0.20261201-001")
        val result = checker.check()
        assertTrue(result is PcUpdateResult.Available)
    }

    @Test
    fun `up to date when version codes match`() {
        val checker = PcUpdateChecker({ _, _ -> RELEASE_JSON }, "0.1.0-m0.20261202-003")
        assertEquals(PcUpdateResult.UpToDate, checker.check())
    }

    @Test
    fun `local dev build with higher code is not downgraded`() {
        // 本地包版本码更高时，即使远端 versionName 看起来更新也不能提示安装
        val checker = PcUpdateChecker({ _, _ -> RELEASE_JSON }, "0.1.0-m0.20261205-001")
        assertEquals(PcUpdateResult.UpToDate, checker.check())
    }

    @Test
    fun `network failure is reported with friendly reason`() {
        val checker = PcUpdateChecker({ _, _ -> throw IOException("boom") }, "0.1.0-m0")
        val result = checker.check()
        assertTrue(result is PcUpdateResult.Failed)
        assertEquals(PcUpdateChecker.NETWORK_ERROR, (result as PcUpdateResult.Failed).reason)
    }

    @Test
    fun `release without pc asset reports a clear reason`() {
        val body = """{"tag_name":"v9.9.9","assets":[]}"""
        val checker = PcUpdateChecker({ _, _ -> body }, "0.1.0-m0")
        val result = checker.check()
        assertEquals(PcUpdateResult.Failed(PcUpdateChecker.NO_PC_ASSET), result)
    }

    @Test
    fun `api url points at the built-in repository`() {
        assertEquals(
            "https://api.github.com/repos/wangnan05563/AirMirror/releases/latest",
            PcUpdateChecker.DEFAULT_API,
        )
    }

    // ---------- VERSION 文件 ----------

    @Test
    fun `version file is read from package root`() {
        val root = temp.newFolder("pkg").toPath()
        Files.writeString(root.resolve("VERSION"), "0.1.0-m0.20261202-003\r\n")
        assertEquals("0.1.0-m0.20261202-003", PcVersionFile.resolve(null, listOf(root)))
    }

    @Test
    fun `system property wins over file`() {
        val root = temp.newFolder("pkg2").toPath()
        Files.writeString(root.resolve("VERSION"), "0.1.0-m0.20260101-001\n")
        assertEquals("9.9.9", PcVersionFile.resolve("v9.9.9", listOf(root)))
    }

    @Test
    fun `missing or junk version file is ignored`() {
        val empty = temp.newFolder("empty").toPath()
        assertNull(PcVersionFile.resolve(null, listOf(empty)))

        val junk = temp.newFolder("junk").toPath()
        Files.writeString(junk.resolve("VERSION"), "not-a-version\n")
        assertNull(PcVersionFile.resolve(null, listOf(junk)))
    }

    @Test
    fun `app home is found by walking up from the jar`() {
        val root = temp.newFolder("home").toPath()
        Files.writeString(root.resolve("VERSION"), "0.1.0-m0\n")
        val jar = root.resolve("app/lib/pc-client.jar")
        Files.createDirectories(jar.parent)
        Files.writeString(jar, "jar")
        assertEquals(root, PcVersionFile.appHome(jar))
    }

    // ---------- 下载守卫 ----------

    @Test
    fun `asset name is reduced to a plain file name`() {
        assertEquals("x-setup.exe", PcDownload.safeFileName("../../evil/x-setup.exe"))
        assertEquals("y.zip", PcDownload.safeFileName("dir\\y.zip"))
    }

    @Test(expected = IOException::class)
    fun `non installable asset type is refused`() {
        PcDownload.safeFileName("payload.bat")
    }

    @Test
    fun `only github hosts may be downloaded from`() {
        assertTrue(PcDownload.hostAllowed("https://github.com/o/r/releases/download/v1/x.exe"))
        assertTrue(PcDownload.hostAllowed("https://objects.githubusercontent.com/abc"))
        assertFalse(PcDownload.hostAllowed("https://evil.example.com/x.exe"))
        // 后缀伪装：evilgithub.com 不是 github.com 的子域
        assertFalse(PcDownload.hostAllowed("https://evilgithub.com/x.exe"))
        // download() 的回调入参是裸 host；默认白名单必须按 host 校验，不能拿它再喂给 hostAllowed(url)
        assertTrue(PcDownload.isAllowedHost("github.com"))
        assertTrue(PcDownload.isAllowedHost("objects.githubusercontent.com"))
        assertFalse(PcDownload.isAllowedHost("evilgithub.com"))
    }

    @Test
    fun `default download host gate accepts allowlisted host before network`() {
        val dir = temp.newFolder("allow-default").toPath()
        // 端口 1 没有服务：放行后立刻得到连接错误；修复前默认回调把 host 当 URL，
        // 会在这里直接报「更新包地址不在允许的域名内」——这正是旧版 UI 点击下载必败的根因。
        val error = runCatching {
            PcDownload.download("https://github.com:1/x.exe", dir.resolve("x.exe"), timeoutMs = 300)
        }.exceptionOrNull()
        assertNotNull(error)
        assertFalse(
            "默认白名单不应把裸 host 误判为非白名单，actual=${error?.message}",
            error?.message?.contains("不在允许的域名内") == true,
        )
    }

    @Test
    fun `download writes the file and leaves no partial`() {
        val body = ByteArray(300_000) { (it % 251).toByte() }
        withServer("/x.zip", body) { base ->
            val dir = temp.newFolder("dl").toPath()
            val target = dir.resolve("x.zip")
            val progress = mutableListOf<Pair<Long, Long>>()
            val written = PcDownload.download(
                url = "$base/x.zip",
                target = target,
                allowHost = { true },
                onProgress = { read, total -> progress += read to total },
            )
            assertEquals(body.size.toLong(), written)
            assertEquals(body.size.toLong(), Files.size(target))
            assertFalse(Files.exists(dir.resolve("x.zip.part")))
            assertTrue("下载过程中应有进度回调", progress.isNotEmpty())
            assertEquals(body.size.toLong(), progress.last().second)
        }
    }

    @Test
    fun `resume continues from the partial file`() {
        val body = ByteArray(300_000) { (it % 241).toByte() }
        var sawRange: String? = null
        var sawIfRange: String? = null
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(0), 0)
        server.createContext("/resume.zip") { exchange ->
            sawRange = exchange.requestHeaders.getFirst("Range")
            sawIfRange = exchange.requestHeaders.getFirst("If-Range")
            val start = sawRange?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull() ?: 0
            val remaining = body.size - start
            exchange.responseHeaders.add("Content-Range", "bytes $start-${body.size - 1}/${body.size}")
            exchange.sendResponseHeaders(206, remaining.toLong())
            exchange.responseBody.use { it.write(body, start, remaining) }
        }
        server.start()
        try {
            val dir = temp.newFolder("resume").toPath()
            val target = dir.resolve("resume.zip")
            // 上次已经下到 120000：续传只能要剩下的 180000
            Files.write(PcDownload.partialOf(target), body.copyOfRange(0, 120_000))
            Files.writeString(dir.resolve("resume.zip.part.etag"), "\"v1\"")
            val written = PcDownload.download(
                url = "http://127.0.0.1:${server.address.port}/resume.zip",
                target = target,
                allowHost = { true },
            )
            assertEquals("bytes=120000-", sawRange)
            assertEquals("断点续传必须携带 ETag 的 If-Range，防止远端同名包变化后拼接错内容", "\"v1\"", sawIfRange)
            assertEquals(body.size.toLong(), written)
            assertArrayEquals(body, Files.readAllBytes(target))
            assertFalse("续传成功后不该留下 .part", Files.exists(PcDownload.partialOf(target)))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `server ignoring range restarts from zero instead of appending garbage`() {
        val body = ByteArray(200_000) { (it % 97).toByte() }
        var requests = 0
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(0), 0)
        server.createContext("/plain.zip") { exchange ->
            requests++
            // 忽略 Range 一律回 200 全量：这是最容易被写错的分支，
            // 若还往旧 .part 后面追加，文件就会从中间错位
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val dir = temp.newFolder("plain").toPath()
            val target = dir.resolve("plain.zip")
            Files.write(PcDownload.partialOf(target), ByteArray(1_000) { 7 })
            val written = PcDownload.download(
                url = "http://127.0.0.1:${server.address.port}/plain.zip",
                target = target,
                allowHost = { true },
            )
            assertEquals(1, requests)
            assertEquals(body.size.toLong(), written)
            assertArrayEquals(body, Files.readAllBytes(target))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `cancel keeps the partial file so download can resume`() {
        val body = ByteArray(400_000) { (it % 199).toByte() }
        withServer("/cancel.zip", body) { base ->
            val dir = temp.newFolder("cancel").toPath()
            val target = dir.resolve("cancel.zip")
            var stop = false
            var reported = 0L
            val error = runCatching {
                PcDownload.download(
                    url = "$base/cancel.zip",
                    target = target,
                    allowHost = { true },
                    cancel = { stop },
                    onProgress = { read, _ ->
                        reported = read
                        stop = true
                    },
                )
            }.exceptionOrNull()
            assertTrue("取消应当是 PcDownloadCancelled，而不是普通失败", error is PcDownloadCancelled)
            assertFalse("取消不该产出完整文件", Files.exists(target))
            assertEquals("已下载的部分必须留着供续传", reported, Files.size(PcDownload.partialOf(target)))
        }
    }

    @Test
    fun `truncated body is rejected but leaves the partial for resume`() {
        // 声明 1000 字节、只发 10 字节：必须报错，不能让半个安装包被当成完整文件
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(0), 0)
        server.createContext("/torn.zip") { exchange ->
            exchange.sendResponseHeaders(200, 1_000L)
            exchange.responseBody.use { it.write(ByteArray(10)) }
        }
        server.start()
        try {
            val dir = temp.newFolder("torn").toPath()
            val target = dir.resolve("torn.zip")
            val error = runCatching {
                PcDownload.download(
                    url = "http://127.0.0.1:${server.address.port}/torn.zip",
                    target = target,
                    allowHost = { true },
                )
            }.exceptionOrNull()
            assertNotNull(error)
            assertFalse(Files.exists(target))
            // 断流留下的 10 字节是续传的起点：下次从 byte 10 接着要，比整包重下更省事
            assertEquals(10L, Files.size(PcDownload.partialOf(target)))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `redirect to a non allowlisted host is refused before fetching it`() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(0), 0)
        server.createContext("/jump.zip") { exchange ->
            exchange.responseHeaders.add("Location", "https://evil.example.com/x.zip")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.start()
        try {
            val dir = temp.newFolder("redirect-deny").toPath()
            val error = runCatching {
                PcDownload.download(
                    url = "http://127.0.0.1:${server.address.port}/jump.zip",
                    target = dir.resolve("x.zip"),
                    allowHost = { it == "127.0.0.1" },
                )
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(error?.message.orEmpty().contains("不在允许的域名内"))
            assertFalse(Files.exists(dir.resolve("x.zip")))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `same host relative redirect is followed with Range intact`() {
        val body = ByteArray(80_000) { (it % 113).toByte() }
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(0), 0)
        server.createContext("/start.zip") { exchange ->
            exchange.responseHeaders.add("Location", "/final.zip")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/final.zip") { exchange ->
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val target = temp.newFolder("redirect-ok").toPath().resolve("x.zip")
            val written = PcDownload.download(
                url = "http://127.0.0.1:${server.address.port}/start.zip",
                target = target,
                allowHost = { true },
            )
            assertEquals(body.size.toLong(), written)
            assertArrayEquals(body, Files.readAllBytes(target))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `sha256 mismatch discards downloaded bytes instead of installing them`() {
        val body = ByteArray(12_000) { 7 }
        withServer("/sha.zip", body) { base ->
            val dir = temp.newFolder("sha-bad").toPath()
            val target = dir.resolve("x.zip")
            val error = runCatching {
                PcDownload.download(
                    url = "$base/sha.zip",
                    target = target,
                    allowHost = { true },
                    expectedSha256 = "sha256:" + "0".repeat(64),
                )
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(error?.message.orEmpty().contains("SHA-256"))
            assertFalse("摘要不匹配不能产出可安装文件", Files.exists(target))
            assertFalse("错误内容不能留给续传", Files.exists(PcDownload.partialOf(target)))
        }
    }

    @Test
    fun `declared size mismatch is rejected`() {
        val body = ByteArray(12_000) { 3 }
        withServer("/size.zip", body) { base ->
            val dir = temp.newFolder("size-bad").toPath()
            val target = dir.resolve("x.zip")
            val error = runCatching {
                PcDownload.download(
                    url = "$base/size.zip",
                    target = target,
                    allowHost = { true },
                    expectedSize = body.size + 1L,
                )
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertFalse(Files.exists(target))
        }
    }

    @Test
    fun `disallowed host is refused before any network call`() {
        val dir = temp.newFolder("deny").toPath()
        val error = runCatching {
            PcDownload.download("https://evil.example.com/x.exe", dir.resolve("x.exe"))
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertFalse(Files.exists(dir.resolve("x.exe")))
    }

    private fun withServer(path: String, body: ByteArray, block: (String) -> Unit) {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(0), 0)
        server.createContext(path) { exchange ->
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private companion object {
        val RELEASE_JSON = """
            {
              "tag_name": "v0.1.0-m0.20261202-003",
              "name": "AirMirror 0.1.0-m0.20261202-003",
              "body": "### 变更\n- 修了一堆东西",
              "assets": [
                {"name": "AirMirror-0.1.0-m0.20261202-003-universal-release.apk",
                 "browser_download_url": "https://github.com/o/r/releases/download/v1/x.apk",
                 "size": 2446448},
                {"name": "AirMirror-PC-0.1.0-m0.20261202-003-win-x64.zip",
                 "browser_download_url": "https://github.com/o/r/releases/download/v1/x.zip",
                 "size": 38299470},
                {"name": "AirMirror-PC-0.1.0-m0.20261202-003-win-x64-setup.exe",
                 "browser_download_url": "https://github.com/o/r/releases/download/v1/x-setup.exe",
                 "size": 35630221}
              ]
            }
        """.trimIndent()
    }
}
