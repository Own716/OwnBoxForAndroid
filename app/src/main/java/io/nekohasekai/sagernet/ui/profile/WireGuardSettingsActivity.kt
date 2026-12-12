package io.nekohasekai.sagernet.ui.profile

import android.os.Bundle
import android.text.InputType
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.wireguard.awgParameterNames
import io.nekohasekai.sagernet.fmt.wireguard.awgRuntimeParameters
import io.nekohasekai.sagernet.fmt.wireguard.replaceAwgParameters
import io.nekohasekai.sagernet.fmt.wireguard.validAwgValue
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.Type

import io.nekohasekai.sagernet.ktx.applyDefaultValues

class WireGuardSettingsActivity : ProfileSettingsActivity<WireGuardBean>() {

    override fun createEntity() = WireGuardBean().applyDefaultValues()

    private val pbm = PreferenceBindingManager()
    private val name = pbm.add(PreferenceBinding(Type.Text, "name"))
    private val serverAddress = pbm.add(PreferenceBinding(Type.Text, "serverAddress"))
    private val serverPort = pbm.add(PreferenceBinding(Type.TextToInt, "serverPort"))
    private val localAddress = pbm.add(PreferenceBinding(Type.Text, "localAddress"))
    private val privateKey = pbm.add(PreferenceBinding(Type.Text, "privateKey"))
    private val peerPublicKey = pbm.add(PreferenceBinding(Type.Text, "peerPublicKey"))
    private val peerPreSharedKey = pbm.add(PreferenceBinding(Type.Text, "peerPreSharedKey"))
    private val mtu = pbm.add(PreferenceBinding(Type.TextToInt, "mtu"))
    private val reserved = pbm.add(PreferenceBinding(Type.Text, "reserved"))
    private val listenPort = pbm.add(PreferenceBinding(Type.TextToInt, "listenPort"))
    private val persistentKeepaliveInterval =
        pbm.add(PreferenceBinding(Type.TextToInt, "persistentKeepaliveInterval"))

    override fun WireGuardBean.init() {
        pbm.writeToCacheAll(this)
        val values = awgRuntimeParameters()
        awgParameterNames.forEach { field ->
            DataStore.profileCacheStore.putString(field, values[field].orEmpty())
        }
    }

    override fun WireGuardBean.serialize() {
        pbm.fromCacheAll(this)
        replaceAwgParameters(awgParameterNames.associateWith { field ->
            DataStore.profileCacheStore.getString(field).orEmpty()
        })
    }

    override fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        addPreferencesFromResource(R.xml.wireguard_preferences)
        pbm.setPreferenceFragment(this)

        (serverPort.preference as EditTextPreference)
            .setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
        (privateKey.preference as EditTextPreference).summaryProvider = PasswordSummaryProvider
        (mtu.preference as EditTextPreference).setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        (listenPort.preference as EditTextPreference)
            .setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
        (persistentKeepaliveInterval.preference as EditTextPreference)
            .setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        for (field in awgParameterNames) {
            val pref = requireNotNull(findPreference<EditTextPreference>(field))
            pref.setOnPreferenceChangeListener { _, newValue ->
                val valid = validAwgValue(field, newValue.toString())
                if (!valid) {
                    Toast.makeText(requireContext(), getString(R.string.amneziawg_invalid_field, pref.title), Toast.LENGTH_LONG).show()
                }
                valid
            }
            when {
                field == "header_protection_key" -> {
                    pref.summaryProvider = Preference.SummaryProvider<EditTextPreference> {
                        if (it.text.isNullOrBlank()) getString(androidx.preference.R.string.not_set) else "••••••••"
                    }
                    pref.setOnBindEditTextListener {
                        it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    }
                }
                field.startsWith("i") -> {
                    pref.summaryProvider = Preference.SummaryProvider<EditTextPreference> {
                        val text = it.text.orEmpty()
                        when {
                            text.isBlank() -> getString(androidx.preference.R.string.not_set)
                            text.length > 42 -> text.take(42) + "…"
                            else -> text
                        }
                    }
                    pref.setOnBindEditTextListener {
                        it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                            InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        it.setSingleLine(false)
                        it.typeface = android.graphics.Typeface.MONOSPACE
                        it.minLines = 2
                        it.maxLines = 6
                    }
                }
                field.startsWith("h") -> pref.setOnBindEditTextListener {
                    it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    it.hint = "1000 / 1000-1999"
                }
                else -> pref.setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
            }
        }
    }

}
