package io.nekohasekai.sagernet.database

enum class LandingIpMode(val value: String) {
    ADDRESS("0"),
    COUNTRY("1"),
    OFF("2");

    val automatic get() = this != OFF
    fun shouldQueryHome(visible: Boolean) = this == ADDRESS || (this == COUNTRY && visible)

    companion object {
        // Never coerce the old Boolean key into a String. Old backups may only have that key.
        fun read(value: String?, legacyHidden: Boolean = false, legacy: () -> Boolean): LandingIpMode = when (value) {
            null -> if (legacy()) ADDRESS else COUNTRY
            else -> entries.firstOrNull { it.value == value } ?: OFF
        }.let { mode -> if (legacyHidden && mode == ADDRESS) COUNTRY else mode }
    }
}
