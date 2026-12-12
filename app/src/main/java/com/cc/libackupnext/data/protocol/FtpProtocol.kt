package com.cc.libackupnext.data.protocol

import com.cc.libackupnext.data.RemoteRepo
import java.net.URI

/**
 * FTP / FTPS 只负责表单和选项映射；连接、被动传输和仓库读写复用 rclone 的 ftp 后端。
 * FTPS 是 FTP over TLS，不是已有的 SFTP（SSH）。密码仍由 Rust prepare_fs 统一混淆。
 */
object FtpProtocol : RepoProtocol {
    override val key: String = "ftp"
    override val label: String = "FTP / FTPS"

    override val auths: List<RepoAuthOption> = listOf(
        RepoAuthOption("password", "密码"),
        RepoAuthOption("anonymous", "匿名（服务器须允许写入）")
    )

    private const val USER = "user"
    private const val PASS = "password"
    private const val TLS_MODE = "tlsMode"
    private const val SKIP_VERIFY = "skipCertificateVerify"
    private const val DISABLE_EPSV = "disableEpsv"
    private val modes = listOf(
        RepoAuthOption("plain", "FTP（明文，仅可信网络）"),
        RepoAuthOption("explicit", "FTPS（显式 TLS，通常 21 端口）"),
        RepoAuthOption("implicit", "FTPS（隐式 TLS，通常 990 端口）")
    )

    private fun mode(repo: RemoteRepo): String = repo[TLS_MODE].ifBlank { "plain" }

    override fun fields(repo: RemoteRepo): List<RepoField> = buildList {
        val tls = mode(repo) != "plain"
        add(RepoField.Text(FIELD_HOST, "地址（主机:端口，路径在下方选择）",
            if (mode(repo) == "implicit") "192.168.1.10:990" else "192.168.1.10:21", required = true))
        add(RepoField.Select(TLS_MODE, "传输安全（FTP 明文传输账号和数据）", modes))
        add(RepoField.Select(FIELD_AUTH, "认证方式", auths))
        if (effectiveAuth(repo)?.key != "anonymous") {
            add(RepoField.Text(USER, "用户名", "用户名", required = true))
            // 有些 FTP 账号允许空密码；不能把服务端支持的空密码挡在表单校验外。
            add(RepoField.Text(PASS, "服务密码（可为空）", secret = true))
        }
        if (tls) {
            add(RepoField.Toggle(SKIP_VERIFY, "跳过 TLS 证书验证（不安全）",
                "默认验证证书。仅在信任的自签名服务器上临时启用，会失去服务器身份验证。"))
        }
        add(RepoField.Toggle(DISABLE_EPSV, "禁用 EPSV（兼容旧服务器）",
            "默认使用扩展被动模式。只有服务器或 NAT 不兼容时才开启；服务器仍须放行被动数据端口。"))
    }

    private data class Endpoint(val host: String, val port: Int) {
        val authority: String get() = "${if (':' in host) "[$host]" else host}:$port"
    }

    /** 不接收 URL 内嵌凭据，也不静默丢弃路径；避免凭据进入展示地址或误写仓库。 */
    private fun endpoint(repo: RemoteRepo): Endpoint? = runCatching {
        val raw = repo[FIELD_HOST].trim()
        require(raw.isNotEmpty())
        val uri = URI(if ("://" in raw) raw else "ftp://$raw")
        require(uri.scheme.equals("ftp", true) || uri.scheme.equals("ftps", true))
        // 粘贴 ftps:// 后必须选择 TLS，不能悄悄降级为明文 FTP。
        require(!uri.scheme.equals("ftps", true) || mode(repo) != "plain")
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
        val host = requireNotNull(uri.host).removeSurrounding("[", "]")
        require(host.isNotBlank() && ':' !in host)
        // rclone v1.76.0 的 FTP 控制连接直接拼 host:port，暂不接受 IPv6 字面量。
        require(!uri.rawAuthority.endsWith(':'))
        val port = if (uri.port == -1) {
            if (mode(repo) == "implicit") 990 else 21
        } else uri.port
        require(port in 1..65535)
        Endpoint(host, port)
    }.getOrNull()

    override fun isComplete(repo: RemoteRepo): Boolean =
        modes.any { it.key == mode(repo) } && endpoint(repo) != null &&
            fields(repo).all { !it.required || repo[it.id].isNotBlank() }

    override fun rcloneOptions(repo: RemoteRepo): Map<String, String> {
        require(isComplete(repo)) { "FTP 配置无效：检查主机、端口、传输安全和用户名；地址中不要填写凭据或路径" }
        val endpoint = requireNotNull(endpoint(repo))
        val tls = mode(repo) != "plain"
        return buildMap {
            put("host", endpoint.host)
            put("port", endpoint.port.toString())
            if (effectiveAuth(repo)?.key == "anonymous") {
                put("user", "anonymous")
                put("pass", "anonymous@")
            } else {
                put("user", repo[USER])
                put("pass", repo[PASS])
            }
            // 两种 TLS 互斥；不使用全局 no_check_certificate，以免影响其他协议。
            put("tls", (mode(repo) == "implicit").toString())
            put("explicit_tls", (mode(repo) == "explicit").toString())
            put("no_check_certificate", (tls && repo.flag(SKIP_VERIFY)).toString())
            put("disable_epsv", repo.flag(DISABLE_EPSV).toString())
        }
    }

    override fun address(repo: RemoteRepo): String {
        val scheme = if (mode(repo) == "plain") "ftp" else "ftps"
        return withPath("$scheme://${endpoint(repo)?.authority.orEmpty()}", repo)
    }

    override fun describe(repo: RemoteRepo): String =
        "$label · ${repo.name.ifBlank { endpoint(repo)?.authority.orEmpty() }}"
}
