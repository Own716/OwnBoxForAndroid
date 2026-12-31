package io.nekohasekai.sagernet.ui.profile

import android.os.Bundle
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.hysteria.Hy2PinPolicy
import io.nekohasekai.sagernet.fmt.hysteria.normalizeHysteriaPinSha256
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import moe.matsuri.nb4a.ui.SimpleMenuPreference

class HysteriaSettingsActivity : ProfileSettingsActivity<HysteriaBean>() {

    private companion object {
        const val PIN_ENDPOINT = "hy2PinDraftEndpoint"
        const val PIN_EDITED = "hy2PinDraftEdited"
        const val PIN_ORIGINAL = "hy2PinOriginalDigest"
    }

    private val saving = AtomicBoolean(false)
    private val cache get() = DataStore.profileCacheStore

    private fun stamp(bean: HysteriaBean) = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(KryoConverters.serialize(bean))
    )

    override fun createEntity() = HysteriaBean().applyDefaultValues()

    override fun HysteriaBean.init() {
        cache.putString(PIN_ORIGINAL, stamp(this))
        cache.putString(PIN_ENDPOINT, Hy2PinPolicy.endpoint(this))
        cache.putBoolean(PIN_EDITED, false)
        DataStore.profileName = name
        DataStore.protocolVersion = protocolVersion
        DataStore.serverAddress = serverAddress
        DataStore.serverPorts = serverPorts
        DataStore.serverObfs = obfuscation
        DataStore.serverObfsType = obfsType ?: "salamander"
        DataStore.serverAuthType = authPayloadType
        DataStore.serverProtocolInt = protocol
        DataStore.serverPassword = authPayload
        DataStore.serverSNI = sni
        DataStore.serverALPN = alpn
        DataStore.serverCertificates = caText
        DataStore.serverPinSha256 = pinSha256 ?: ""
        DataStore.serverAllowInsecure = allowInsecure
        DataStore.serverUploadSpeed = uploadMbps
        DataStore.serverDownloadSpeed = downloadMbps
        DataStore.serverStreamReceiveWindow = streamReceiveWindow
        DataStore.serverConnectionReceiveWindow = connectionReceiveWindow
        DataStore.serverDisableMtuDiscovery = disableMtuDiscovery
        DataStore.serverHopInterval = hopInterval
    }

    override fun HysteriaBean.serialize() {
        name = DataStore.profileName
        val nextVersion = DataStore.protocolVersion
        Hy2PinPolicy.applyEdit(this, nextVersion, DataStore.serverPinSha256, cache.getBoolean(PIN_EDITED, false))
        protocolVersion = nextVersion
        serverAddress = DataStore.serverAddress
        serverPorts = DataStore.serverPorts
        obfuscation = DataStore.serverObfs
        obfsType = DataStore.serverObfsType
        authPayloadType = DataStore.serverAuthType
        authPayload = DataStore.serverPassword
        protocol = DataStore.serverProtocolInt
        sni = DataStore.serverSNI
        alpn = DataStore.serverALPN
        caText = DataStore.serverCertificates
        allowInsecure = DataStore.serverAllowInsecure
        uploadMbps = DataStore.serverUploadSpeed
        downloadMbps = DataStore.serverDownloadSpeed
        streamReceiveWindow = DataStore.serverStreamReceiveWindow
        connectionReceiveWindow = DataStore.serverConnectionReceiveWindow
        disableMtuDiscovery = DataStore.serverDisableMtuDiscovery
        hopInterval = DataStore.serverHopInterval
    }

    private fun draftEndpoint(): String = Hy2PinPolicy.endpoint(HysteriaBean().apply {
        protocolVersion = DataStore.protocolVersion
        serverAddress = DataStore.serverAddress
        serverPorts = DataStore.serverPorts
        sni = DataStore.serverSNI
    })

    private fun pinError(value: String): Int? = when {
        value.isBlank() -> null
        value.split(',', '\n').filter { it.isNotBlank() }.let { parts ->
            parts.isEmpty() || parts.any { normalizeHysteriaPinSha256(it).isEmpty() }
        } -> R.string.hy2_pin_format
        draftEndpoint().isBlank() -> R.string.hy2_pin_config
        DataStore.serverCertificates.isNotBlank() -> R.string.hy2_pin_ca
        DataStore.globalAllowInsecure -> R.string.hy2_pin_disabled
        DataStore.serverAllowInsecure -> R.string.hy2_pin_skip
        else -> null
    }

    private fun rememberInput() {
        cache.putString(PIN_ENDPOINT, draftEndpoint())
        cache.putBoolean(PIN_EDITED, true)
    }

    override suspend fun saveAndExit() {
        if (!saving.compareAndSet(false, true)) return
        try {
            val id = DataStore.editingId
            if (id != intent.getLongExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, 0L)) {
                throw PinProblem(R.string.hy2_pin_stale)
            }
            val pin = DataStore.serverPinSha256
            if (DataStore.protocolVersion == 2 && pin.isNotBlank()) {
                if (draftEndpoint() != cache.getString(PIN_ENDPOINT)) {
                    throw PinProblem(R.string.hy2_pin_recheck)
                }
                if (cache.getBoolean(PIN_EDITED, false)) pinError(pin)?.let { throw PinProblem(it) }
            }
            if (id == 0L) return super.saveAndExit()
            val original = proxyEntity?.hysteriaBean ?: throw PinProblem(R.string.hy2_pin_stale)
            if (original.protocolVersion != 2 && DataStore.protocolVersion != 2) return super.saveAndExit()
            if (original.pinOrigin == Hy2PinPolicy.MANUAL && DataStore.protocolVersion == 2 &&
                pin.isNotBlank() && (original.allowInsecure != DataStore.serverAllowInsecure ||
                    original.caText != DataStore.serverCertificates)
            ) pinError(pin)?.let { throw PinProblem(it) }
            val edited = original.clone().apply { serialize() }
            val expected = cache.getString(PIN_ORIGINAL)
            val group = DataStore.editingGroup
            if (group in GroupUpdater.updating) throw PinProblem(R.string.hy2_pin_busy)
            // Keep live counters/order. A subscription refresh cannot be undone by a stale editor.
            SagerDatabase.instance.runInTransaction {
                val row = SagerDatabase.proxyDao.getById(id) ?: throw PinProblem(R.string.hy2_pin_stale)
                val fresh = row.hysteriaBean ?: throw PinProblem(R.string.hy2_pin_stale)
                if (row.groupId != group || stamp(fresh) != expected) throw PinProblem(R.string.hy2_pin_stale)
                row.hysteriaBean = edited
                check(SagerDatabase.proxyDao.updateProxy(row) == 1)
            }
            if (id == DataStore.selectedProxy) SagerNet.stopService()
            try {
                ProfileManager.postUpdate(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The profile is already durable. Do not repeat the write on a listener error.
            }
            onMainDispatcher { finish() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onMainDispatcher {
                Toast.makeText(this@HysteriaSettingsActivity,
                    (e as? PinProblem)?.reason ?: R.string.hy2_pin_storage, Toast.LENGTH_LONG).show()
            }
        } finally {
            saving.set(false)
        }
    }

    override fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        addPreferencesFromResource(R.xml.hysteria_preferences)

        val pin = requireNotNull(findPreference<Hy2PinPreference>(Key.SERVER_PIN_SHA256))
        val insecure = requireNotNull(findPreference<SwitchPreferenceCompat>(Key.SERVER_ALLOW_INSECURE))
        val host = this@HysteriaSettingsActivity
        val stored = if (DataStore.editingId == 0L) null else host.proxyEntity?.hysteriaBean
        fun refreshPinSummary() {
            pin.summaryProvider = Preference.SummaryProvider<EditTextPreference> { pref ->
                val value = pref.text.orEmpty().trim()
                val first = value.substringBefore(',').substringBefore('\n').trim()
                val preview = if (first.length > 20) first.take(8) + "…" + first.takeLast(8) else first
                val status = when {
                    host.cache.getBoolean(PIN_EDITED, false) -> R.string.hy2_pin_pending
                    stored?.pinReview == true && Hy2PinPolicy.protectedPin(stored) -> R.string.hy2_pin_preserved
                    stored?.pinReview == true -> R.string.hy2_pin_moved
                    value.isBlank() -> androidx.preference.R.string.not_set
                    stored?.pinOrigin == Hy2PinPolicy.MANUAL -> R.string.hy2_pin_manual
                    stored?.pinOrigin == Hy2PinPolicy.LEGACY -> R.string.hy2_pin_legacy
                    else -> null
                }
                listOfNotNull(preview.takeIf { it.isNotEmpty() }, status?.let { host.getString(it) })
                    .joinToString("\n")
            }
        }
        refreshPinSummary()
        pin.setOnPreferenceChangeListener { _, newValue ->
            val reason = host.pinError(newValue.toString())
            if (reason != null) {
                Toast.makeText(host, reason, Toast.LENGTH_LONG).show()
                false
            } else {
                host.rememberInput()
                refreshPinSummary()
                true
            }
        }
        val dialog = Hy2CertificateDialog(host, this) { value ->
            host.rememberInput()
            insecure.isChecked = false
            pin.text = value
            refreshPinSummary()
        }
        pin.onFetch = { if (DataStore.protocolVersion == 2) dialog.open() }

        val authType = findPreference<SimpleMenuPreference>(Key.SERVER_AUTH_TYPE)!!
        val authPayload = findPreference<EditTextPreference>(Key.SERVER_PASSWORD)!!
        authPayload.isVisible = authType.value != "${HysteriaBean.TYPE_NONE}"
        authType.setOnPreferenceChangeListener { _, newValue ->
            authPayload.isVisible = newValue != "${HysteriaBean.TYPE_NONE}"
            true
        }

        val protocol = findPreference<SimpleMenuPreference>(Key.SERVER_PROTOCOL)!!
        val alpn = findPreference<EditTextPreference>(Key.SERVER_ALPN)!!
        val obfsTypePref = findPreference<SimpleMenuPreference>(Key.SERVER_OBFS_TYPE)

        fun updateVersion(v: Int) {
            pin.isVisible = (v == 2)
            if (v == 2) {
                authPayload.isVisible = true
                obfsTypePref?.isVisible = true
                //
                authType.isVisible = false
                protocol.isVisible = false
                alpn.isVisible = false
                //
                findPreference<EditTextPreference>(Key.SERVER_STREAM_RECEIVE_WINDOW)!!.isVisible =
                    false
                findPreference<EditTextPreference>(Key.SERVER_CONNECTION_RECEIVE_WINDOW)!!.isVisible =
                    false
                findPreference<SwitchPreferenceCompat>(Key.SERVER_DISABLE_MTU_DISCOVERY)?.isVisible =
                    true
                //
                authPayload.title = resources.getString(R.string.password)
            } else {
                authType.isVisible = true
                authPayload.isVisible = true
                obfsTypePref?.isVisible = false
                protocol.isVisible = true
                alpn.isVisible = true
                //
                findPreference<EditTextPreference>(Key.SERVER_STREAM_RECEIVE_WINDOW)!!.isVisible =
                    true
                findPreference<EditTextPreference>(Key.SERVER_CONNECTION_RECEIVE_WINDOW)!!.isVisible =
                    true
                findPreference<SwitchPreferenceCompat>(Key.SERVER_DISABLE_MTU_DISCOVERY)!!.isVisible =
                    true
                //
                authPayload.title = resources.getString(R.string.hysteria_auth_payload)
            }
        }
        findPreference<SimpleMenuPreference>(Key.PROTOCOL_VERSION)!!.setOnPreferenceChangeListener { _, newValue ->
            updateVersion(newValue.toString().toIntOrNull() ?: 1)
            true
        }
        updateVersion(DataStore.protocolVersion)

        findPreference<EditTextPreference>(Key.SERVER_UPLOAD_SPEED)!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        }
        findPreference<EditTextPreference>(Key.SERVER_DOWNLOAD_SPEED)!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        }
        findPreference<EditTextPreference>(Key.SERVER_STREAM_RECEIVE_WINDOW)!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        }
        findPreference<EditTextPreference>(Key.SERVER_CONNECTION_RECEIVE_WINDOW)!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        }

        findPreference<EditTextPreference>(Key.SERVER_PASSWORD)!!.apply {
            summaryProvider = PasswordSummaryProvider
        }
        findPreference<EditTextPreference>(Key.SERVER_OBFS)!!.apply {
            summaryProvider = PasswordSummaryProvider
        }

        findPreference<EditTextPreference>(Key.SERVER_HOP_INTERVAL)!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        }
    }

}
