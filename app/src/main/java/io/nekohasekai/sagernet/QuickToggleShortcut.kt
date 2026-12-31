/*******************************************************************************
 *                                                                             *
 *  Copyright (C) 2017 by Max Lv <max.c.lv@gmail.com>                          *
 *  Copyright (C) 2017 by Mygod Studio <contact-shadowsocks-android@mygod.be>  *
 *                                                                             *
 *  This program is free software: you can redistribute it and/or modify       *
 *  it under the terms of the GNU General Public License as published by       *
 *  the Free Software Foundation, either version 3 of the License, or          *
 *  (at your option) any later version.                                        *
 *                                                                             *
 *  This program is distributed in the hope that it will be useful,            *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of             *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the              *
 *  GNU General Public License for more details.                               *
 *                                                                             *
 *  You should have received a copy of the GNU General Public License          *
 *  along with this program. If not, see <http://www.gnu.org/licenses/>.       *
 *                                                                             *
 *******************************************************************************/

package io.nekohasekai.sagernet

import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.getSystemService
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ui.VpnRequestActivity

internal enum class ShortcutMode {
    TOGGLE,
    ENABLE,
    DISABLE,
}

internal object ShortcutHelper {
    private const val DEBOUNCE_MS = 400L
    const val START_FINISH_DELAY_MS = 250L

    @Volatile
    private var lastTriggerMode: ShortcutMode? = null

    @Volatile
    private var lastTriggerProfileId: Long = Long.MIN_VALUE

    @Volatile
    private var lastTriggerElapsedMs: Long = 0L

    fun disableTransitions(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
    }

    fun finishNoAnim(activity: Activity) {
        if (!activity.isFinishing) {
            activity.finish()
        }
        disableTransitions(activity)
    }

    /**
     * Executes the shortcut action directly inside the `:bg` process so cold starts do not wait
     * on cross-process ServiceConnection handshakes. Returns `true` when starting the service
     * so the caller can delay activity teardown briefly for foreground service promotion.
     */
    fun performActionInBgProcess(
        activity: Activity,
        mode: ShortcutMode,
        profileId: Long = -1L,
    ): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastTriggerMode == mode &&
            lastTriggerProfileId == profileId &&
            now - lastTriggerElapsedMs < DEBOUNCE_MS
        ) {
            return false
        }
        lastTriggerMode = mode
        lastTriggerProfileId = profileId
        lastTriggerElapsedMs = now

        val directService = DataStore.baseService
        val state = directService?.data?.state ?: BaseService.State.Stopped

        return when (mode) {
            ShortcutMode.TOGGLE -> handleToggle(activity, directService, state, profileId)
            ShortcutMode.ENABLE -> handleEnable(activity, state)
            ShortcutMode.DISABLE -> {
                if (state.canStop) {
                    if (directService != null) {
                        directService.stopRunner(false)
                    } else {
                        SagerNet.stopService()
                    }
                    showToast(activity.getString(R.string.msg_toggle_off))
                } else {
                    showToast(activity.getString(R.string.msg_toggle_already_off))
                }
                false
            }
        }
    }

    private fun handleToggle(
        activity: Activity,
        directService: BaseService.Interface?,
        state: BaseService.State,
        profileId: Long,
    ): Boolean {
        return when {
            state == BaseService.State.Stopping -> {
                if (directService != null) {
                    directService.stopRunner(false)
                } else {
                    SagerNet.stopService()
                }
                showToast(activity.getString(R.string.msg_toggle_stopping))
                false
            }

            state == BaseService.State.Suspended -> {
                if (profileId >= 0L && profileId != DataStore.selectedProxy) {
                    DataStore.selectedProxy = profileId
                    if (directService != null) {
                        directService.switchProfile(profileId)
                    } else {
                        SagerNet.switchProfileService(profileId)
                    }
                    showToast(activity.getString(R.string.msg_toggle_switch))
                    false
                } else {
                    resumeOrRequestVpn(activity)
                    false
                }
            }

            state.canStop -> {
                if (profileId < 0L || profileId == DataStore.selectedProxy) {
                    if (directService != null) {
                        directService.stopRunner(false)
                    } else {
                        SagerNet.stopService()
                    }
                    showToast(activity.getString(R.string.msg_toggle_off))
                } else {
                    DataStore.selectedProxy = profileId
                    if (directService != null) {
                        directService.switchProfile(profileId)
                    } else {
                        SagerNet.switchProfileService(profileId)
                    }
                    showToast(activity.getString(R.string.msg_toggle_switch))
                }
                false
            }

            else -> {
                if (profileId >= 0L) {
                    DataStore.selectedProxy = profileId
                }
                startOrRequestVpn(activity)
            }
        }
    }

    private fun handleEnable(
        activity: Activity,
        state: BaseService.State,
    ): Boolean {
        return when {
            state == BaseService.State.Suspended -> {
                resumeOrRequestVpn(activity)
                false
            }

            !state.started && state != BaseService.State.Connecting -> {
                startOrRequestVpn(activity)
            }

            else -> {
                showToast(activity.getString(R.string.msg_toggle_already_on))
                false
            }
        }
    }

    private fun startOrRequestVpn(activity: Activity): Boolean {
        if (DataStore.selectedProxy <= 0L) {
            val fallback = runCatching {
                SagerDatabase.proxyDao.getAll().firstOrNull { !DataStore.isGroupDisabled(it.groupId) }
            }.getOrNull()
            if (fallback != null) {
                DataStore.selectedProxy = fallback.id
            } else {
                showToast(activity.getString(R.string.profile_empty))
                return false
            }
        }
        if (needsVpnPermission(activity)) {
            requestVpnPermission(activity)
            return false
        }
        SagerNet.startService()
        showToast(activity.getString(R.string.msg_toggle_start))
        return true
    }

    private fun resumeOrRequestVpn(activity: Activity) {
        if (needsVpnPermission(activity)) {
            SagerNet.stopService()
            requestVpnPermission(activity)
            return
        }
        SagerNet.smartResume()
        showToast(activity.getString(R.string.msg_toggle_resume))
    }

    private fun showToast(text: String) {
        runCatching {
            Toast.makeText(SagerNet.application, text, Toast.LENGTH_SHORT).show()
        }
    }

    private fun needsVpnPermission(activity: Activity): Boolean {
        return DataStore.serviceMode == Key.MODE_VPN && VpnService.prepare(activity) != null
    }

    private fun requestVpnPermission(activity: Activity) {
        activity.startActivity(
            Intent(activity, VpnRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

@Suppress("DEPRECATION")
class QuickToggleShortcut : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var finishRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ShortcutHelper.disableTransitions(this)
        handleLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        ShortcutHelper.disableTransitions(this)
        if (intent != null) {
            setIntent(intent)
        }
        handleLaunchIntent(intent ?: this.intent)
    }

    private fun handleLaunchIntent(launchIntent: Intent?) {
        finishRunnable?.let { handler.removeCallbacks(it) }
        finishRunnable = null

        if (launchIntent?.action == Intent.ACTION_CREATE_SHORTCUT) {
            setResult(
                RESULT_OK,
                ShortcutManagerCompat.createShortcutResultIntent(
                    this,
                    ShortcutInfoCompat.Builder(this, "toggle")
                        .setIntent(
                            Intent(this, QuickToggleShortcut::class.java)
                                .setAction(Intent.ACTION_MAIN)
                        )
                        .setIcon(
                            IconCompat.createWithResource(
                                this, R.drawable.ic_shortcut_toggle_launcher
                            )
                        )
                        .setShortLabel(getString(R.string.quick_toggle))
                        .build()
                )
            )
            ShortcutHelper.finishNoAnim(this)
            return
        }

        val profileId = launchIntent?.getLongExtra("profile", -1L) ?: -1L
        if (Build.VERSION.SDK_INT >= 25) {
            getSystemService<ShortcutManager>()?.reportShortcutUsed(
                if (profileId >= 0) "shortcut-profile-$profileId" else "toggle"
            )
        }
        val startingService = ShortcutHelper.performActionInBgProcess(
            activity = this,
            mode = ShortcutMode.TOGGLE,
            profileId = profileId,
        )
        if (startingService) {
            val runnable = Runnable { ShortcutHelper.finishNoAnim(this) }
            finishRunnable = runnable
            handler.postDelayed(runnable, ShortcutHelper.START_FINISH_DELAY_MS)
        } else {
            ShortcutHelper.finishNoAnim(this)
        }
    }

    override fun onDestroy() {
        finishRunnable?.let { handler.removeCallbacks(it) }
        finishRunnable = null
        super.onDestroy()
    }
}
