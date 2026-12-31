package io.nekohasekai.sagernet.utils

import android.Manifest
import io.nekohasekai.sagernet.ui.matchesAppSearchQuery
import io.nekohasekai.sagernet.ui.mergeSelectedPackageNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageCacheFilterTest {

    @Test
    fun selectablePackagesIncludeSystemComponentsWithoutInternetPermission() {
        val packages = listOf(
            "com.oplus.nas",
            "com.oplus.nas.network",
            "com.oplus.nas.recovery",
        )
        for (pkg in packages) {
            assertTrue(
                "Expected $pkg to be selectable",
                shouldIncludeSelectablePackage(
                    packageName = pkg,
                    hasApplicationInfo = true,
                    isApex = false,
                    isResourceOverlay = false,
                ),
            )
            assertFalse(
                "Expected $pkg without INTERNET not to enter classifier installedPackages",
                hasInternetPermissionOrSystem(
                    packageName = pkg,
                    requestedPermissions = emptyArray(),
                    permissionsLoaded = true,
                ),
            )
        }
    }

    @Test
    fun selectablePackagesExcludeOverlayApexMissingAppInfoAndBlankName() {
        assertFalse(
            shouldIncludeSelectablePackage(
                packageName = "com.android.theme.icon.rounded",
                hasApplicationInfo = true,
                isApex = false,
                isResourceOverlay = true,
            ),
        )
        assertFalse(
            shouldIncludeSelectablePackage(
                packageName = "com.android.art",
                hasApplicationInfo = true,
                isApex = true,
                isResourceOverlay = false,
            ),
        )
        assertFalse(
            shouldIncludeSelectablePackage(
                packageName = "com.example.noappinfo",
                hasApplicationInfo = false,
                isApex = false,
                isResourceOverlay = false,
            ),
        )
        assertFalse(
            shouldIncludeSelectablePackage(
                packageName = "   ",
                hasApplicationInfo = true,
                isApex = false,
                isResourceOverlay = false,
            ),
        )
        assertFalse(
            shouldIncludeSelectablePackage(
                packageName = null,
                hasApplicationInfo = true,
                isApex = false,
                isResourceOverlay = false,
            ),
        )
    }

    @Test
    fun internetPermissionFilterAllowsAndroidAndInternetPackages() {
        assertTrue(
            hasInternetPermissionOrSystem(
                packageName = "android",
                requestedPermissions = null,
                permissionsLoaded = true,
            ),
        )
        assertTrue(
            hasInternetPermissionOrSystem(
                packageName = "org.telegram.messenger",
                requestedPermissions = arrayOf(Manifest.permission.INTERNET),
                permissionsLoaded = true,
            ),
        )
        assertFalse(
            hasInternetPermissionOrSystem(
                packageName = "com.oplus.nas",
                requestedPermissions = null,
                permissionsLoaded = true,
            ),
        )
    }

    @Test
    fun internetPermissionFilterKeepsPackagesWhenPermissionsFallbackNotLoaded() {
        assertTrue(
            hasInternetPermissionOrSystem(
                packageName = "com.oplus.nas",
                requestedPermissions = null,
                permissionsLoaded = false,
            ),
        )
        assertTrue(
            hasInternetPermissionOrSystem(
                packageName = "com.example.userapp",
                requestedPermissions = null,
                permissionsLoaded = false,
            ),
        )
    }

    @Test
    fun searchQueryMatchesChineseLabelPackageNameTrimmedCaseInsensitiveAndUid() {
        assertTrue(matchesAppSearchQuery("网络服务", "com.oplus.nas", 1001, "网络服务"))
        assertTrue(matchesAppSearchQuery("网络服务", "com.oplus.nas", 1001, "com.oplus.nas"))
        assertTrue(matchesAppSearchQuery("网络服务", "com.oplus.nas", 1001, " com.oplus.nas "))
        assertTrue(matchesAppSearchQuery("网络服务", "com.oplus.nas", 1001, "COM.OPLUS.NAS"))
        assertTrue(matchesAppSearchQuery("网络服务", "com.oplus.nas", 1001, "1001"))
        assertTrue(matchesAppSearchQuery("网络服务", "com.oplus.nas", 1001, "   "))
        assertFalse(matchesAppSearchQuery("网络服务", "com.oplus.nas", 1001, "com.android.vending"))
    }

    @Test
    fun mergeSelectedPackageNamesPreservesUnlistedDeduplicatesAndExcludesSelf() {
        val merged = mergeSelectedPackageNames(
            selectedVisiblePackages = listOf(
                "com.oplus.nas",
                "  ",
                "com.ownbox.app",
                "org.telegram.messenger",
            ),
            unlistedPackages = listOf(
                "com.hidden.system.pkg",
                "com.oplus.nas",
                "com.ownbox.app",
                "",
                "  com.extra.pkg  ",
            ),
            excludePackage = "com.ownbox.app",
        )
        assertEquals(
            "com.oplus.nas\norg.telegram.messenger\ncom.hidden.system.pkg\ncom.extra.pkg",
            merged,
        )
    }
}
