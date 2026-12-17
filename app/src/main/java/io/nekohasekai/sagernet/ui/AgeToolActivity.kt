package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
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
    private var topTabIndex = 0 // 0=keys, 1=encrypt, 2=decrypt
    private var encryptMode = true
    private var usePQKey = false
    private var secretVisibleKeysTab = false
    private var secretVisibleCryptTab = false
    private var usePassphrase = false
    private var fileMode = false
    private var selectedInputUri: Uri? = null
    private var selectedInputName: String = "file"
    private var pendingOutputFile: File? = null
    private var outputText: String = ""
    private var encryptKeyDraft: String = ""
    private var decryptKeyDraft: String = ""
    private var copyMenuItem: MenuItem? = null

    private val openFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedInputUri = uri
            selectedInputName = resolveDisplayName(uri)
            fileMode = true
            binding.ageSelectedFileText.text = selectedInputName
            binding.ageTextInput.isVisible = false
            binding.ageFileInputPanel.isVisible = true
        }
    }

    private val saveFileLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { outUri ->
        val src = pendingOutputFile
        if (outUri == null || src == null || !src.exists()) {
            pendingOutputFile?.delete()
            pendingOutputFile = null
            binding.ageExecuteBtn.isEnabled = true
            return@registerForActivityResult
        }
        runOnDefaultDispatcher {
            val ok = runCatching {
                val out = contentResolver.openOutputStream(outUri)
                    ?: throw IllegalStateException("Cannot open output stream")
                out.use { stream ->
                    src.inputStream().use { inp -> inp.copyTo(stream) }
                }
                true
            }.getOrDefault(false)
            if (ok) {
                src.delete()
                pendingOutputFile = null
            }
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                binding.ageResultCard.isVisible = true
                if (ok) {
                    showBadge(getString(R.string.toolbox_completed), true)
                    binding.ageOutputText.setTextColor(getColorAttr(android.R.attr.textColorPrimary))
                    binding.ageOutputText.text = getString(R.string.toolbox_age_file_saved, selectedInputName)
                } else {
                    showBadge(getString(R.string.error_title), false)
                    binding.ageOutputText.setTextColor(Color.parseColor("#D32F2F"))
                    binding.ageOutputText.text = getString(R.string.toolbox_age_save_failed)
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
        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(20))
            insets
        }

        setupVisualStyles()
        setupTabs()
        setupKeyActions()
        setupCryptActions()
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
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val onPrimary = ToolboxUiHelper.resolveHighContrastForeground(primary)
        val accentText = ToolboxUiHelper.resolveReadableAccentTextColor(this, primary)
        binding.ageOpTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.ageKeyTypeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.ageAuthTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.ageFileInputPanel.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(textPrimary, 12),
            dp2px(12).toFloat(),
        )
        binding.ageGenKeyPairBtn.backgroundTintList = ColorStateList.valueOf(primary)
        binding.ageGenKeyPairBtn.setTextColor(onPrimary)
        binding.ageExecuteBtn.backgroundTintList = ColorStateList.valueOf(primary)
        binding.ageExecuteBtn.setTextColor(onPrimary)
        binding.ageDerivePublicBtn.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 24))
        binding.ageDerivePublicBtn.setTextColor(accentText)
        binding.ageDerivePublicBtn.elevation = 0f
        binding.ageDerivePublicBtn.stateListAnimator = null
    }

    private fun setupTabs() {
        val opTabs = listOf(binding.tabAgeKeys, binding.tabAgeEncrypt, binding.tabAgeDecrypt)
        fun selectOp(idx: Int) {
            if (topTabIndex == 1) {
                encryptKeyDraft = binding.ageKeyInput.text?.toString().orEmpty()
            } else if (topTabIndex == 2) {
                decryptKeyDraft = binding.ageKeyInput.text?.toString().orEmpty()
            }
            topTabIndex = idx
            encryptMode = (idx == 1)
            ToolboxUiHelper.styleSegmentedGroup(opTabs, idx, this)
            binding.ageKeysPanel.isVisible = (idx == 0)
            binding.ageCryptPanel.isVisible = (idx != 0)
            binding.bottomBar.isVisible = (idx != 0)

            if (idx != 0) {
                binding.tabAuthKey.setText(if (encryptMode) R.string.toolbox_age_public_label else R.string.toolbox_age_auth_key)
                binding.ageKeyHeaderLabel.setText(if (encryptMode) R.string.toolbox_age_public_label else R.string.toolbox_age_secret_label)
                binding.ageKeyInput.setHint(if (encryptMode) R.string.toolbox_age_key_encrypt_hint else R.string.toolbox_age_key_decrypt_hint)
                binding.ageTextInput.setHint(if (encryptMode) R.string.ui_plain else R.string.ui_cipher)
                binding.agePayloadHeaderLabel.setText(if (encryptMode) R.string.toolbox_age_target_text else R.string.toolbox_age_op_decrypt)
                binding.ageExecuteBtn.setText(if (encryptMode) R.string.toolbox_age_encrypt_cta else R.string.toolbox_age_decrypt_cta)
                binding.ageKeyEyeBtn.isVisible = !encryptMode
                binding.ageKeyInput.setText(if (encryptMode) encryptKeyDraft else decryptKeyDraft)
                applyCryptKeyMask()
            }
        }
        opTabs.forEachIndexed { idx, tv ->
            tv.setOnClickListener { selectOp(idx) }
        }
        selectOp(0)

        val keyTypeTabs = listOf(binding.tabKeyX25519, binding.tabKeyPQ)
        fun selectKeyType(idx: Int) {
            usePQKey = (idx == 1)
            ToolboxUiHelper.styleSegmentedGroup(keyTypeTabs, idx, this)
        }
        keyTypeTabs[0].setOnClickListener { selectKeyType(0) }
        keyTypeTabs[1].setOnClickListener { selectKeyType(1) }
        selectKeyType(0)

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
    }

    private fun applyKeysTabSecretMask() {
        val sel = binding.keySecretInput.selectionStart
        binding.keySecretInput.transformationMethod = if (secretVisibleKeysTab) {
            HideReturnsTransformationMethod.getInstance()
        } else {
            PasswordTransformationMethod.getInstance()
        }
        binding.keySecretEyeBtn.setImageResource(
            if (secretVisibleKeysTab) R.drawable.ic_baseline_visibility_24 else R.drawable.ic_baseline_visibility_off_24
        )
        binding.keySecretEyeBtn.contentDescription = getString(R.string.toolbox_age_a11y_toggle_secret)
        if (sel >= 0) binding.keySecretInput.setSelection(sel.coerceAtMost(binding.keySecretInput.text.length))
    }

    private fun applyCryptKeyMask() {
        val showPlain = encryptMode || secretVisibleCryptTab
        val sel = binding.ageKeyInput.selectionStart
        binding.ageKeyInput.transformationMethod = if (showPlain) {
            HideReturnsTransformationMethod.getInstance()
        } else {
            PasswordTransformationMethod.getInstance()
        }
        binding.ageKeyEyeBtn.setImageResource(
            if (secretVisibleCryptTab) R.drawable.ic_baseline_visibility_24 else R.drawable.ic_baseline_visibility_off_24
        )
        binding.ageKeyEyeBtn.contentDescription = getString(R.string.toolbox_age_a11y_toggle_secret)
        if (sel >= 0) binding.ageKeyInput.setSelection(sel.coerceAtMost(binding.ageKeyInput.text.length))
    }

    private fun setupKeyActions() {
        applyKeysTabSecretMask()
        binding.keySecretEyeBtn.setOnClickListener {
            secretVisibleKeysTab = !secretVisibleKeysTab
            applyKeysTabSecretMask()
        }
        binding.keySecretPasteBtn.setOnClickListener {
            pasteFromClipboard()?.let { binding.keySecretInput.setText(it.trim()) }
        }
        binding.keySecretCopyBtn.setOnClickListener {
            val sec = binding.keySecretInput.text?.toString()?.trim().orEmpty()
            if (sec.isNotEmpty()) copyToClipboard("AgeSecret", sec)
        }
        binding.keyPublicCopyBtn.setOnClickListener {
            val pub = binding.keyPublicText.text?.toString()?.trim().orEmpty()
            if (pub.isNotEmpty()) copyToClipboard("AgePublic", pub)
        }

        binding.ageGenKeyPairBtn.setOnClickListener {
            val algo = if (usePQKey) "mlkem768-x25519" else "x25519"
            binding.ageGenKeyPairBtn.isEnabled = false
            runOnDefaultDispatcher {
                val kp = ToolboxModels.parseAgeKeyPair(Libcore.ageGenerateKeyWithType(algo))
                onMainDispatcher {
                    binding.ageGenKeyPairBtn.isEnabled = true
                    if (isFinishing || isDestroyed || kp == null || kp.error.isNotBlank()) {
                        Toast.makeText(this@AgeToolActivity, R.string.toolbox_error_network, Toast.LENGTH_SHORT).show()
                        return@onMainDispatcher
                    }
                    binding.keySecretInput.setText(kp.secretKey)
                    binding.keyPublicText.text = kp.publicKey
                }
            }
        }

        binding.ageDerivePublicBtn.setOnClickListener {
            val sec = binding.keySecretInput.text?.toString()?.trim().orEmpty()
            if (sec.isEmpty()) {
                Toast.makeText(this, R.string.toolbox_age_missing_key_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            runOnDefaultDispatcher {
                val kp = ToolboxModels.parseAgeKeyPair(Libcore.ageDerivePublicKey(sec))
                onMainDispatcher {
                    if (isFinishing || isDestroyed) return@onMainDispatcher
                    if (kp == null || kp.error.isNotBlank()) {
                        Toast.makeText(this@AgeToolActivity, kp?.error ?: getString(R.string.toolbox_error_network), Toast.LENGTH_SHORT).show()
                    } else {
                        binding.keyPublicText.text = kp.publicKey
                        usePQKey = (kp.keyType == "mlkem768-x25519")
                        ToolboxUiHelper.styleSegmentedGroup(
                            listOf(binding.tabKeyX25519, binding.tabKeyPQ),
                            if (usePQKey) 1 else 0,
                            this@AgeToolActivity,
                        )
                    }
                }
            }
        }

        binding.ageApplyEncryptBtn.setOnClickListener {
            val pub = binding.keyPublicText.text?.toString()?.trim().orEmpty()
            if (pub.isEmpty()) {
                Toast.makeText(this, R.string.toolbox_age_missing_key_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            encryptKeyDraft = pub
            binding.tabAuthKey.performClick()
            binding.tabAgeEncrypt.performClick()
            binding.ageKeyInput.setText(pub)
        }

        binding.ageApplyDecryptBtn.setOnClickListener {
            val sec = binding.keySecretInput.text?.toString()?.trim().orEmpty()
            if (sec.isEmpty()) {
                Toast.makeText(this, R.string.toolbox_age_missing_key_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            decryptKeyDraft = sec
            binding.tabAuthKey.performClick()
            binding.tabAgeDecrypt.performClick()
            binding.ageKeyInput.setText(sec)
        }
    }

    private fun setupCryptActions() {
        binding.ageKeyEyeBtn.setOnClickListener {
            secretVisibleCryptTab = !secretVisibleCryptTab
            applyCryptKeyMask()
        }
        binding.ageKeyPasteBtn.setOnClickListener {
            pasteFromClipboard()?.let { binding.ageKeyInput.setText(it) }
        }
        binding.ageKeyClearBtn.setOnClickListener { binding.ageKeyInput.setText("") }

        binding.ageTextPasteBtn.setOnClickListener {
            clearFileSelection()
            pasteFromClipboard()?.let { binding.ageTextInput.setText(it) }
        }
        binding.agePickFileBtn.setOnClickListener {
            openFileLauncher.launch(arrayOf("*/*"))
        }
        binding.ageTextClearBtn.setOnClickListener {
            clearFileSelection()
            binding.ageTextInput.setText("")
        }
        binding.ageClearFileBtn.setOnClickListener {
            clearFileSelection()
        }
        binding.ageResultCopyBtn.setOnClickListener {
            if (outputText.isNotEmpty()) copyToClipboard("AgeResult", outputText)
        }

        binding.ageExecuteBtn.setOnClickListener {
            if (fileMode) executeFileCrypt() else executeTextCrypt()
        }
    }

    private fun clearFileSelection() {
        fileMode = false
        selectedInputUri = null
        binding.ageFileInputPanel.isVisible = false
        binding.ageTextInput.isVisible = true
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
                binding.ageResultCard.isVisible = true
                if (res == null || res.error.isNotBlank()) {
                    outputText = ""
                    copyMenuItem?.isVisible = false
                    binding.ageResultCopyBtn.isVisible = false
                    showBadge(getString(R.string.error_title), false)
                    binding.ageOutputText.setTextColor(Color.parseColor("#D93025"))
                    binding.ageOutputText.text = res?.error ?: getString(R.string.toolbox_error_network)
                } else {
                    outputText = res.data
                    copyMenuItem?.isVisible = outputText.isNotEmpty()
                    binding.ageResultCopyBtn.isVisible = outputText.isNotEmpty()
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
                } ?: return@runOnDefaultDispatcher onErrorCleanup(inTmp, outTmp, getString(R.string.msg_file_read))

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
                else res?.error ?: getString(R.string.msg_process_failed)
            } catch (e: Exception) {
                e.message ?: getString(R.string.msg_process_failed)
            } finally {
                inTmp.delete()
            }

            onMainDispatcher {
                if (isFinishing || isDestroyed) {
                    outTmp.delete()
                    return@onMainDispatcher
                }
                binding.ageResultCard.isVisible = true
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
                binding.ageResultCard.isVisible = true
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
        val isSensitive = label == "AgeSecret" || (label == "AgeResult" && !encryptMode)
        val clip = ClipData.newPlainText(label, text).apply {
            if (isSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
        }
        cm.setPrimaryClip(clip)
        Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        pendingOutputFile?.delete()
        pendingOutputFile = null
        super.onDestroy()
    }
}
