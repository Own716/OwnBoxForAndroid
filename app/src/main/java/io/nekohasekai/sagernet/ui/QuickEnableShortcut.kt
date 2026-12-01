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

package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.getSystemService
import io.nekohasekai.sagernet.ShortcutHelper
import io.nekohasekai.sagernet.ShortcutMode

class QuickEnableShortcut : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var finishRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ShortcutHelper.disableTransitions(this)
        handleLaunchIntent()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        ShortcutHelper.disableTransitions(this)
        if (intent != null) {
            setIntent(intent)
        }
        handleLaunchIntent()
    }

    private fun handleLaunchIntent() {
        finishRunnable?.let { handler.removeCallbacks(it) }
        finishRunnable = null

        if (Build.VERSION.SDK_INT >= 25) {
            getSystemService<ShortcutManager>()?.reportShortcutUsed("enable")
        }
        val startingService = ShortcutHelper.performActionInBgProcess(
            activity = this,
            mode = ShortcutMode.ENABLE,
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
