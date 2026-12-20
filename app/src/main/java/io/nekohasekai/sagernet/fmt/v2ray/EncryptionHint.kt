package io.nekohasekai.sagernet.fmt.v2ray

import androidx.annotation.StringRes
import io.nekohasekai.sagernet.R

internal fun hasVlessEncryption(value: String?): Boolean =
    !value.isNullOrBlank() && !value.trim().equals("none", ignoreCase = true)

// A hint only. Preserve the original error, profile and test result.
internal enum class EncryptionHint(@StringRes val message: Int) {
    VMESS_AUTO_EOF(R.string.vmess_auto_eof_hint),
    VLESS_ENCRYPTION(R.string.vless_encryption_unsupported),
}

internal fun VMessBean.encryptionHint(error: String?): EncryptionHint? {
    if (isVLESS) return EncryptionHint.VLESS_ENCRYPTION.takeIf { hasVlessEncryption(vlessEncryption) }
    when (error?.trimEnd()?.substringAfterLast(": ")) {
        "EOF", "unexpected EOF", "EOFException" -> Unit
        else -> return null
    }
    // Custom JSON can replace security, TLS or even the outbound type.
    if (!customOutboundJson.isNullOrBlank() || !customConfigJson.isNullOrBlank()) return null
    if (!encryption.isNullOrBlank() && encryption != "auto") return null
    return EncryptionHint.VMESS_AUTO_EOF.takeIf { isTLS() }
}
