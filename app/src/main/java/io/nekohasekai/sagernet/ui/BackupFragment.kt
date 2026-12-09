package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.provider.OpenableColumns
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jakewharton.processphoenix.ProcessPhoenix
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.Executable
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import io.nekohasekai.sagernet.databinding.LayoutBackupBinding
import io.nekohasekai.sagernet.databinding.LayoutImportBinding
import io.nekohasekai.sagernet.databinding.LayoutProgressBinding
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.delay
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.util.*
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import androidx.annotation.StringRes
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.ktx.snackbar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.BufferedInputStream
import java.util.zip.ZipInputStream
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.io.BufferedOutputStream
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object WebdavBackupPaths {
    const val DEFAULT_PATH = "OwnBox"
    const val LEGACY_PATH = "Throne"
    const val MAX_BACKUP_BYTES = 20 * 1024 * 1024
    const val MAX_PROPFIND_BYTES = 2 * 1024 * 1024
    const val MAX_ZIP_ENTRIES = 16

    fun normalizeBackupPath(configuredPath: String?): String =
        configuredPath?.trim('/')?.takeIf { it.isNotEmpty() } ?: DEFAULT_PATH

    fun isPrivateOrLoopbackHost(host: String): Boolean {
        val h = host.trim('[', ']').lowercase(Locale.ROOT)
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local")) {
            return true
        }
        val parts = h.split('.')
        if (parts.size == 4) {
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            val c = parts[2].toIntOrNull() ?: return false
            val d = parts[3].toIntOrNull() ?: return false
            if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
        }
        return false
    }

    fun validateServerUrl(rawServer: String, httpsErrorMessage: String = "WebDAV requires HTTPS for non-private servers"): HttpUrl {
        val trimmed = rawServer.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Server URL is empty")
        }
        val httpUrl = trimmed.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid server URL")
        if (httpUrl.username.isNotEmpty() || httpUrl.password.isNotEmpty()) {
            throw IllegalArgumentException("Server URL must not embed credentials")
        }
        when (httpUrl.scheme.lowercase(Locale.ROOT)) {
            "https" -> Unit
            "http" -> {
                if (!isPrivateOrLoopbackHost(httpUrl.host)) {
                    throw IllegalArgumentException(httpsErrorMessage)
                }
            }
            else -> throw IllegalArgumentException("Invalid server URL scheme")
        }
        return httpUrl
    }

    fun buildHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun readBoundedBytes(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("Payload exceeds size limit (${maxBytes / (1024 * 1024)} MB)")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    fun readBackupJsonFromZip(input: java.io.InputStream, maxBytes: Int = MAX_BACKUP_BYTES): String {
        ZipInputStream(BufferedInputStream(input)).use { zis ->
            var entries = 0
            while (entries < MAX_ZIP_ENTRIES) {
                val entry = zis.nextEntry ?: break
                entries++
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                val entryName = entry.name.replace('\\', '/')
                if (entryName.contains("..") || !entryName.endsWith(".json", ignoreCase = true)) {
                    zis.closeEntry()
                    continue
                }
                return readBoundedBytes(zis, maxBytes).toString(Charsets.UTF_8)
            }
        }
        throw IllegalArgumentException("Invalid backup archive: no JSON entry found")
    }

    fun redactForLog(raw: String?, maxLen: Int = 160): String {
        if (raw.isNullOrBlank()) return ""
        return raw.replace(Regex("""(?i)(authorization|password|passwd|secret|token)\s*[:=]\s*\S+"""), "$1=[REDACTED]")
            .replace("\r", " ")
            .replace("\n", " ")
            .take(maxLen)
    }

    fun restoreCandidates(configuredPath: String?): List<String> {
        val primary = normalizeBackupPath(configuredPath)
        return if (primary == DEFAULT_PATH) {
            listOf(DEFAULT_PATH, LEGACY_PATH)
        } else {
            listOf(primary)
        }
    }

    fun buildDirectoryUrl(baseHttpUrl: HttpUrl, path: String): HttpUrl =
        baseHttpUrl.newBuilder().apply {
            path.split('/').filter { it.isNotEmpty() }.forEach { segment ->
                addPathSegment(segment)
            }
        }.build()
}

class BackupFragment : NamedFragment(R.layout.layout_backup) {

    private lateinit var binding: LayoutBackupBinding
    private lateinit var backupData: ByteArray
    private var isWebDAVBackup = false
    private var isBackupInProgress = false
    private var isRestoreInProgress = false
    private var currentJob: kotlinx.coroutines.Job? = null
    private var snackbar: Snackbar? = null
    private var restoreJob: kotlinx.coroutines.Job? = null

    override fun onDestroyView() {
        super.onDestroyView()
        snackbar?.dismiss()
        snackbar = null
        // 如果正在进行恢复操作，取消它
        if (isRestoreInProgress) {
            restoreJob?.cancel()
            restoreJob = null
            isRestoreInProgress = false
            MessageStore.showMessage(requireActivity(), R.string.restore_cancelled)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        currentJob?.cancel()
        currentJob = null
    }

    override fun name0() = app.getString(R.string.backup)

    var content = ""
    private val exportSettings = registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
        if (data != null) {
            runOnDefaultDispatcher {
                try {
                    val resolver = (context ?: MessageStore.getCurrentActivity() ?: SagerNet.application).contentResolver
                    resolver.openOutputStream(data)!!.use { os ->
                        os.write(backupData)
                    }
                    onMainDispatcher {
                        safeSnackbar(R.string.action_export_msg)
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    onMainDispatcher {
                        safeSnackbar(e.readableMessage)
                    }
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val binding = LayoutBackupBinding.bind(view)

        binding.actionExport.setOnClickListener {
            runOnDefaultDispatcher {
                backupData = doBackup(
                    binding.backupConfigurations.isChecked,
                    binding.backupRules.isChecked,
                    binding.backupSettings.isChecked
                )
                onMainDispatcher {
                    startFilesForResult(
                        exportSettings, "OwnBox_backup_${Date().toLocaleString()}.json"
                    )
                }
            }
        }

        binding.actionShare.setOnClickListener {
            runOnDefaultDispatcher {
                backupData = doBackup(
                    binding.backupConfigurations.isChecked,
                    binding.backupRules.isChecked,
                    binding.backupSettings.isChecked
                )
                app.cacheDir.mkdirs()
                val cacheFile = File(
                    app.cacheDir, "OwnBox_backup_${Date().toLocaleString()}.json"
                )
                cacheFile.writeBytes(backupData)
                onMainDispatcher {
                    startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("application/json")
                                .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                .putExtra(
                                    Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                                        app, BuildConfig.APPLICATION_ID + ".cache", cacheFile
                                    )
                                ), app.getString(R.string.abc_shareactionprovider_share_with)
                        )
                    )
                }

            }
        }

        binding.actionImportFile.setOnClickListener {
            startFilesForResult(importFile, "*/*")
        }

        binding.actionImportThroneDesktop.setOnClickListener {
            startFilesForResult(importThroneDesktopFile, "*/*")
        }

        setupWebDAV(binding)
    }

    private fun setupWebDAV(binding: LayoutBackupBinding) {
        binding.webdavSettings.setOnClickListener {
            startActivity(Intent(requireContext(), WebDAVSettingsActivity::class.java))
        }
        
        binding.backupToWebdav.setOnClickListener {
            if (DataStore.webdavServer.isNullOrEmpty()) {
                showMessage(R.string.webdav_server_empty)
                return@setOnClickListener
            }
            backupToWebDAV()
        }
        
        binding.restoreFromWebdav.setOnClickListener {
            if (DataStore.webdavServer.isNullOrEmpty()) {
                showMessage(R.string.webdav_server_empty)
                return@setOnClickListener
            }
            restoreFromWebDAV()
        }
    }

    private fun backupToWebDAV() {
        if (isBackupInProgress) {
            showMessage(R.string.backup_in_progress)
            return
        }
        isBackupInProgress = true
        val activity = requireActivity()
        runOnDefaultDispatcher {
            try {
                isWebDAVBackup = true
                val backupData = doBackup(
                    true,  // 备份配置和分组
                    true,  // 备份路由规则
                    true   // 备份设置
                )
                isWebDAVBackup = false
                
                val client = WebdavBackupPaths.buildHttpClient()

                // 规范化并校验 URL（非内网地址强制 HTTPS）
                val httpsMsg = app.getString(R.string.webdav_https_required)
                val baseHttpUrl = WebdavBackupPaths.validateServerUrl(
                    DataStore.webdavServer ?: "",
                    httpsMsg,
                )
                val path = WebdavBackupPaths.normalizeBackupPath(DataStore.webdavPath)

                // 使用英文格式的时间戳作为文件名，修改后缀为 .zip
                val timestamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val version = BuildConfig.VERSION_NAME
                val fileName = "OwnBox_backup_${version}_$timestamp.zip"

                val dirUrl = WebdavBackupPaths.buildDirectoryUrl(baseHttpUrl, path)

                val fileUrl = dirUrl.newBuilder()
                    .addPathSegment(fileName)
                    .build()

                Logs.d("WebDAV backup - Host: ${baseHttpUrl.host}, file: $fileName")

                // 先检查目录是否存在
                val propfindRequest = Request.Builder()
                    .url(dirUrl)
                    .method("PROPFIND", null)
                    .header("Authorization", Credentials.basic(
                        DataStore.webdavUsername ?: "",
                        DataStore.webdavPassword ?: ""
                    ))
                    .header("Depth", "0")
                    .build()

                var needCreateDir = false
                client.newCall(propfindRequest).execute().use { response ->
                    Logs.d("WebDAV backup - PROPFIND response: ${response.code}")
                    when (response.code) {
                        404 -> needCreateDir = true
                        207 -> needCreateDir = false // 目录存在
                        401 -> throw Exception("Authentication failed")
                        else -> {
                            if (!response.isSuccessful) {
                                val errorPreview = WebdavBackupPaths.redactForLog(
                                    response.body?.byteStream()?.let {
                                        WebdavBackupPaths.readBoundedBytes(it, 8192).toString(Charsets.UTF_8)
                                    }
                                )
                                Logs.e("WebDAV backup - PROPFIND error (${response.code}): $errorPreview")
                                throw Exception("Failed to check directory (${response.code}): ${response.message}")
                            }
                        }
                    }
                }

                // 如果需要，创建目录
                if (needCreateDir) {
                    Logs.d("WebDAV backup - Creating directory")
                    val mkcolRequest = Request.Builder()
                        .url(dirUrl)
                        .method("MKCOL", null)
                        .header("Authorization", Credentials.basic(
                            DataStore.webdavUsername ?: "",
                            DataStore.webdavPassword ?: ""
                        ))
                        .build()

                    client.newCall(mkcolRequest).execute().use { response ->
                        if (!response.isSuccessful) {
                            val errorPreview = WebdavBackupPaths.redactForLog(
                                response.body?.byteStream()?.let {
                                    WebdavBackupPaths.readBoundedBytes(it, 8192).toString(Charsets.UTF_8)
                                }
                            )
                            Logs.e("WebDAV backup - MKCOL error (${response.code}): $errorPreview")
                            throw Exception("Failed to create directory (${response.code}): ${response.message}")
                        }
                    }
                }

                // 上传文件时使用正确的 Content-Type
                val putRequest = Request.Builder()
                    .url(fileUrl)
                    .put(backupData.toRequestBody("application/zip".toMediaType()))
                    .apply {
                        header("Authorization", Credentials.basic(
                            DataStore.webdavUsername ?: "",
                            DataStore.webdavPassword ?: ""
                        ))
                    }
                    .build()

                client.newCall(putRequest).execute().use { response ->
                    if (!response.isSuccessful) {
                        val errorPreview = WebdavBackupPaths.redactForLog(
                            response.body?.byteStream()?.let {
                                WebdavBackupPaths.readBoundedBytes(it, 8192).toString(Charsets.UTF_8)
                            }
                        )
                        Logs.e("WebDAV backup - PUT error (${response.code}): $errorPreview")
                        throw Exception("Upload failed (${response.code}): ${response.message}")
                    }
                    Logs.d("WebDAV backup - Upload successful")
                }

                onMainDispatcher {
                    MessageStore.showMessage(activity, R.string.webdav_backup_success)
                }
            } catch (e: Exception) {
                isWebDAVBackup = false  // 确保发生异常时也重置标志
                Logs.w(e)

                val errorMessage = try {
                    if (isAdded) {
                        getString(R.string.webdav_backup_failed, e.message ?: "")
                    } else {
                        app.getString(R.string.webdav_backup_failed, e.message ?: "")
                    }
                } catch (ex: Exception) {
                    "WebDAV backup failed: ${e.message ?: ""}"
                }
                
                onMainDispatcher {
                    MessageStore.showMessage(activity, errorMessage)
                }
            } finally {
                isBackupInProgress = false
            }
        }
    }

    private fun restoreFromWebDAV() {
        if (isRestoreInProgress) {
            showMessage(R.string.restore_in_progress)
            return
        }
        isRestoreInProgress = true
        val activity = requireActivity()
        restoreJob = runOnDefaultDispatcher {
            try {
                val client = WebdavBackupPaths.buildHttpClient()
                val httpsMsg = app.getString(R.string.webdav_https_required)
                val baseHttpUrl = WebdavBackupPaths.validateServerUrl(
                    DataStore.webdavServer ?: "",
                    httpsMsg,
                )
                val candidatePaths = WebdavBackupPaths.restoreCandidates(DataStore.webdavPath)

                val patterns = listOf(
                    """<D:href>[^<]*?(?:OwnBox|ownbox|throne)_backup_[^</\\]*?\d{8}_\d{6}\.(json|zip)</D:href>""".toRegex(RegexOption.IGNORE_CASE),
                    """<d:href>[^<]*?(?:OwnBox|ownbox|throne)_backup_[^</\\]*?\d{8}_\d{6}\.(json|zip)</d:href>""".toRegex(RegexOption.IGNORE_CASE),
                    """<href>[^<]*?(?:OwnBox|ownbox|throne)_backup_[^</\\]*?\d{8}_\d{6}\.(json|zip)</href>""".toRegex(RegexOption.IGNORE_CASE)
                )

                var resolvedDirUrl: HttpUrl? = null
                var latestBackup: String? = null
                var anyDirectoryExisted = false
                var lastNotFoundMessage: String? = null

                for ((index, path) in candidatePaths.withIndex()) {
                    val hasFallback = index < candidatePaths.lastIndex
                    val candidateDirUrl = WebdavBackupPaths.buildDirectoryUrl(baseHttpUrl, path)
                    Logs.d("WebDAV restore - Checking path: $path on ${baseHttpUrl.host}")

                    val propfindRequest = Request.Builder()
                        .url(candidateDirUrl)
                        .method("PROPFIND", null)
                        .header("Authorization", Credentials.basic(
                            DataStore.webdavUsername ?: "",
                            DataStore.webdavPassword ?: ""
                        ))
                        .header("Depth", "1")
                        .build()

                    val foundInDir = client.newCall(propfindRequest).execute().use { response ->
                        if (response.code == 404) {
                            lastNotFoundMessage = response.message
                            if (hasFallback || anyDirectoryExisted) {
                                Logs.d("WebDAV restore - Directory '$path' returned 404, skipping")
                                return@use null
                            }
                            throw Exception("Failed to list directory: ${response.message}")
                        }
                        if (!response.isSuccessful && response.code != 207) {
                            Logs.e("WebDAV restore - PROPFIND failed: HTTP ${response.code}")
                            throw Exception("Failed to list directory (${response.code}): ${response.message}")
                        }
                        anyDirectoryExisted = true

                        val body = response.body ?: throw Exception("Empty response")
                        val responseBody = body.byteStream().use {
                            WebdavBackupPaths.readBoundedBytes(it, WebdavBackupPaths.MAX_PROPFIND_BYTES)
                                .toString(Charsets.UTF_8)
                        }

                        val backupFiles = mutableListOf<String>()
                        for (pattern in patterns) {
                            pattern.findAll(responseBody).forEach { match ->
                                val href = match.value
                                val fileName = """(?:OwnBox|ownbox|throne)_backup_[^</\\]*?\d{8}_\d{6}\.(json|zip)""".toRegex(RegexOption.IGNORE_CASE)
                                    .find(href)?.value
                                if (fileName != null && !fileName.contains("..")) {
                                    backupFiles.add(fileName)
                                }
                            }
                            if (backupFiles.isNotEmpty()) break
                        }

                        Logs.d("WebDAV restore - Found ${backupFiles.size} backup files in '$path'")
                        backupFiles.maxByOrNull { fileName ->
                            """(\d{8}_\d{6})""".toRegex().find(fileName)?.value ?: ""
                        }
                    }

                    if (foundInDir != null) {
                        resolvedDirUrl = candidateDirUrl
                        latestBackup = foundInDir
                        break
                    } else if (hasFallback) {
                        Logs.d("WebDAV restore - No backup found in '$path', trying fallback path")
                    }
                }

                if (resolvedDirUrl == null || latestBackup == null) {
                    if (!anyDirectoryExisted && lastNotFoundMessage != null) {
                        throw Exception("Failed to list directory: $lastNotFoundMessage")
                    }
                    throw Exception("No backup found")
                }

                // 下载最新的备份文件
                val fileUrl = resolvedDirUrl.newBuilder()
                    .addPathSegment(latestBackup)
                    .build()
                Logs.d("WebDAV restore - Downloading backup: $latestBackup")

                val getRequest = Request.Builder()
                    .url(fileUrl)
                    .get()
                    .header("Authorization", Credentials.basic(
                        DataStore.webdavUsername ?: "",
                        DataStore.webdavPassword ?: ""
                    ))
                    .build()

                val content = client.newCall(getRequest).execute().use { response ->
                    if (!response.isSuccessful) {
                        Logs.e("WebDAV restore - GET error: HTTP ${response.code}")
                        throw Exception("Download failed (${response.code}): ${response.message}")
                    }
                    val body = response.body ?: throw Exception("Empty backup file")
                    if (body.contentLength() > WebdavBackupPaths.MAX_BACKUP_BYTES) {
                        throw IllegalArgumentException("Backup file exceeds maximum allowed size")
                    }
                    body.byteStream().use {
                        WebdavBackupPaths.readBoundedBytes(it, WebdavBackupPaths.MAX_BACKUP_BYTES)
                    }
                }

                Logs.d("WebDAV restore - Downloaded backup file, size: ${content.size}")

                // 根据文件类型处理内容
                val backupContent = if (latestBackup.endsWith(".zip", ignoreCase = true)) {
                    WebdavBackupPaths.readBackupJsonFromZip(content.inputStream())
                } else {
                    content.toString(Charsets.UTF_8)
                }

                // 解析并导入备份数据
                val json = JSONObject(backupContent)
                onMainDispatcher {
                    // 如果 Fragment 已经被销毁，取消恢复操作
                    if (!isAdded) {
                        MessageStore.showMessage(activity, R.string.restore_cancelled)
                        return@onMainDispatcher
                    }

                    val import = LayoutImportBinding.inflate(layoutInflater)
                    if (io.nekohasekai.sagernet.utils.BackupCodec.resolveProfilesKey(json) == null) {
                        import.backupConfigurations.isVisible = false
                    }
                    if (!json.has("rules")) {
                        import.backupRules.isVisible = false
                    }
                    if (!json.has("settings")) {
                        import.backupSettings.isVisible = false
                    }

                    MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_import)
                        .setView(import.root)
                        .setPositiveButton(R.string.backup_import) { _, _ ->
                            SagerNet.stopService()

                            val binding = LayoutProgressBinding.inflate(layoutInflater)
                            binding.content.text = getString(R.string.backup_importing)
                            val dialog = AlertDialog.Builder(requireContext())
                                .setView(binding.root)
                                .setCancelable(false)
                                .show()
                            runOnDefaultDispatcher {
                                runCatching {
                                    // 再次检查是否已被取消
                                    if (!isAdded) {
                                        MessageStore.showMessage(activity, R.string.restore_cancelled)
                                        return@runOnDefaultDispatcher
                                    }
                                    finishImport(
                                        json,
                                        import.backupConfigurations.isChecked,
                                        import.backupRules.isChecked,
                                        import.backupSettings.isChecked
                                    )
                                    ProcessPhoenix.triggerRebirth(
                                        activity, Intent(activity, MainActivity::class.java)
                                    )
                                }.onFailure {
                                    Logs.w(it)
                                    onMainDispatcher {
                                        MessageStore.showMessage(activity, it.readableMessage)
                                    }
                                }

                                onMainDispatcher {
                                    dialog.dismiss()
                                }
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher {
                    MessageStore.showMessage(activity, e.readableMessage)
                }
            } finally {
                isRestoreInProgress = false
            }
        }
    }

    fun Parcelable.toBase64Str(): String {
        val parcel = Parcel.obtain()
        writeToParcel(parcel, 0)
        try {
            return Util.b64EncodeUrlSafe(parcel.marshall())
        } finally {
            parcel.recycle()
        }
    }

    private fun doBackup(
        profile: Boolean,
        rule: Boolean,
        setting: Boolean
    ): ByteArray {
        val out = JSONObject().apply {
            put("version", 1)
            if (profile) {
                put("profiles", JSONArray().apply {
                    SagerDatabase.proxyDao.getAll().forEach {
                        put(it.toBase64Str())
                    }
                })

                put("groups", JSONArray().apply {
                    SagerDatabase.groupDao.allGroups().forEach {
                        put(it.toBase64Str())
                    }
                })
            }
            if (rule) {
                put("rules", JSONArray().apply {
                    SagerDatabase.rulesDao.allRules().forEach {
                        put(io.nekohasekai.sagernet.utils.BackupCodec.ruleToJson(it))
                    }
                })
            }
            if (setting) {
                put("settings", JSONArray().apply {
                    io.nekohasekai.sagernet.utils.BackupCodec.exportSettingsWithDefaults(
                        io.nekohasekai.sagernet.utils.BackupCodec.filterExportableSettings(
                            PublicDatabase.kvPairDao.all()
                        )
                    ).forEach {
                        put(it.toBase64Str())
                    }
                })
            }
        }

        val jsonContent = out.toStringPretty()
        return if (isWebDAVBackup) {
            ByteArrayOutputStream().use { bos ->
                ZipOutputStream(bos).use { zos ->
                    zos.setLevel(Deflater.BEST_COMPRESSION)
                    
                    val entry = ZipEntry("OwnBox_backup.json").apply {
                        method = ZipEntry.DEFLATED
                    }
                    
                    // 写入数据
                    zos.putNextEntry(entry)
                    val bytes = jsonContent.toByteArray(Charsets.UTF_8)
                    zos.write(bytes)
                    zos.closeEntry()
                    
                    // 确保所有数据都被写入和压缩
                    zos.finish()
                }
                bos.toByteArray()
            }
        } else {
            // 本地导出和分享功能使用 JSON 格式
            jsonContent.toByteArray()
        }
    }

    val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
        if (file != null) {
            runOnDefaultDispatcher {
                startImport(file)
            }
        }
    }

    private val importThroneDesktopFile =
        registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
            if (file != null) {
                runOnDefaultDispatcher {
                    startImportThroneDesktop(file)
                }
            }
        }

    private suspend fun startImportThroneDesktop(file: Uri) {
        val activity = requireActivity()
        val fileName = requireContext().contentResolver.query(file, null, null, null, null)
            ?.use { cursor ->
                cursor.moveToFirst()
                cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME).let(cursor::getString)
            }
            ?.takeIf { it.isNotBlank() } ?: file.pathSegments.last()
            .substringAfterLast('/')
            .substringAfter(':')

        if (!fileName.endsWith(".thrbackup", ignoreCase = true)) {
            onMainDispatcher {
                val res = (context ?: SagerNet.application).resources
                safeSnackbar(res.getString(R.string.backup_not_throne_desktop, fileName))
            }
            return
        }

        try {
            val bytes = requireContext().contentResolver.openInputStream(file)!!.use {
                WebdavBackupPaths.readBoundedBytes(it, WebdavBackupPaths.MAX_BACKUP_BYTES)
            }
            val parsed = ThroneDesktopBackupImporter.parse(bytes, app.cacheDir)
            onMainDispatcher {
                if (!isAdded) {
                    parsed.dbFile.delete()
                    return@onMainDispatcher
                }
                val import = LayoutImportBinding.inflate(layoutInflater)
                // reuse import checkboxes; hide unavailable parts
                if (!parsed.hasProfiles) import.backupConfigurations.isVisible = false
                if (!parsed.hasRoutes) import.backupRules.isVisible = false
                if (!parsed.hasSettings) import.backupSettings.isVisible = false

                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.action_import_throne_desktop)
                    .setMessage(R.string.backup_import_throne_desktop_summary)
                    .setView(import.root)
                    .setPositiveButton(R.string.backup_import) { _, _ ->
                        SagerNet.stopService()
                        val progress = LayoutProgressBinding.inflate(layoutInflater)
                        progress.content.text = getString(R.string.backup_importing)
                        val dialog = AlertDialog.Builder(requireContext())
                            .setView(progress.root)
                            .setCancelable(false)
                            .show()
                        runOnDefaultDispatcher {
                            runCatching {
                                ThroneDesktopBackupImporter.import(
                                    parsed,
                                    import.backupConfigurations.isChecked && parsed.hasProfiles,
                                    import.backupRules.isChecked && parsed.hasRoutes,
                                    import.backupSettings.isChecked && parsed.hasSettings,
                                )
                                triggerFullRestart(requireContext())
                            }.onFailure {
                                Logs.w(it)
                                parsed.dbFile.delete()
                                onMainDispatcher {
                                    dialog.dismiss()
                                    MessageStore.showMessage(activity, it.readableMessage)
                                }
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel) { _, _ ->
                        parsed.dbFile.delete()
                    }
                    .setOnCancelListener {
                        parsed.dbFile.delete()
                    }
                    .show()
            }
        } catch (e: Exception) {
            Logs.w(e)
            onMainDispatcher {
                MessageStore.showMessage(activity, e.readableMessage)
            }
        }
    }

    suspend fun startImport(file: Uri) {
        val activity = requireActivity()
        val fileName = requireContext().contentResolver.query(file, null, null, null, null)
            ?.use { cursor ->
                cursor.moveToFirst()
                cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME).let(cursor::getString)
            }
            ?.takeIf { it.isNotBlank() } ?: file.pathSegments.last()
            .substringAfterLast('/')
            .substringAfter(':')

        if (!fileName.endsWith(".json") && !fileName.endsWith(".zip")) {
            onMainDispatcher {
                val res = (context ?: SagerNet.application).resources
                safeSnackbar(res.getString(R.string.backup_not_file, fileName))
            }
            return
        }

        try {
            val content = requireContext().contentResolver.openInputStream(file)!!.use { input ->
                if (fileName.endsWith(".zip", ignoreCase = true)) {
                    WebdavBackupPaths.readBackupJsonFromZip(input)
                } else {
                    WebdavBackupPaths.readBoundedBytes(input, WebdavBackupPaths.MAX_BACKUP_BYTES)
                        .toString(Charsets.UTF_8)
                }
            }

            val json = JSONObject(content)
            onMainDispatcher {
                val import = LayoutImportBinding.inflate(layoutInflater)
                if (io.nekohasekai.sagernet.utils.BackupCodec.resolveProfilesKey(json) == null) {
                    import.backupConfigurations.isVisible = false
                }
                if (!json.has("rules")) {
                    import.backupRules.isVisible = false
                }
                if (!json.has("settings")) {
                    import.backupSettings.isVisible = false
                }
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_import)
                    .setView(import.root)
                    .setPositiveButton(R.string.backup_import) { _, _ ->
                        SagerNet.stopService()

                        val binding = LayoutProgressBinding.inflate(layoutInflater)
                        binding.content.text = getString(R.string.backup_importing)
                        val dialog = AlertDialog.Builder(requireContext())
                            .setView(binding.root)
                            .setCancelable(false)
                            .show()
                        runOnDefaultDispatcher {
                            runCatching {
                                finishImport(
                                    json,
                                    import.backupConfigurations.isChecked,
                                    import.backupRules.isChecked,
                                    import.backupSettings.isChecked
                                )
                                triggerFullRestart(requireContext())
                            }.onFailure {
                                Logs.w(it)
                                onMainDispatcher {
                                    dialog.dismiss()
                                    MessageStore.showMessage(activity, it.readableMessage)
                                }
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        } catch (e: Exception) {
            Logs.w(e)
            onMainDispatcher {
                MessageStore.showMessage(activity, e.readableMessage)
            }
        }
    }

    fun finishImport(
        content: JSONObject, profile: Boolean, rule: Boolean, setting: Boolean
    ) {
        val profileKey = io.nekohasekai.sagernet.utils.BackupCodec.resolveProfilesKey(content)
        val decodedProfiles = if (profile && profileKey != null) {
            val jsonProfiles = content.getJSONArray(profileKey)
            ArrayList<ProxyEntity>(jsonProfiles.length()).apply {
                for (i in 0 until jsonProfiles.length()) {
                    val data = Util.b64Decode(jsonProfiles.getString(i))
                    val parcel = Parcel.obtain()
                    try {
                        parcel.unmarshall(data, 0, data.size)
                        parcel.setDataPosition(0)
                        add(ProxyEntity.CREATOR.createFromParcel(parcel))
                    } finally {
                        parcel.recycle()
                    }
                }
            }
        } else null

        val decodedGroups = if (profile && profileKey != null) {
            val jsonGroups = content.getJSONArray("groups")
            ArrayList<ProxyGroup>(jsonGroups.length()).apply {
                for (i in 0 until jsonGroups.length()) {
                    val data = Util.b64Decode(jsonGroups.getString(i))
                    val parcel = Parcel.obtain()
                    try {
                        parcel.unmarshall(data, 0, data.size)
                        parcel.setDataPosition(0)
                        add(ProxyGroup.CREATOR.createFromParcel(parcel))
                    } finally {
                        parcel.recycle()
                    }
                }
            }
        } else null

        val decodedRules = if (rule && content.has("rules")) {
            val jsonRules = content.getJSONArray("rules")
            io.nekohasekai.sagernet.utils.BackupCodec.decodeRules(jsonRules) { b64 ->
                val data = Util.b64Decode(b64)
                val parcel = Parcel.obtain()
                try {
                    parcel.unmarshall(data, 0, data.size)
                    parcel.setDataPosition(0)
                    ParcelizeBridge.createRule(parcel)
                } finally {
                    parcel.recycle()
                }
            }
        } else null

        val decodedSettings = if (setting && content.has("settings")) {
            val jsonSettings = content.getJSONArray("settings")
            ArrayList<KeyValuePair>(jsonSettings.length()).apply {
                for (i in 0 until jsonSettings.length()) {
                    val data = Util.b64Decode(jsonSettings.getString(i))
                    val parcel = Parcel.obtain()
                    try {
                        parcel.unmarshall(data, 0, data.size)
                        parcel.setDataPosition(0)
                        add(KeyValuePair.CREATOR.createFromParcel(parcel))
                    } finally {
                        parcel.recycle()
                    }
                }
            }
        } else null

        if (decodedProfiles != null && decodedGroups != null || decodedRules != null) {
            SagerDatabase.instance.runInTransaction {
                if (decodedProfiles != null && decodedGroups != null) {
                    SagerDatabase.proxyDao.reset()
                    SagerDatabase.proxyDao.insert(decodedProfiles)
                    SagerDatabase.groupDao.reset()
                    SagerDatabase.groupDao.insert(decodedGroups)
                }
                if (decodedRules != null) {
                    SagerDatabase.rulesDao.reset()
                    SagerDatabase.rulesDao.insert(decodedRules)
                }
            }
        }
        if (decodedSettings != null) {
            PublicDatabase.instance.runInTransaction {
                PublicDatabase.kvPairDao.reset()
                PublicDatabase.kvPairDao.insert(decodedSettings)
            }
        }
    }

    private fun showMessage(message: String) {
        MessageStore.showMessage(message)
    }

    private fun showMessage(@StringRes resId: Int) {
        MessageStore.showMessage(requireActivity(), resId)
    }

    private fun showMessage(@StringRes resId: Int, vararg args: Any) {
        MessageStore.showMessage(requireActivity(), resId, *args)
    }

}
