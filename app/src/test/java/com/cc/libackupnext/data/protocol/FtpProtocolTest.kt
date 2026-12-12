package com.cc.libackupnext.data.protocol

import com.cc.libackupnext.data.RemoteRepo
import org.junit.Assert.*
import org.junit.Test

class FtpProtocolTest {
    private fun repo(host: String = "nas.example", vararg values: Pair<String, String>) = RemoteRepo(
        name = "ftp", protocolKey = "ftp", path = "/backups",
        values = mapOf("host" to host, "user" to "alice", "password" to "a:b@秘密") + values
    )

    @Test fun registeredAndUsesExistingRemoteRepoLifecycle() {
        assertSame(FtpProtocol, RepoProtocols.of("ftp"))
        assertTrue(repo().isComplete())
        assertTrue(repo().canInit())
        assertFalse(repo().copy(path = "").canInit())
        assertTrue(repo().copy(path = "").isComplete())
        assertEquals("ftp", RemoteRepo().switchedTo(FtpProtocol).protocolKey)
    }

    @Test fun plainFtpDefaultsAndCredentials() {
        val options = FtpProtocol.rcloneOptions(repo())
        assertEquals("nas.example", options["host"])
        assertEquals("21", options["port"])
        assertEquals("alice", options["user"])
        assertEquals("a:b@秘密", options["pass"])
        assertEquals("false", options["tls"])
        assertEquals("false", options["explicit_tls"])
        assertEquals("false", options["no_check_certificate"])
        assertFalse(options.containsKey("insecure"))
    }

    @Test fun explicitTlsDoesNotEnableImplicitTls() {
        val options = FtpProtocol.rcloneOptions(repo("ftps://nas.example", "tlsMode" to "explicit"))
        assertEquals("21", options["port"])
        assertEquals("true", options["explicit_tls"])
        assertEquals("false", options["tls"])
    }

    @Test fun implicitTlsDefaultsTo990AndHonorsCustomPort() {
        assertEquals("990", FtpProtocol.rcloneOptions(repo("nas.example", "tlsMode" to "implicit"))["port"])
        assertEquals("2121", FtpProtocol.rcloneOptions(repo("nas.example:2121", "tlsMode" to "implicit"))["port"])
        assertEquals("true", FtpProtocol.rcloneOptions(repo("nas.example", "tlsMode" to "implicit"))["tls"])
    }

    @Test fun certificateValidationDefaultsOnAndSkipDoesNotLeakIntoPlain() {
        val tls = repo("nas.example", "tlsMode" to "explicit").setFlag("skipCertificateVerify", true)
        assertEquals("true", FtpProtocol.rcloneOptions(tls)["no_check_certificate"])
        assertEquals("false", FtpProtocol.rcloneOptions(tls.with("tlsMode", "plain"))["no_check_certificate"])
        assertTrue(FtpProtocol.fields(tls).any { it.id == "skipCertificateVerify" })
        assertFalse(FtpProtocol.fields(repo()).any { it.id == "skipCertificateVerify" })
    }

    @Test fun anonymousOmitsStoredUserCredentials() {
        val anonymous = repo().with("auth", "anonymous")
        assertEquals("anonymous", FtpProtocol.rcloneOptions(anonymous)["user"])
        assertEquals("anonymous@", FtpProtocol.rcloneOptions(anonymous)["pass"])
        assertFalse(FtpProtocol.fields(anonymous).any { it.id == "password" || it.id == "user" })
        assertTrue(anonymous.with("user", "").isComplete())
    }

    @Test fun emptyPasswordIsSupportedButUsernameIsRequired() {
        assertTrue(repo().with("password", "").isComplete())
        assertFalse(repo().with("user", "").isComplete())
        val passField = FtpProtocol.fields(repo()).filterIsInstance<RepoField.Text>().single { it.id == "password" }
        assertTrue(passField.secret)
    }

    @Test fun invalidEndpointsAndSilentTlsDowngradeAreRejected() {
        listOf("", "host:0", "host:65536", "host:notaport", "host:",
            "user:pass@host", "ftp://user:pass@host", "ftp://host/backups", "host?x=1",
            "host#fragment", "http://host", "sftp://host", "ftps://host", "2001:db8::1").forEach {
            assertFalse("Should reject $it", repo(it).isComplete())
        }
        assertFalse(repo().with("tlsMode", "unknown").isComplete())
    }

    @Test fun ipv4EndpointsAndUnsupportedIpv6Literals() {
        assertFalse(repo("ftp://[2001:db8::1]:2121/").isComplete())
        assertFalse(repo("[::1]").isComplete())
        assertTrue(repo("192.168.1.10:2121").isComplete())
        assertTrue(repo("ftp://nas.example:2121/").isComplete())
    }

    @Test fun passiveCompatibilityAndCredentialFreeDisplay() {
        assertEquals("true", FtpProtocol.rcloneOptions(repo().setFlag("disableEpsv", true))["disable_epsv"])
        assertEquals("ftp://nas.example:21/backups", FtpProtocol.address(repo()))
        assertEquals("ftps://nas.example:990/backups", FtpProtocol.address(repo("nas.example", "tlsMode" to "implicit")))
        val invalid = repo("ftp://alice:secret@nas.example").copy(name = "")
        assertFalse(FtpProtocol.address(invalid).contains("secret"))
        assertFalse(invalid.redacted().contains("secret"))
    }
}
