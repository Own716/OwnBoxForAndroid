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
import android.widget.Toast
import androidx.core.content.getSystemService
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ui.VpnRequestActivity

internal enum class ShortcutMode {
    TOGGLE,
    ENABLE,
    DISABLE,
}

internal object ShortcutHelper {
    private const val CONNECT_TIMEOUT_MS = 3000L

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

    fun startTimeout(handler: Handler, onTimeout: () -> Unit): Runnable {
        val runnable = Runnable { onTimeout() }
        handler.postDelayed(runnable, CONNECT_TIMEOUT_MS)
        return runnable
    }

    fun performAction(
        activity: Activity,
        mode: ShortcutMode,
        state: BaseService.State,
        profileId: Long = -1L,
    ) {
        when (mode) {
            ShortcutMode.TOGGLE -> {
                when {
                    state == BaseService.State.Suspended -> {
                        if (profileId >= 0L && profileId != DataStore.selectedProxy) {
                            DataStore.selectedProxy = profileId
                            SagerNet.switchProfileService(profileId)
                        } else {
                            resumeOrRequestVpn(activity)
                        }
                    }
                    state.canStop -> {
                        if (profileId == DataStore.selectedProxy || profileId < 0L) {
                            SagerNet.stopService()
                        } else {
                            DataStore.selectedProxy = profileId
                            SagerNet.switchProfileService(profileId)
                        }
                    }
                    state == BaseService.State.Stopped || state == BaseService.State.Idle -> {
                        if (profileId >= 0L) DataStore.selectedProxy = profileId
                        startOrRequestVpn(activity)
                    }
                    state == BaseService.State.Stopping -> {
                        if (profileId >= 0L) DataStore.selectedProxy = profileId
                        startOrRequestVpn(activity)
                    }
                }
            }
            ShortcutMode.ENABLE -> {
                when {
                    state == BaseService.State.Suspended -> resumeOrRequestVpn(activity)
                    !state.started -> startOrRequestVpn(activity)
                }
            }
            ShortcutMode.DISABLE -> {
                if (state.canStop) {
                    SagerNet.stopService()
                }
            }
        }
    }

    private fun startOrRequestVpn(activity: Activity) {
        if (DataStore.selectedProxy <= 0L) {
            Toast.makeText(activity, R.string.profile_empty, Toast.LENGTH_SHORT).show()
            return
        }
        if (needsVpnPermission(activity)) {
            requestVpnPermission(activity)
            return
        }
        SagerNet.startService()
    }

    private fun resumeOrRequestVpn(activity: Activity) {
        if (needsVpnPermission(activity)) {
            SagerNet.stopService()
            requestVpnPermission(activity)
            return
        }
        SagerNet.smartResume()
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
class QuickToggleShortcut : Activity(), SagerConnection.Callback {
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_SHORTCUT)
    private val handler = Handler(Looper.getMainLooper())
    private var timeoutRunnable: Runnable? = null
    private var profileId = -1L
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ShortcutHelper.disableTransitions(this)
        if (intent.action == Intent.ACTION_CREATE_SHORTCUT) {
            setResult(RESULT_OK, ShortcutManagerCompat.createShortcutResultIntent(this,
                ShortcutInfoCompat.Builder(this, "toggle")
                    .setIntent(Intent(this,
                        QuickToggleShortcut::class.java).setAction(Intent.ACTION_MAIN))
                    .setIcon(IconCompat.createWithResource(this,
                        R.drawable.ic_shortcut_toggle_launcher))
                    .setShortLabel(getString(R.string.quick_toggle))
                    .build()))
            ShortcutHelper.finishNoAnim(this)
        } else {
            profileId = intent.getLongExtra("profile", -1L)
            timeoutRunnable = ShortcutHelper.startTimeout(handler) {
                if (!handled) {
                    handled = true
                    ShortcutHelper.finishNoAnim(this)
                }
            }
            connection.connect(this, this)
            if (Build.VERSION.SDK_INT >= 25) {
                getSystemService<ShortcutManager>()?.reportShortcutUsed(if (profileId >= 0) "shortcut-profile-$profileId" else "toggle")
            }
        }
    }

    override fun onServiceConnected(service: ISagerNetService) {
        if (handled) return
        handled = true
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        val state = BaseService.State.values().getOrElse(service.state) { BaseService.State.Stopped }
        ShortcutHelper.performAction(this, ShortcutMode.TOGGLE, state, profileId)
        ShortcutHelper.finishNoAnim(this)
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {}

    override fun onDestroy() {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        connection.disconnect(this)
        super.onDestroy()
    }
}
