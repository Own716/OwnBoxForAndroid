// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.bg

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.core.app.NotificationCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.runOnIoDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject

/** All four fields have already been rendered from the user's notification templates. */
internal data class LiveUpdateCard(
    val collapsed: String,
    val title: String,
    val content: String,
    val summary: String,
) {
    val orderedBody: String
        get() = listOf(content, summary).filter { it.isNotBlank() }.joinToString("\n")

    fun applyText(target: NotificationCompat.Builder, ordered: Boolean) {
        // HyperOS places subText above bigText. Use one ordered body on that surface.
        val body = if (ordered) orderedBody else content
        val sub = summary.takeIf { !ordered && it.isNotEmpty() }
        val expandedTitle = if (ordered && title.isNotEmpty()) {
            SpannableString(title).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else title
        target.setContentTitle(collapsed)
            .setContentText(body.ifEmpty { null })
            .setSubText(sub)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .setBigContentTitle(expandedTitle)
                    .bigText(body.ifEmpty { title })
                    .setSummaryText(sub)
            )
    }

    fun focusParams(actionCount: Int): String {
        val picture = JSONObject().put("type", 1).put("pic", PICTURE)
        val left = JSONObject().put("type", 1).put("picInfo", picture)
            .put("textInfo", JSONObject().put("title", collapsed))
        val island = JSONObject()
            .put("bigIslandArea", JSONObject().put("imageTextInfoLeft", left))
            .put("smallIslandArea", JSONObject().put("picInfo", picture))
        val base = JSONObject().put("type", 1).put("title", title)
            .put("content", content.ifBlank { summary })
            .put("colorTitleDark", "#FFFFFF").put("colorContentDark", "#FFFFFF")
        if (content.isNotBlank() && summary.isNotBlank()) {
            base.put("subContent", summary).put("colorSubContentDark", "#C5CAD3")
        }
        val params = JSONObject().put("protocol", 1).put("business", "network")
            .put("updatable", true).put("enableFloat", false).put("islandFirstFloat", false)
            .put("filterWhenNoPermission", false)
            .put("ticker", collapsed).put("aodTitle", collapsed)
            .put("param_island", island).put("baseInfo", base)
        if (actionCount > 0) {
            val actions = JSONArray()
            repeat(actionCount) { actions.put(JSONObject().put("action", actionKey(it))) }
            params.put("actions", actions)
        }
        return JSONObject().put("param_v2", params).toString()
    }

    companion object {
        const val PICTURE = "miui.focus.pic_app"
        fun actionKey(index: Int) = "miui.focus.action_${index + 1}"

        fun isXiaomi(manufacturer: String, brand: String): Boolean =
            listOf(manufacturer, brand).any {
                it.equals("Xiaomi", true) || it.equals("Redmi", true) || it.equals("POCO", true)
            }
    }
}

/** One foreground notification. Optional OEM fields never replace the Android template. */
internal class LiveUpdateNotification(private val context: Context) {
    private val manager by lazy { context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }
    val xiaomi = LiveUpdateCard.isXiaomi(Build.MANUFACTURER, Build.BRAND)
    private var current: LiveUpdateCard? = null
    private var audit: Job? = null
    private var allowed: Boolean? = null
    private var legacyPromotion: Boolean? = null
    @Volatile private var focusAllowed = false
    val isFocusAllowed: Boolean get() = focusAllowed

    fun reset() {
        audit?.cancel()
        audit = null
        allowed = null
        legacyPromotion = null
        focusAllowed = false
        current = null
    }

    fun apply(target: NotificationCompat.Builder, card: LiveUpdateCard, showCapsule: Boolean) {
        card.applyText(target, ordered = xiaomi && showCapsule)
        target.setCategory(if (showCapsule) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_SERVICE)
        target.priority = NotificationCompat.PRIORITY_LOW
        if (!showCapsule) {
            clear(target)
            return
        }
        current = card
        // The project builds against SDK 35. Use the platform's API 36 extras and
        // query the public permission method only when starting a live session.
        if (Build.VERSION.SDK_INT >= 36 && allowed == null && audit == null) {
            allowed = runCatching {
                NotificationManager::class.java.getMethod("canPostPromotedNotifications").invoke(manager) as Boolean
            }.getOrNull()
        }
        target.extras.apply {
            putBoolean(REQUEST, allowed != false)
            if (allowed != false) {
                putString(SHORT_TEXT, card.collapsed)
                putString("capsule_text", card.collapsed)
            } else {
                remove(SHORT_TEXT)
                remove("capsule_text")
            }
        }
    }

    fun clear(target: NotificationCompat.Builder) {
        reset()
        target.extras.apply {
            remove(REQUEST)
            remove(SHORT_TEXT)
            remove("capsule_text")
        }
    }

    fun build(target: NotificationCompat.Builder, iconRes: () -> Int): Notification {
        val notification = target.build()
        val card = current ?: return notification
        if (Build.VERSION.SDK_INT == 36 && allowed == true) {
            // Early API 36 uses a different promotion signal. Probe once on a copy,
            // never colorize modern notifications or change a reused builder.
            if (legacyPromotion == null) legacyPromotion = needsLegacyPromotion(notification)
            if (legacyPromotion == true) notification.extras.putBoolean(Notification.EXTRA_COLORIZED, true)
        }
        if (!xiaomi || Build.VERSION.SDK_INT < 23 || allowed == false) return notification
        // HyperOS can display the first update before the focus permission query returns.
        // Keep the transparent four-bar glyph on both paths, without tinting the shared builder.
        val glyph = if (Build.VERSION.SDK_INT >= 28) notification.smallIcon?.takeIf {
            it.type == Icon.TYPE_RESOURCE && it.resId == R.drawable.ic_throne_tile
        } else null
        if (glyph != null && (Build.VERSION.SDK_INT >= 36 || focusAllowed)) {
            notification.color = Notification.COLOR_DEFAULT
        }
        if (!focusAllowed) return notification
        // Attach only to the built notification, so a reused builder never keeps old
        // text or actions. Keep the exact PendingIntents and order of Android actions.
        runCatching {
            val buttons = notification.actions.orEmpty().take(3)
            val actions = Bundle()
            buttons.forEachIndexed { index, action -> actions.putParcelable(LiveUpdateCard.actionKey(index), action) }
            val pictures = Bundle().apply {
                putParcelable(LiveUpdateCard.PICTURE, glyph ?: Icon.createWithResource(context, iconRes()))
            }
            val params = card.focusParams(buttons.size)
            notification.extras.putBundle("miui.focus.pics", pictures)
            notification.extras.putBundle("miui.focus.actions", actions)
            notification.extras.putString("miui.focus.param", params)
        }.onFailure { focusAllowed = false }
        return notification
    }

    private fun eligible(notification: Notification): Boolean? = runCatching {
        Notification::class.java.getMethod("hasPromotableCharacteristics").invoke(notification) as Boolean
    }.getOrNull()

    private fun needsLegacyPromotion(notification: Notification): Boolean {
        try {
            Notification::class.java.getField("EXTRA_REQUEST_PROMOTED_ONGOING")
            return false
        } catch (_: NoSuchFieldException) {
            // The explicit request field was introduced in API 36.1.
        } catch (_: SecurityException) {
            return false
        }
        if (eligible(notification) != false) return false
        return runCatching {
            val probe = notification.clone()
            probe.extras.putBoolean(Notification.EXTRA_COLORIZED, true)
            eligible(probe) == true
        }.getOrDefault(false)
    }

    private fun canShowFocus(): Boolean = runCatching {
        val resolver = context.contentResolver
        if (Settings.System.getInt(resolver, "notification_focus_protocol", 0) < 3) return false
        val args = Bundle().apply { putString("package", context.packageName) }
        resolver.call(Uri.parse("content://miui.statusbar.notification.public"), "canShowFocus", null, args)
            ?.getBoolean("canShowFocus") == true
    }.getOrDefault(false)

    /** One check per session. Never poll or repost a demoted notification. */
    fun posted(id: Int, onFocusReady: (() -> Unit)? = null) {
        if (current == null || audit != null || (Build.VERSION.SDK_INT < 36 && !xiaomi)) return
        val permission = allowed
        audit = runOnIoDispatcher {
            if (xiaomi && permission != false) {
                val enabled = canShowFocus()
                val becameAllowed = isActive && enabled && !focusAllowed
                if (isActive) focusAllowed = enabled
                if (becameAllowed) onFocusReady?.invoke()
            }
            if (Build.VERSION.SDK_INT < 36) return@runOnIoDispatcher
            delay(500)
            val posted = runCatching {
                manager.activeNotifications.firstOrNull { it.id == id && it.tag == null }?.notification
            }.getOrNull() ?: return@runOnIoDispatcher
            val eligible = eligible(posted)
            val promoted = posted.flags and FLAG_PROMOTED_ONGOING != 0
            Logs.d("LiveUpdate: permitted=$permission eligible=$eligible promoted=$promoted xiaomiFocus=$focusAllowed")
        }
    }

    private companion object {
        const val REQUEST = "android.requestPromotedOngoing"
        const val SHORT_TEXT = "android.shortCriticalText"
        const val FLAG_PROMOTED_ONGOING = 0x00040000
    }
}
