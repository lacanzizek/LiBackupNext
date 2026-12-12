@file:OptIn(ExperimentalSerializationApi::class)

package com.cc.libackupnext.service.profile

import com.cc.libackupnext.data.json.ProfileDto
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** 配置文件的失败原因。界面据此给不同的话，不要一律「导入失败」。 */
enum class ProfileError {
    /** 不是 JSON，或者不是本应用的配置文件（用户可能选错了文件）。 */
    NOT_PROFILE,

    /** 是本应用的文件，但解析不出来：截断、下载不全、手改坏了。 */
    INCOMPLETE,

    /** 文件来自更新版本的应用，当前版本不认识。 */
    TOO_NEW,

    /** 密码不对（AES-GCM 认证标签校验失败）。 */
    WRONG_PASSWORD,

    /** 文件读不出来：URI 失效、权限被回收。 */
    UNREADABLE
}

/** 解码结果：要么拿到完整配置，要么拿到一个原因。 */
sealed interface ProfileDecode {

    data class Ok(val profile: ProfileDto) : ProfileDecode

    data class Failed(val error: ProfileError) : ProfileDecode
}

/**
 * 配置文件的编码 / 解码。纯函数，不碰 IO、不碰 Android —— 可以直接单测。
 *
 * **全有或全无**：任何一处解析不出来就整体失败，绝不返回「能读到的部分」。
 * 导入是覆盖语义，写一半比不写更糟。
 */
object ProfileCodec {

    /**
     * 写文件专用的 Json 实例，和 [com.cc.libackupnext.service.json.AppJson] 分开：
     * - `encodeDefaults = true`：设置项全部写出
     */
    private val FileJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(profile: ProfileDto): String {
        val active = profile.accounts.firstOrNull { it.id == profile.activeAccountId }
        val compatible = profile.copy(repos = active?.repos ?: profile.repos)
        return FileJson.encodeToString(ProfileDto.serializer(), compatible)
    }

    /**
     * @param currentSchema 当前应用的 versionCode；比它新的文件一律拒绝。
     */
    fun decode(text: String, currentSchema: Int): ProfileDecode {
        if (text.isBlank()) return ProfileDecode.Failed(ProfileError.NOT_PROFILE)

        // schema 是文件里第一个键，所以「像本应用的文件」这个判断在截断后依然成立
        val looksLikeOurs = text.contains("\"schema\"")

        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            ?: return ProfileDecode.Failed(
                if (looksLikeOurs) ProfileError.INCOMPLETE else ProfileError.NOT_PROFILE
            )
        if (root !is JsonObject) return ProfileDecode.Failed(ProfileError.NOT_PROFILE)

        val schema = (root["schema"] as? JsonPrimitive)?.intOrNull
            ?: return ProfileDecode.Failed(ProfileError.NOT_PROFILE)
        if (schema > currentSchema) return ProfileDecode.Failed(ProfileError.TOO_NEW)

        val profile = runCatching {
            FileJson.decodeFromString(ProfileDto.serializer(), text)
        }.getOrNull() ?: return ProfileDecode.Failed(ProfileError.INCOMPLETE)

        // 账户结构 / 引用不完整时同样视为 INCOMPLETE，绝不返回半个配置
        ProfileAccounts.normalize(profile)?.let { return ProfileDecode.Ok(it) }
        return ProfileDecode.Failed(ProfileError.INCOMPLETE)
    }
}
