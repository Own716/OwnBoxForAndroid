package moe.matsuri.nb4a.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendLogRedactionTest {

    @Test
    fun redactsSettingsLinesMultilineDnsHostsJsonSecretsAndPem() {
        val raw = """
            Settings:
            webdavServer: https://dav.private.example/backup
            webdavUsername: alice
            webdavPassword: super-password
            webdavPath: /ownbox/secret
            mixedUsername: proxyuser
            dnsHosts: my.node.example 1.2.3.4
            other.node.example 5.6.7.8
            logLevel: 2
            Logcat:
            debug {"password":"json-pass","uuid":"1234-5678","private_key":"priv-key-val"}
            -----BEGIN PRIVATE KEY-----
            MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcw
            -----END PRIVATE KEY-----
            AGE-SECRET-KEY-1QQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQ
        """.trimIndent()

        val redacted = SendLog.redactLogText(raw)

        val leaked = listOf(
            "dav.private.example",
            "alice",
            "super-password",
            "/ownbox/secret",
            "proxyuser",
            "my.node.example",
            "other.node.example",
            "json-pass",
            "1234-5678",
            "priv-key-val",
            "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcw",
            "AGE-SECRET-KEY-1QQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQ",
        )
        for (secret in leaked) {
            assertFalse("Log secret leaked: $secret\n$redacted", redacted.contains(secret))
        }
        assertTrue(redacted.contains("logLevel: 2"))
        assertTrue(redacted.contains("[REDACTED_PEM]"))
        assertTrue(redacted.contains("[REDACTED_AGE_SECRET_KEY]"))
    }
}
