package io.nekohasekai.sagernet.ui.profile

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.widget.Button
import androidx.core.graphics.ColorUtils
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceViewHolder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.Theme

/** The row still opens the text editor. Only the trailing button contacts a server. */
class Hy2PinPreference(context: Context, attrs: AttributeSet) : EditTextPreference(context, attrs) {
    internal var onFetch: (() -> Unit)? = null

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val action = holder.findViewById(R.id.hy2_fetch) as Button
        val dark = Theme.usingNightMode(context)
        val surface = when {
            Theme.isBlackTheme(context) -> Color.rgb(20, 20, 22)
            dark -> Color.rgb(30, 30, 34)
            else -> Color.WHITE
        }
        val tint = Theme.getPrimaryColor(context)
        val fill = ColorUtils.blendARGB(surface, tint, if (dark) .19f else .10f)
        val ink = Theme.resolveReadableThemeColor(context, tint, fill)
        val shape = GradientDrawable().apply {
            cornerRadius = 16 * context.resources.displayMetrics.density
            setColor(fill)
        }
        action.stateListAnimator = null
        action.elevation = 0f
        action.backgroundTintList = null
        action.background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 40)), shape, null)
        action.setTextColor(ink)
        action.setOnClickListener { onFetch?.invoke() }
    }
}
