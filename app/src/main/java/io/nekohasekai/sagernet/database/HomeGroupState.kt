// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.database

import android.content.Context
import android.content.SharedPreferences
import io.nekohasekai.sagernet.SagerNet

/** Local UI state. The synthetic All Groups page has its own stable ID too. */
internal class HomeGroupState(
    id: Long,
    private val prefs: SharedPreferences = SagerNet.application
        .getSharedPreferences("home_group_state", Context.MODE_PRIVATE),
) {
    private val layout = "$id.layout"
    private val card = "$id.card"
    private val display = "$id.display"
    private val node = "$id.node"
    private val offset = "$id.offset"

    // An unset field follows the global setting, even if another field is customized.
    data class Appearance(val layout: Int? = null, val card: Int? = null, val display: Int? = null)
    data class Anchor(val nodeId: Long, val offset: Int)

    private fun option(key: String) = prefs.getInt(key, -1).takeIf { it in 0..1 }

    private fun SharedPreferences.Editor.option(key: String, value: Int?) =
        if (value == null) remove(key) else putInt(key, value)

    var appearance: Appearance
        get() = Appearance(option(layout), option(card), option(display))
        set(value) {
            prefs.edit().option(layout, value.layout).option(card, value.card)
                .option(display, value.display).apply()
        }

    var anchor: Anchor?
        get() = prefs.getLong(node, 0L).takeIf { it > 0L }?.let { Anchor(it, prefs.getInt(offset, 0)) }
        set(value) {
            if (value == null) {
                prefs.edit().remove(node).remove(offset).apply()
            } else if (value != anchor) {
                prefs.edit().putLong(node, value.nodeId).putInt(offset, value.offset).apply()
            }
        }

    fun clear() {
        prefs.edit().remove(layout).remove(card).remove(display).remove(node).remove(offset).apply()
    }
}
