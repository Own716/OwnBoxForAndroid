package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.view.View
import androidx.annotation.StringRes
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.ktx.Logs
import java.lang.ref.WeakReference

object MessageStore {
    private var currentActivity: WeakReference<Activity>? = null
    private var snackbar: Snackbar? = null

    fun setCurrentActivity(activity: Activity) {
        currentActivity = WeakReference(activity)
    }

    fun getCurrentActivity(): Activity? = currentActivity?.get()

    fun showMessage(message: String) {
        val activity = currentActivity?.get() ?: return
        try {
            snackbar?.dismiss()
            val nextSnackbar = (activity as? ThemedActivity)?.let { themed ->
                runCatching { themed.snackbar(message) }.getOrNull()
            } ?: Snackbar.make(
                activity.window.decorView.findViewById<View>(android.R.id.content),
                message,
                Snackbar.LENGTH_LONG,
            )
            snackbar = nextSnackbar
            nextSnackbar.show()
        } catch (e: Exception) {
            Logs.w("Failed to show snackbar", e)
        }
    }

    fun showMessage(activity: Activity, @StringRes resId: Int) {
        showMessage(activity.getString(resId))
    }

    fun showMessage(activity: Activity, message: String) {
        showMessage(message)
    }

    fun showMessage(activity: Activity, @StringRes resId: Int, vararg formatArgs: Any) {
        showMessage(activity.getString(resId, *formatArgs))
    }
} 
