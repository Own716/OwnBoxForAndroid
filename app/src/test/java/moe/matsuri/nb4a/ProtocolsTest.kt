package moe.matsuri.nb4a

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtocolsTest {

    @Test
    fun genFriendlyMsgSeparatesCertificateErrorsFromGenericTlsHandshake() {
        assertEquals(
            "TLS 证书校验失败",
            Protocols.genFriendlyMsg("tls: failed to verify certificate: x509: certificate signed by unknown authority")
        )
        assertEquals(
            "TLS 证书校验失败",
            Protocols.genFriendlyMsg("x509: certificate has expired or is not yet valid")
        )
        assertEquals(
            "TLS 证书校验失败",
            Protocols.genFriendlyMsg("tls: bad certificate")
        )
        assertEquals(
            "TLS 证书校验失败",
            Protocols.genFriendlyMsg("tls: self-signed certificate")
        )
        assertEquals(
            "TLS 握手失败",
            Protocols.genFriendlyMsg("remote error: tls: handshake failure")
        )
        assertEquals(
            "TLS 握手失败",
            Protocols.genFriendlyMsg("tls: internal error")
        )
    }
}
