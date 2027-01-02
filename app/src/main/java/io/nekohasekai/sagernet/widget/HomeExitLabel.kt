// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import java.util.Locale

/** The address-only result arrives before the country lookup. Never render it, even
 * for one frame, unless the user has chosen to show the address. */
internal fun homeExitLabel(
    ip: String,
    countryCode: String,
    showAddress: Boolean,
    fallback: String,
    locale: Locale,
): String {
    val code = countryCode.trim().uppercase(Locale.ROOT)
    val valid = code.length == 2 && code.all { it in 'A'..'Z' } && code != "ZZ" && code != "XX"
    val address = showAddress && ip.isNotBlank()
    if (!valid) return if (address) ip else fallback
    val flag = code.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
    if (address) return "$flag $code $ip"
    val name = Locale("", code).getDisplayCountry(locale).ifBlank { code }
    return "$flag $name"
}
