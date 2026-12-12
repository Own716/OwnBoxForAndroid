package moe.matsuri.nb4a.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.preference.ListPreference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R

class MTUPreference
@JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = R.attr.dropdownPreferenceStyle
) : ListPreference(context, attrs, defStyle, 0) {

    companion object {
        const val CUSTOM_MTU_SENTINEL = "__custom__"
        private const val MIN_MTU = 1280
        private const val MAX_MTU = 9000
    }

    init {
        setSummaryProvider {
            val current = preferenceDataStore?.getString(key, null) ?: value
            current?.takeIf { it.isNotBlank() && it != CUSTOM_MTU_SENTINEL } ?: "1400"
        }
        dialogLayoutResource = R.layout.layout_mtu_help
    }

    override fun callChangeListener(newValue: Any?): Boolean {
        if (newValue?.toString() == CUSTOM_MTU_SENTINEL) {
            showCustomMtuDialog()
            return false
        }
        return super.callChangeListener(newValue)
    }

    private fun showCustomMtuDialog() {
        val currentText = (preferenceDataStore?.getString(key, null) ?: value)
            ?.takeIf { it.isNotBlank() && it != CUSTOM_MTU_SENTINEL }
            ?: "1400"
        val view = EditText(context).apply {
            inputType = EditorInfo.TYPE_CLASS_NUMBER
            hint = context.getString(R.string.ui_mtu_limit, MIN_MTU, MAX_MTU)
            isSingleLine = true
            setText(currentText)
            setSelection(text.length)
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.ui_mtu)
            .setMessage(context.getString(R.string.ui_mtu_limit, MIN_MTU, MAX_MTU))
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val mtu = view.text.toString().trim().toIntOrNull()
            if (mtu == null || mtu !in MIN_MTU..MAX_MTU) {
                view.error = view.hint
                return@setOnClickListener
            }
            if (super.callChangeListener(mtu.toString())) {
                value = mtu.toString()
                notifyChanged()
                dialog.dismiss()
            }
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val itemView: View = holder.itemView
        itemView.setOnLongClickListener {
            showCustomMtuDialog()
            true
        }
    }

}
