package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutToolboxAgeBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import libcore.Libcore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class AgeToolActivity : ThemedActivity() {

    private lateinit var binding: LayoutToolboxAgeBinding
    private var encryptMode = true
    private var usePassphrase = false
    private var fileMode = false
    private var selectedInputUri: Uri? = null
    private var selectedInputName: String = "file"
    private var pendingOutputFile: File? = null
    private var outputText: String = ""
    private var copyMenuItem: MenuItem? = null

    private val openFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedInputUri = uri
            selectedInputName = resolveDisplayName(uri)
            binding.ageSelectedFileText.text = selectedInputName
        }
    }

    private val saveFileLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { outUri ->
        val src = pendingOutputFile
        if (outUri == null || src == null || !src.exists()) {
            pendingOutputFile?.delete()
            pendingOutputFile = null
            return@registerForActivityResult
        }
        runOnDefaultDispatcher {
            val ok = runCatching {
                contentResolver.openOutputStream(outUri)?.use { out ->
                    src.inputStream().use { inp -> inp.copyTo(out) }
                }
                true
            }.getOrDefault(false)
            src.delete()
            pendingOutputFile = null
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                if (ok) {
                    showBadge(getString(R.string.toolbox_completed), true)
                    binding.ageOutputText.setTextColor(getColorAttr(android.R.attr.textColorPrimary))
                    binding.ageOutputText.text = getString(R.string.toolbox_age_file_saved, selectedInputName)
                } else {
                    showBadge(getString(R.string.error_title), false)
                    binding.ageOutputText.text = getString(R.string.toolbox_error_network)
                }
                binding.ageExecuteBtn.isEnabled = true
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxAgeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_age_tool)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomBar) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        setupVisualStyles()
        setupTabs()
        setupActions()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_toolbox_copy, menu)
        copyMenuItem = menu.findItem(R.id.action_copy_report)
        copyMenuItem?.isVisible = outputText.isNotEmpty()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_copy_report && outputText.isNotEmpty()) {
            copyToClipboard("AgeResult", outputText)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupVisualStyles() {
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        binding.ageOpTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.ageAuthTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.ageTargetTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.agePickFileRow.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(textPrimary, 12),
            dp2px(12).toFloat(),
        )
    }

    private fun setupTabs() {
        val opTabs = listOf(binding.tabAgeEncrypt, binding.tabAgeDecrypt)
        fun selectOp(idx: Int) {
            encryptMode = (idx == 0)
            ToolboxUiHelper.styleSegmentedGroup(opTabs, idx, this)
            binding.ageKeyInput.setHint(
                if (encryptMode) R.string.toolbox_age_key_encrypt_hint else R.string.toolbox_age_key_decrypt_hint,
            )
            binding.ageExecuteBtn.setText(
                if (encryptMode) R.string.toolbox_age_encrypt_cta else R.string.toolbox_age_decrypt_cta,
            )
        }
        opTabs[0].setOnClickListener { selectOp(0) }
        opTabs[1].setOnClickListener { selectOp(1) }
        selectOp(0)

        val authTabs = listOf(binding.tabAuthKey, binding.tabAuthPass)
        fun selectAuth(idx: Int) {
            usePassphrase = (idx == 1)
            ToolboxUiHelper.styleSegmentedGroup(authTabs, idx, this)
            binding.ageKeyPanel.isVisible = !usePassphrase
            binding.agePassPanel.isVisible = usePassphrase
        }
        authTabs[0].setOnClickListener { selectAuth(0) }
        authTabs[1].setOnClickListener { selectAuth(1) }
        selectAuth(0)

        val targetTabs = listOf(binding.tabTargetText, binding.tabTargetFile)
        fun selectTarget(idx: Int) {
            fileMode = (idx == 1)
            ToolboxUiHelper.styleSegmentedGroup(targetTabs, idx, this)
            binding.ageTextInputPanel.isVisible = !fileMode
            binding.ageFileInputPanel.isVisible = fileMode
        }
        targetTabs[0].setOnClickListener { selectTarget(0) }
        targetTabs[1].setOnClickListener { selectTarget(1) }
        selectTarget(0)
    }

    private fun setupActions() {
        binding.ageKeygenBtn.setOnClickListener { generateKeyPair() }
        binding.ageKeyPasteBtn.setOnClickListener {
            pasteFromClipboard()?.let { binding.ageKeyInput.setText(it) }
        }
        binding.ageKeyClearBtn.setOnClickListener { binding.ageKeyInput.setText("") }

        binding.ageTextPasteBtn.setOnClickListener {
            pasteFromClipboard()?.let { binding.ageTextInput.setText(it) }
        }
        binding.ageTextClearBtn.setOnClickListener { binding.ageTextInput.setText("") }

        binding.agePickFileRow.setOnClickListener {
            openFileLauncher.launch(arrayOf("*/*"))
        }

        binding.ageExecuteBtn.setOnClickListener {
            if (fileMode) executeFileCrypt() else executeTextCrypt()
        }
    }

    private fun generateKeyPair() {
        runOnDefaultDispatcher {
            val kp = ToolboxModels.parseAgeKeyPair(Libcore.ageGenerateKey())
            onMainDispatcher {
                if (isFinishing || isDestroyed || kp == null || kp.error.isNotBlank()) {
                    Toast.makeText(this@AgeToolActivity, R.string.toolbox_error_network, Toast.LENGTH_SHORT).show()
                    return@onMainDispatcher
                }
                val msg = "${getString(R.string.toolbox_age_public_label)}:\n${kp.publicKey}\n\n${getString(R.string.toolbox_age_secret_label)}:\n${kp.secretKey}"
                MaterialAlertDialogBuilder(this@AgeToolActivity)
                    .setTitle(R.string.toolbox_age_keygen_title)
                    .setMessage(msg)
                    .setPositiveButton(R.string.toolbox_age_fill_key) { _, _ ->
                        binding.ageKeyInput.setText(if (encryptMode) kp.publicKey else kp.secretKey)
                    }
                    .setNeutralButton(R.string.toolbox_age_copy_secret) { _, _ ->
                        copyToClipboard("AgeSecret", kp.secretKey)
                    }
                    .setNegativeButton(R.string.toolbox_age_copy_public) { _, _ ->
                        copyToClipboard("AgePublic", kp.publicKey)
                    }
                    .show()
            }
        }
    }

    private fun buildKeysJson(): Pair<JSONArray, String> {
        val arr = JSONArray()
        var pass = ""
        if (usePassphrase) {
            pass = binding.agePassInput.text?.toString().orEmpty()
        } else {
            val raw = binding.ageKeyInput.text?.toString().orEmpty()
            raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
        }
        return arr to pass
    }

    private fun executeTextCrypt() {
        val text = binding.ageTextInput.text?.toString().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, R.string.toolbox_age_empty_input_toast, Toast.LENGTH_SHORT).show()
            return
        }
        val (keys, pass) = buildKeysJson()
        if (keys.length() == 0 && pass.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_age_missing_key_toast, Toast.LENGTH_SHORT).show()
            return
        }

        binding.ageExecuteBtn.isEnabled = false
        val paramsJson = JSONObject().apply {
            put("mode", if (encryptMode) "encrypt" else "decrypt")
            put("data", text)
            put("keys", keys)
            put("passphrase", pass)
            put("armor", true)
        }.toString()

        runOnDefaultDispatcher {
            val res = ToolboxModels.parseAgeCryptResult(Libcore.ageCrypt(paramsJson))
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                binding.ageExecuteBtn.isEnabled = true
                if (res == null || res.error.isNotBlank()) {
                    outputText = ""
                    copyMenuItem?.isVisible = false
                    showBadge(getString(R.string.error_title), false)
                    binding.ageOutputText.setTextColor(Color.parseColor("#D93025"))
                    binding.ageOutputText.text = res?.error ?: getString(R.string.toolbox_error_network)
                } else {
                    outputText = res.data
                    copyMenuItem?.isVisible = outputText.isNotEmpty()
                    showBadge(getString(R.string.toolbox_completed), true)
                    binding.ageOutputText.setTextColor(getColorAttr(android.R.attr.textColorPrimary))
                    binding.ageOutputText.text = outputText
                }
            }
        }
    }

    private fun executeFileCrypt() {
        val uri = selectedInputUri
        if (uri == null) {
            Toast.makeText(this, R.string.toolbox_age_pick_file_hint, Toast.LENGTH_SHORT).show()
            return
        }
        val (keys, pass) = buildKeysJson()
        if (keys.length() == 0 && pass.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_age_missing_key_toast, Toast.LENGTH_SHORT).show()
            return
        }

        binding.ageExecuteBtn.isEnabled = false
        runOnDefaultDispatcher {
            val inTmp = File(cacheDir, "age_in_${System.currentTimeMillis()}")
            val outTmp = File(cacheDir, "age_out_${System.currentTimeMillis()}")
            val errMsg = try {
                contentResolver.openInputStream(uri)?.use { inp ->
                    inTmp.outputStream().use { out -> inp.copyTo(out) }
                } ?: return@runOnDefaultDispatcher onErrorCleanup(inTmp, outTmp, "无法读取所选文件")

                val paramsJson = JSONObject().apply {
                    put("mode", if (encryptMode) "encrypt" else "decrypt")
                    put("inputPath", inTmp.absolutePath)
                    put("outputPath", outTmp.absolutePath)
                    put("keys", keys)
                    put("passphrase", pass)
                    put("armor", false)
                }.toString()
                val res = ToolboxModels.parseAgeFileCryptResult(Libcore.ageCryptFile(paramsJson))
                if (res != null && res.error.isBlank() && outTmp.exists()) null
                else res?.error ?: "处理失败"
            } catch (e: Exception) {
                e.message ?: "处理失败"
            } finally {
                inTmp.delete()
            }

            onMainDispatcher {
                if (isFinishing || isDestroyed) {
                    outTmp.delete()
                    return@onMainDispatcher
                }
                if (errMsg != null) {
                    outTmp.delete()
                    binding.ageExecuteBtn.isEnabled = true
                    showBadge(getString(R.string.error_title), false)
                    binding.ageOutputText.setTextColor(Color.parseColor("#D93025"))
                    binding.ageOutputText.text = errMsg
                } else {
                    pendingOutputFile?.delete()
                    pendingOutputFile = outTmp
                    val suggestName = if (encryptMode) {
                        "${selectedInputName}.age"
                    } else if (selectedInputName.endsWith(".age", ignoreCase = true) && selectedInputName.length > 4) {
                        selectedInputName.dropLast(4)
                    } else {
                        "decrypted_$selectedInputName"
                    }
                    saveFileLauncher.launch(suggestName)
                }
            }
        }
    }

    private suspend fun onErrorCleanup(inTmp: File, outTmp: File, msg: String) {
        inTmp.delete()
        outTmp.delete()
        onMainDispatcher {
            if (!isFinishing && !isDestroyed) {
                binding.ageExecuteBtn.isEnabled = true
                showBadge(getString(R.string.error_title), false)
                binding.ageOutputText.text = msg
            }
        }
    }

    private fun showBadge(text: String, success: Boolean) {
        val color = if (success) Color.parseColor("#22A06B") else Color.parseColor("#D93025")
        binding.ageResultBadge.isVisible = true
        binding.ageResultBadge.text = text
        binding.ageResultBadge.setTextColor(color)
        binding.ageResultBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(color, 28),
            dp2px(9).toFloat(),
        )
    }

    private fun resolveDisplayName(uri: Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    private fun pasteFromClipboard(): String? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        pendingOutputFile?.delete()
        pendingOutputFile = null
        super.onDestroy()
    }
}
