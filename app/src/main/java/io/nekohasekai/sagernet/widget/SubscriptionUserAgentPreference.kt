package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.widget.AppCompatSpinner
import androidx.core.content.res.TypedArrayUtils
import androidx.core.widget.doAfterTextChanged
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DEFAULT_SUBSCRIPTION_UA
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs

class SubscriptionUserAgentPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = TypedArrayUtils.getAttr(
        context, androidx.preference.R.attr.preferenceStyle, android.R.attr.preferenceStyle
    ),
    defStyleRes: Int = 0,
) : Preference(context, attrs, defStyleAttr, defStyleRes) {

    companion object {
        val PRESETS = listOf(
            DEFAULT_SUBSCRIPTION_UA,
            "NekoBox/Android/1.4.2 (Prefer ClashMeta Format)",
            "clash-meta",
            "v2rayNG/1.9.39",
            "v2rayN/7.8.2",
            "sing-box/1.15.0",
            "Singbox/1.14",
            "sing-box/1.14.0",
            "Throne/1.0.0",
            "NekoBox/Android/1.3.1 (sing-box v1.14.0)",
        )
    }

    init {
        key = Key.DEFAULT_SUBSCRIPTION_USER_AGENT
        isPersistent = false
    }

    override fun onAttached() {
        super.onAttached()
        summary = DataStore.defaultSubscriptionUserAgent
    }

    override fun onClick() {
        try {
            showCustomDialog()
        } catch (e: Throwable) {
            Logs.w(e)
            showFallbackDialog()
        }
    }

    private fun showCustomDialog() {
        val builder = MaterialAlertDialogBuilder(context)
        val dialogContext = builder.context
        val view = LayoutInflater.from(dialogContext).inflate(R.layout.layout_dialog_user_agent, null)
        val spinner = view.findViewById<AppCompatSpinner>(R.id.spinner_ua_presets)
        val editUa = view.findViewById<EditText>(R.id.edit_user_agent)
        val cbUpdateAll = view.findViewById<CompoundButton>(R.id.cb_update_all_subs)

        val currentUa = DataStore.defaultSubscriptionUserAgent
        editUa.setText(currentUa)
        editUa.setSelection(currentUa.length)

        spinner.adapter = ArrayAdapter(
            dialogContext, android.R.layout.simple_spinner_dropdown_item,
            PRESETS + dialogContext.getString(R.string.ua_preset_custom),
        )
        bindUserAgentPresets(spinner, editUa, PRESETS)

        builder
            .setTitle(R.string.default_subscription_user_agent)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newUa = editUa.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_SUBSCRIPTION_UA
                DataStore.defaultSubscriptionUserAgent = newUa
                summary = newUa
                if (cbUpdateAll?.isChecked == true) {
                    DataStore.updateUnlockedSubscriptionUserAgents(newUa)
                }
                Toast.makeText(dialogContext, R.string.ua_updated_toast, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.reset_to_default) { _, _ ->
                val defaultUa = DEFAULT_SUBSCRIPTION_UA
                DataStore.defaultSubscriptionUserAgent = defaultUa
                summary = defaultUa
                if (cbUpdateAll?.isChecked == true) {
                    DataStore.updateUnlockedSubscriptionUserAgents(defaultUa)
                }
                Toast.makeText(dialogContext, R.string.ua_updated_toast, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showFallbackDialog() {
        val currentUa = DataStore.defaultSubscriptionUserAgent
        val input = EditText(context).apply {
            setText(currentUa)
            setSelection(currentUa.length)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.default_subscription_user_agent)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newUa = input.text?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: DEFAULT_SUBSCRIPTION_UA
                DataStore.defaultSubscriptionUserAgent = newUa
                summary = newUa
                Toast.makeText(context, R.string.ua_updated_toast, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.reset_to_default) { _, _ ->
                val defaultUa = DEFAULT_SUBSCRIPTION_UA
                DataStore.defaultSubscriptionUserAgent = defaultUa
                summary = defaultUa
                Toast.makeText(context, R.string.ua_updated_toast, Toast.LENGTH_SHORT).show()
            }
            .show()
    }
}

// The last spinner row is a label for free-form input, never a value to save.
internal fun bindUserAgentPresets(spinner: AppCompatSpinner, input: EditText, values: List<String>) {
    fun indexForInput() = values.indexOf(input.text.toString().trim()).let { if (it < 0) values.size else it }
    var selected = indexForInput()
    spinner.setSelection(selected, false)
    spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            // Ignore initialization and callbacks caused by typing into the editor.
            if (position == selected || position != spinner.selectedItemPosition) return
            selected = position
            if (position in values.indices) {
                input.setText(values[position])
                input.setSelection(input.length())
            } else {
                input.requestFocus()
                input.selectAll()
            }
        }

        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }
    input.doAfterTextChanged {
        val index = indexForInput()
        if (index != selected) {
            selected = index
            spinner.setSelection(index, false)
        }
    }
}
