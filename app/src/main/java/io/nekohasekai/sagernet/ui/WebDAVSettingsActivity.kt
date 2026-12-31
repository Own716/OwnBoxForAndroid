package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.settings.enableMultiLineTitles

import android.os.Bundle
import android.view.MenuItem
import android.text.InputType
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceDataStore
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.snackbar
import kotlinx.coroutines.launch
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URL
import com.google.android.material.snackbar.Snackbar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class WebDAVSettingsActivity : ThemedActivity() {
    
    private lateinit var toolbar: Toolbar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        setContentView(R.layout.layout_webdav_settings)
        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.webdav_settings)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }
        
        supportFragmentManager.beginTransaction()
            .replace(R.id.settings, WebDAVSettingsFragment())
            .commit()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    class WebDAVSettingsFragment : PreferenceFragmentCompat(), PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {
        private var lastClickTime = 0L
        private val DEBOUNCE_TIME = 1000L  // 1秒内不允许重复点击
        private var isFragmentAlive = true

        private fun isClickAllowed(): Boolean {
            val currentTime = System.currentTimeMillis()
            val isAllowed = currentTime - lastClickTime > DEBOUNCE_TIME
            if (isAllowed) {
                lastClickTime = currentTime
            }
            return isAllowed
        }

        override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            setDivider(null)
            setDividerHeight(0)
            moe.matsuri.nb4a.ui.TelegramGroupedPreferenceDecoration.applyTo(listView)
        }

        override fun onDestroy() {
            isFragmentAlive = false
            super.onDestroy()
        }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.preferenceDataStore = DataStore.configurationStore
            addPreferencesFromResource(R.xml.webdav_preferences)
            
            findPreference<EditTextPreference>("webdavServer")?.apply {
                setOnBindEditTextListener { editText ->
                    editText.setSingleLine()
                    editText.setSelection(editText.text.length)
                }
                setOnPreferenceChangeListener { _, newValue ->
                    val raw = (newValue as? String)?.trim().orEmpty()
                    if (raw.isEmpty()) return@setOnPreferenceChangeListener true
                    try {
                        WebdavBackupPaths.validateServerUrl(raw, getString(R.string.webdav_https_required))
                        true
                    } catch (e: Exception) {
                        Snackbar.make(
                            requireView(),
                            e.message ?: getString(R.string.webdav_https_required),
                            Snackbar.LENGTH_LONG
                        ).show()
                        false
                    }
                }
                summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
            }
            
            findPreference<EditTextPreference>("webdavUsername")?.apply {
                setOnBindEditTextListener { editText ->
                    editText.setSingleLine()
                    editText.setSelection(editText.text.length)
                }
                summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
            }
            
            findPreference<EditTextPreference>("webdavPassword")?.apply {
                setOnBindEditTextListener { editText ->
                    editText.setSingleLine()
                    editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    editText.setSelection(editText.text.length)
                }
                // 使用与其他密码字段一致的隐藏摘要样式
                summaryProvider = GroupSettingsActivity.PasswordSummaryProvider
            }
            
            findPreference<EditTextPreference>("webdavPath")?.apply {
                setOnBindEditTextListener { editText ->
                    editText.setSingleLine()
                    editText.setSelection(editText.text.length)
                }
                summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
            }
            
            findPreference<Preference>("webdavTest")?.setOnPreferenceClickListener {
                if (isClickAllowed()) {
                    testWebDAV()
                } else {
                    Snackbar.make(requireView(), getString(R.string.msg_try_later), Snackbar.LENGTH_SHORT).show()
                }
                true
            }
            preferenceScreen?.enableMultiLineTitles()
        }

        private fun testWebDAV() {
            val appContext = requireContext().applicationContext
            runOnDefaultDispatcher {
                try {
                    val server = DataStore.webdavServer ?: ""
                    if (server.isBlank()) {
                        throw Exception(getString(R.string.webdav_server_empty))
                    }

                    val baseHttpUrl = WebdavBackupPaths.validateServerUrl(
                        server,
                        getString(R.string.webdav_https_required),
                    )
                    val client = WebdavBackupPaths.buildHttpClient { appContext.getString(R.string.webdav_redirect_error, it) }

                    // 首先测试连接和认证
                    val authRequest = Request.Builder()
                        .url(baseHttpUrl)
                        .method("PROPFIND", null)
                        .apply {
                            val credentials = Credentials.basic(
                                DataStore.webdavUsername ?: "",
                                DataStore.webdavPassword ?: ""
                            )
                            header("Authorization", credentials)
                            header("Depth", "0")
                        }
                        .build()

                    client.newCall(authRequest).execute().use { response ->
                        when (response.code) {
                            401 -> throw Exception(getString(R.string.webdav_auth_error))
                            403 -> throw Exception(getString(R.string.webdav_permission_denied))
                            404 -> throw Exception(getString(R.string.webdav_server_not_found))
                            in 500..599 -> throw Exception(getString(R.string.webdav_server_error))
                        }

                        if (!response.isSuccessful) {
                            throw Exception(getString(R.string.webdav_connect_failed, response.code))
                        }
                    }

                    // 如果认证成功，再测试目录操作
                    val path = (DataStore.webdavPath ?: "").trim('/')
                    if (path.isNotBlank()) {
                        val dirUrl = WebdavBackupPaths.buildDirectoryUrl(baseHttpUrl, path)

                        val dirRequest = Request.Builder()
                            .url(dirUrl)
                            .method("MKCOL", null)
                            .apply {
                                val credentials = Credentials.basic(
                                    DataStore.webdavUsername ?: "",
                                    DataStore.webdavPassword ?: ""
                                )
                                header("Authorization", credentials)
                            }
                            .build()

                        client.newCall(dirRequest).execute().use { dirResponse ->
                            if (!dirResponse.isSuccessful && dirResponse.code != 405) {  // 405 表示目录已存在
                                throw Exception(getString(R.string.webdav_create_dir_failed))
                            }
                        }
                    }

                    onMainDispatcher {
                        if (!isFragmentAlive) return@onMainDispatcher
                        Snackbar.make(
                            requireView(),
                            getString(R.string.webdav_test_success),
                            Snackbar.LENGTH_SHORT
                        ).show()
                    }
                } catch (e: Exception) {
                    onMainDispatcher {
                        if (!isFragmentAlive) return@onMainDispatcher
                        Snackbar.make(
                            requireView(),
                            getString(R.string.webdav_test_failed, e.message),
                            Snackbar.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        override fun onPreferenceStartFragment(caller: PreferenceFragmentCompat, pref: Preference): Boolean {
            return false
        }
    }
}
