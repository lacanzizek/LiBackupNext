package com.cc.libackupnext.data.json

import kotlinx.serialization.Serializable

/**
 * 配置文件的 JSON 结构：标签 + 黑名单 + 设置。
 */
@Serializable
data class ProfileDto(
    val schema: Int,
    val exportedAt: String,
    val tags: Map<String, Set<String>>,
    val blocklist: Set<String>,
    val settings: ProfileSettingsDto,
    /** 新版多账户；旧版账户包缺失此字段时，由迁移层包装 repos 为「默认账户」。 */
    val accounts: List<ProfileAccountDto> = emptyList(),
    val activeAccountId: String = "default",
    /** 兼容旧版单仓库账户包，导入时迁移为默认账户。 */
    val repos: List<ProfileRepoDto> = emptyList()
)

/**
 * 一条已保存仓库的记录。
 *
 * 完整带 `password` 和协议凭据 —— 换台设备恢复后可以直接切换，不用一个个重输。
 * 它们之所以能这么放，是因为整个文件在落盘前就被加密了；**不要**在别处复用这个 DTO
 * 去写明文文件。
 */
@Serializable
data class ProfileRepoDto(
    val id: String,
    val name: String,
    val protocol: String,
    val path: String,
    val values: Map<String, String> = emptyMap(),
    /** rustic 仓库密码。 */
    val password: String
)

/**
 * 可以跨设备搬运的设置项。
 *
 * 每个字段都必须是「与设备无关」的：换一台机器，同样的值仍然成立。
 * 判断标准是「它会不会指向本机特有的东西」—— `extraDirs` 就是典型反例，
 * 所以它不在这里。
 */
@Serializable
data class ProfileSettingsDto(
    val sortType: String,
    val sortReverse: Boolean,
    val showSystemApps: Boolean,
    val colorSeed: String,
    val colorStyle: String,
    val colorSpec: String,
    val backupSelf: Boolean,
    val keepScreenOn: Boolean,
    val retentionLimit: Int,
    val fetchIconFromRepo: Boolean,
    val restoreSsaid: Boolean,
    val rescanMediaAfterRestore: Boolean,
    val checkUpdateOnLaunch: Boolean,
    val verboseLog: Boolean
)

/** 一个可跨设备迁移的备份账户；整个 ProfileDto 在写盘前会统一加密。 */
@Serializable
data class ProfileAccountDto(
    val id: String,
    val name: String,
    val repos: List<ProfileRepoDto>,
    val defaultLocation: String = ""
)
