package io.nekohasekai.sagernet.ui.motion

data class PopupShadowSpec(
    val insetDp: Float,
    val ambientBlurDp: Float,
    val ambientOffsetYDp: Float,
    val ambientAlpha: Int,
    val contactBlurDp: Float,
    val contactOffsetYDp: Float,
    val contactAlpha: Int,
)

object PopupShadowPolicy {

    private val LIGHT_SPEC = PopupShadowSpec(
        insetDp = 14f,
        ambientBlurDp = 7.5f,
        ambientOffsetYDp = 1.5f,
        ambientAlpha = 22,
        contactBlurDp = 2.5f,
        contactOffsetYDp = 0.5f,
        contactAlpha = 14,
    )

    private val DARK_SPEC = PopupShadowSpec(
        insetDp = 14f,
        ambientBlurDp = 8.0f,
        ambientOffsetYDp = 1.5f,
        ambientAlpha = 71,
        contactBlurDp = 2.5f,
        contactOffsetYDp = 0.5f,
        contactAlpha = 46,
    )

    fun forTheme(isDark: Boolean): PopupShadowSpec = if (isDark) DARK_SPEC else LIGHT_SPEC

    fun maxBottomReachDp(spec: PopupShadowSpec): Float =
        spec.ambientBlurDp * 1.4f + spec.ambientOffsetYDp

    fun hostPivotRatio(
        anchorCenterPx: Float,
        cardStartPx: Int,
        cardSizePx: Int,
        insetPx: Int,
        minRatio: Float,
        maxRatio: Float,
    ): Float {
        val safeInset = insetPx.coerceAtLeast(0)
        val totalSize = (cardSizePx.coerceAtLeast(1) + 2 * safeInset).toFloat()
        val hostStart = cardStartPx - safeInset
        return ((anchorCenterPx - hostStart) / totalSize).coerceIn(minRatio, maxRatio)
    }
}
