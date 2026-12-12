package com.cc.libackupnext.service.profile

import com.cc.libackupnext.data.json.ProfileAccountDto
import com.cc.libackupnext.data.json.ProfileDto
import com.cc.libackupnext.data.json.ProfileRepoDto
import com.cc.libackupnext.data.json.ProfileSettingsDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配置文件的编解码测试：纯逻辑，不起 Android、不碰文件。
 *
 * 重点是「全有或全无」：任何解析失败都必须给出失败原因，不能返回半个配置。
 */
class ProfileCodecTest {

    private val current = 128

    private fun settings() = ProfileSettingsDto(
        sortType = "NAME",
        sortReverse = false,
        showSystemApps = true,
        colorSeed = "3B5B9B",
        colorStyle = "Vibrant",
        colorSpec = "SPEC_2021",
        backupSelf = true,
        keepScreenOn = false,
        retentionLimit = 3,
        fetchIconFromRepo = true,
        restoreSsaid = false,
        rescanMediaAfterRestore = true,
        checkUpdateOnLaunch = true,
        verboseLog = false
    )

    private fun profile(
        tags: Map<String, Set<String>> = mapOf(
            "com.tencent.mm" to setOf("社交", "工作"),
            "com.example.a" to setOf("测试")
        ),
        blocklist: Set<String> = setOf("com.example.blocked", "com.example.other"),
        accounts: List<ProfileAccountDto> = emptyList(),
        activeAccountId: String = "default",
        legacyRepos: List<ProfileRepoDto> = emptyList()
    ) = ProfileDto(
        schema = current,
        exportedAt = "2026-12-10T00:40:03+08:00",
        tags = tags,
        blocklist = blocklist,
        settings = settings(),
        repos = legacyRepos,
        accounts = accounts,
        activeAccountId = activeAccountId
    )

    private fun decode(text: String) = ProfileCodec.decode(text, current)

    @Test fun `all repository password modes survive profile transfer exactly`() {
        for (password in listOf("anonymous", "", "custom", "  password  ")) {
            val repo = ProfileRepoDto("local", "Local", "local", "/backup", emptyMap(), password)
            val original = profile(legacyRepos = listOf(repo))
            val decoded = decode(ProfileCodec.encode(original)) as ProfileDecode.Ok
            assertEquals(password, decoded.profile.repos.single().password)
        }
    }

    // ==================== 正常路径 ====================

    @Test
    fun `导出再导入，标签和黑名单一个不差`() {
        val original = profile()
        val decoded = decode(ProfileCodec.encode(original))

        assertTrue(decoded is ProfileDecode.Ok)
        val restored = (decoded as ProfileDecode.Ok).profile
        assertEquals(original.tags, restored.tags)
        assertEquals(original.blocklist, restored.blocklist)
        assertEquals(original.settings, restored.settings)
        assertEquals(original.schema, restored.schema)
    }

    @Test
    fun `标签落成包名到数组，和 prefs 里的形式一致`() {
        val text = ProfileCodec.encode(profile())

        // 人手改文件时要能一眼认出来
        assertTrue(text.contains("\"com.tencent.mm\""))
        assertTrue(text.contains("\"社交\""))
        assertTrue(text.contains("\"schema\": 128"))
    }

    @Test
    fun `空标签和空黑名单也是合法配置`() {
        val decoded = decode(
            ProfileCodec.encode(profile(tags = emptyMap(), blocklist = emptySet()))
        )

        assertTrue(decoded is ProfileDecode.Ok)
        val restored = (decoded as ProfileDecode.Ok).profile
        assertTrue(restored.tags.isEmpty())
        assertTrue(restored.blocklist.isEmpty())
    }

    @Test
    fun `老版本导出的文件照常接受`() {
        val text = ProfileCodec.encode(profile()).replace("\"schema\": 128", "\"schema\": 1")
        assertTrue(decode(text) is ProfileDecode.Ok)
    }

    @Test
    fun `多出来的未知字段被忽略`() {
        val text = ProfileCodec.encode(profile())
            .replaceFirst("{", "{\n  \"device\": { \"model\": \"Pixel 8\" },")
        assertTrue(decode(text) is ProfileDecode.Ok)
    }

    // ==================== 拒绝的四种情况 ====================

    @Test
    fun `文件来自更新版本时拒绝`() {
        val text = ProfileCodec.encode(profile()).replace("\"schema\": 128", "\"schema\": 999")
        val decoded = decode(text)

        assertTrue(decoded is ProfileDecode.Failed)
        assertEquals(ProfileError.TOO_NEW, (decoded as ProfileDecode.Failed).error)
    }

    @Test
    fun `文件被截断时拒绝，不返回半个配置`() {
        val full = ProfileCodec.encode(profile())
        val cut = full.substring(0, full.length / 2)

        val decoded = decode(cut)
        assertTrue(decoded is ProfileDecode.Failed)
        assertEquals(ProfileError.INCOMPLETE, (decoded as ProfileDecode.Failed).error)
    }

    @Test
    fun `选的不是配置文件时明确说出来`() {
        listOf("", "   ", "随便一段文字", "{\"hello\":1}").forEach { text ->
            val decoded = decode(text)
            assertTrue("应拒绝：$text", decoded is ProfileDecode.Failed)
            assertEquals(
                "应判为不是配置文件：$text",
                ProfileError.NOT_PROFILE,
                (decoded as ProfileDecode.Failed).error
            )
        }
    }

    @Test
    fun `字段类型不对时拒绝`() {
        // tags 被手改成字符串、settings 缺字段
        val text = """
            {
              "schema": 1,
              "exportedAt": "2026-12-10T00:40:03+08:00",
              "tags": "oops",
              "blocklist": [],
              "settings": { "sortType": "NAME" }
            }
        """.trimIndent()

        val decoded = decode(text)
        assertTrue(decoded is ProfileDecode.Failed)
        assertEquals(ProfileError.INCOMPLETE, (decoded as ProfileDecode.Failed).error)
    }

    // ==================== 仓库清单 ====================

    @Test
    fun `老版本单仓库清单迁移为默认账户`() {
        val legacy = """
            {
              "schema": $current,
              "exportedAt": "2026-12-10T00:40:03+08:00",
              "tags": {},
              "blocklist": [],
              "settings": {
                "sortType":"NAME","sortReverse":false,"showSystemApps":false,
                "colorSeed":"system","colorStyle":"TonalSpot","colorSpec":"SPEC_2025",
                "backupSelf":true,"keepScreenOn":false,"retentionLimit":0,
                "fetchIconFromRepo":false,"restoreSsaid":false,"rescanMediaAfterRestore":false,
                "checkUpdateOnLaunch":true,"verboseLog":false
              },
              "repos": [
                {"id":"home","name":"家里","protocol":"ftp","path":"repo",
                 "values":{"host":"ftp.example"},"password":"repo-secret"}
              ]
            }
        """.trimIndent()
        val decoded = decode(legacy)
        assertTrue(decoded is ProfileDecode.Ok)
        val restored = (decoded as ProfileDecode.Ok).profile
        assertEquals("default", restored.activeAccountId)
        assertEquals("默认账户", restored.accounts.single().name)
        assertEquals("repo-secret", restored.accounts.single().repos.single().password)
        assertEquals("remote:home:repo", restored.accounts.single().defaultLocation)
        assertEquals("repo", restored.accounts.single().repos.single().path)
    }

    @Test
    fun `多账户及本地云端仓库原样往返且凭据在同一账户`() {
        val cloud = ProfileRepoDto(
            id = "cloud-1", name = "FTPS", protocol = "ftp", path = "repo",
            values = mapOf("host" to "ftps.example", "password" to "service-secret"),
            password = "rustic-secret"
        )
        val local = ProfileRepoDto(
            id = "/storage/usb/LiBackup", name = "U盘", protocol = "local",
            path = "/storage/usb/LiBackup", password = "local-secret"
        )
        val personal = ProfileAccountDto("personal", "个人", listOf(cloud, local), local.path)
        val work = ProfileAccountDto("work", "工作", emptyList())
        val original = profile(accounts = listOf(personal, work), activeAccountId = "personal")
        val text = ProfileCodec.encode(original)
        val decoded = decode(text)
        assertTrue(decoded is ProfileDecode.Ok)
        val restored = (decoded as ProfileDecode.Ok).profile
        assertEquals(original.accounts, restored.accounts)
        assertEquals("personal", restored.activeAccountId)
        assertEquals(original.accounts.first().repos, restored.repos)
        assertEquals(local.path, restored.accounts.first().defaultLocation)
        assertEquals("repo", restored.accounts.first().repos.first().path)
        assertEquals("remote:cloud-1:repo", com.cc.libackupnext.data.RemoteRepo(
            id = restored.accounts.first().repos.first().id,
            name = restored.accounts.first().repos.first().name,
            protocolKey = restored.accounts.first().repos.first().protocol,
            path = restored.accounts.first().repos.first().path,
            values = restored.accounts.first().repos.first().values
        ).location)
        // ProfileCodec 编码的是加密之前的内存 JSON；实际文件由 ProfileCipher 整体加密。
        assertTrue(text.contains("service-secret"))
    }

    @Test
    fun `账户默认仓库不属于账户时拒绝整份配置`() {
        val invalid = profile(accounts = listOf(ProfileAccountDto(
            id = "personal", name = "个人", repos = emptyList(), defaultLocation = "/missing"
        )), activeAccountId = "personal")
        val decoded = decode(ProfileCodec.encode(invalid))
        assertTrue(decoded is ProfileDecode.Failed)
        assertEquals(ProfileError.INCOMPLETE, (decoded as ProfileDecode.Failed).error)
    }

    @Test
    fun `远程路径保存相对路径默认位置使用逻辑 location`() {
        val repo = ProfileRepoDto(
            id = "cloud", name = "Cloud", protocol = "ftp", path = "/backup/repo",
            values = mapOf("host" to "host.example"), password = "secret"
        )
        val profile = profile(accounts = listOf(ProfileAccountDto(
            id = "a", name = "A", repos = listOf(repo), defaultLocation = "remote:cloud:backup/repo"
        )), activeAccountId = "a")
        val decoded = decode(ProfileCodec.encode(profile))
        assertTrue(decoded is ProfileDecode.Ok)
        assertEquals("/backup/repo", (decoded as ProfileDecode.Ok).profile.accounts.single().repos.single().path)
        assertEquals("remote:cloud:backup/repo", decoded.profile.accounts.single().defaultLocation)
    }

    @Test
    fun `远程 path 不能误用逻辑 location`() {
        val repo = ProfileRepoDto("cloud", "Cloud", "ftp", "backup/repo", emptyMap(), "secret")
        val invalid = profile(accounts = listOf(ProfileAccountDto(
            id = "a", name = "A", repos = listOf(repo), defaultLocation = "backup/repo"
        )), activeAccountId = "a")
        val decoded = decode(ProfileCodec.encode(invalid))
        assertTrue(decoded is ProfileDecode.Failed)
        assertEquals(ProfileError.INCOMPLETE, (decoded as ProfileDecode.Failed).error)
    }

    @Test
    fun `重复账户仓库位置拒绝整个迁移文件`() {
        val repo = ProfileRepoDto("local", "Local", "local", "/backup", emptyMap(), "secret")
        val invalid = profile(accounts = listOf(ProfileAccountDto(
            id = "a", name = "A", repos = listOf(repo, repo)
        )), activeAccountId = "a")
        val decoded = decode(ProfileCodec.encode(invalid))
        assertTrue(decoded is ProfileDecode.Failed)
        assertEquals(ProfileError.INCOMPLETE, (decoded as ProfileDecode.Failed).error)
    }

    @Test
    fun `缺省迁移字段不破坏旧 Profile schema`() {
        val text = """
          {"schema":1,"exportedAt":"old","tags":{},"blocklist":[],
           "settings":{"sortType":"NAME","sortReverse":false,"showSystemApps":false,
           "colorSeed":"system","colorStyle":"TonalSpot","colorSpec":"SPEC_2025",
           "backupSelf":true,"keepScreenOn":false,"retentionLimit":0,"fetchIconFromRepo":false,
           "restoreSsaid":false,"rescanMediaAfterRestore":false,"checkUpdateOnLaunch":true,"verboseLog":false}}
        """.trimIndent()
        val decoded = decode(text)
        assertTrue(decoded is ProfileDecode.Ok)
        assertEquals("default", (decoded as ProfileDecode.Ok).profile.activeAccountId)
        assertEquals(1, decoded.profile.accounts.size)
    }

    @Test
    fun `没有账户时也照常导出`() {
        val text = ProfileCodec.encode(profile())
        assertTrue(text.contains("\"accounts\": []"))
        assertTrue(text.contains("\"repos\": []"))
    }
}
