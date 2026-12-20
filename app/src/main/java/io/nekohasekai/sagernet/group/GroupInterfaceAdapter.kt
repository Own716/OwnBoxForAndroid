package io.nekohasekai.sagernet.group

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ui.ThemedActivity
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

// RawUpdater counts reordered rows but deliberately omits them from the content diff.
internal fun subscriptionSummary(changed: Int, hasDetails: Boolean): Int = when {
    hasDetails -> R.string.group_updated
    changed > 0 -> R.string.group_order_changed
    else -> R.string.group_no_difference
}

class GroupInterfaceAdapter(val context: ThemedActivity) : GroupManager.Interface {

    override suspend fun confirm(message: String): Boolean {
        return suspendCoroutine {
            runOnMainDispatcher {
                MaterialAlertDialogBuilder(context).setTitle(R.string.confirm)
                    .setMessage(message)
                    .setPositiveButton(R.string.yes) { _, _ -> it.resume(true) }
                    .setNegativeButton(R.string.no) { _, _ -> it.resume(false) }
                    .setOnCancelListener { _ -> it.resume(false) }
                    .show()
            }
        }
    }

    override suspend fun onUpdateSuccess(
        group: ProxyGroup,
        changed: Int,
        added: List<String>,
        updated: Map<String, String>,
        deleted: List<String>,
        duplicate: List<String>,
        byUser: Boolean,
        retained: List<String>
    ) {
        if (!byUser) return

        var status = ""
        if (added.isNotEmpty()) {
            status += context.getString(
                    R.string.group_added, added.joinToString("\n", postfix = "\n\n")
            )
        }
        if (updated.isNotEmpty()) {
            status += context.getString(R.string.group_changed,
                    updated.map { it }.joinToString("\n", postfix = "\n\n") {
                        if (it.key == it.value) it.key else "${it.key} => ${it.value}"
                    })
        }
        if (retained.isNotEmpty()) {
            status += context.getString(
                    R.string.group_retained, retained.joinToString("\n", postfix = "\n\n")
            )
        }
        if (deleted.isNotEmpty()) {
            status += context.getString(
                    R.string.group_deleted, deleted.joinToString("\n", postfix = "\n\n")
            )
        }
        if (duplicate.isNotEmpty()) {
            status += context.getString(
                    R.string.group_duplicate, duplicate.joinToString("\n", postfix = "\n\n")
            )
        }

        val summaryId = subscriptionSummary(changed, status.isNotBlank())
        val summary = if (summaryId == R.string.group_updated) {
            context.getString(summaryId, group.displayName(), changed)
        } else {
            context.getString(summaryId, group.displayName())
        }
        context.snackbar(summary).show()
        val dialogMessage = status.trim().ifEmpty { summary }

        onMainDispatcher {
            if (context.isFinishing || context.isDestroyed) return@onMainDispatcher
            delay(500L)
            if (context.isFinishing || context.isDestroyed) return@onMainDispatcher

            MaterialAlertDialogBuilder(context).setTitle(
                    context.getString(
                            R.string.group_diff, group.displayName()
                    )
            ).setMessage(dialogMessage).setPositiveButton(android.R.string.ok, null).show()
        }

    }

    override suspend fun onUpdateFailure(group: ProxyGroup, message: String) {
        onMainDispatcher {
            context.snackbar(message).show()
        }
    }

    override suspend fun alert(message: String) {
        return suspendCoroutine {
            runOnMainDispatcher {
                MaterialAlertDialogBuilder(context).setTitle(R.string.ooc_warning)
                    .setMessage(message)
                    .setPositiveButton(android.R.string.ok) { _, _ -> it.resume(Unit) }
                    .setOnCancelListener { _ -> it.resume(Unit) }
                    .show()
            }
        }
    }

}