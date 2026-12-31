package io.nekohasekai.sagernet.database

import android.content.SharedPreferences
import io.nekohasekai.sagernet.database.HomeGroupState.Anchor
import io.nekohasekai.sagernet.database.HomeGroupState.Appearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.lang.reflect.Proxy

class HomeGroupStateTest {
    private val values = mutableMapOf<String, Any>()
    private val prefs = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "getInt", "getLong" -> values[args[0]] ?: args[1]
            "edit" -> proxy
            "putInt", "putLong" -> proxy.also { values[args[0] as String] = args[1] }
            "remove" -> proxy.also { values.remove(args[0]) }
            "apply" -> null
            else -> error(method.name)
        }
    } as SharedPreferences

    private fun group(id: Long) = HomeGroupState(id, prefs)

    @Test fun tabsAndAllGroupsKeepTheirOwnOverridesAfterRecreation() {
        group(12).appearance = Appearance(layout = 1, display = 0)
        group(21).appearance = Appearance(card = 1)
        group(-2).appearance = Appearance(layout = 0, display = 1)
        assertEquals(Appearance(1, null, 0), group(12).appearance)
        assertEquals(Appearance(null, 1, null), group(21).appearance)
        assertEquals(Appearance(0, null, 1), group(-2).appearance)
        assertEquals(Appearance(), group(22).appearance)
    }

    @Test fun followingDefaultsPreservesScrollAndOtherGroups() {
        group(1).anchor = Anchor(50, -17)
        group(1).appearance = Appearance(1, 1, 1)
        group(2).appearance = Appearance(display = 1)
        group(1).appearance = Appearance()
        assertEquals(Appearance(), group(1).appearance)
        assertEquals(Anchor(50, -17), group(1).anchor)
        assertEquals(Appearance(display = 1), group(2).appearance)
    }

    @Test fun removingAGroupOnlyClearsItsOwnState() {
        for (id in listOf(1L, 10L, -2L)) {
            group(id).appearance = Appearance(layout = 1)
            group(id).anchor = Anchor(30, -5)
        }
        group(1).clear()
        assertNull(group(1).anchor)
        assertEquals(Appearance(), group(1).appearance)
        for (id in listOf(10L, -2L)) {
            assertEquals(Appearance(layout = 1), group(id).appearance)
            assertEquals(Anchor(30, -5), group(id).anchor)
        }
    }
}
