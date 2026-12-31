package io.nekohasekai.sagernet.ui.about

import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.isOss
import io.nekohasekai.sagernet.ktx.isPreview
import io.nekohasekai.sagernet.ui.AboutFragment.AboutContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class UpdateDialog : DialogFragment() {
    companion object {
        fun open(parent: Fragment, preview: Boolean) {
            val fm = parent.childFragmentManager
            if (!fm.isStateSaved && fm.findFragmentByTag("update") == null) {
                UpdateDialog().apply { arguments = bundleOf("preview" to preview) }.showNow(fm, "update")
            }
        }
    }

    private val preview get() = requireArguments().getBoolean("preview")
    private val manager get() = WorkManager.getInstance(requireContext())
    private val key get() = UpdateDownload.key(preview)
    private val current get() = if (isPreview) BuildConfig.PRE_VERSION_NAME else BuildConfig.VERSION_NAME
    private val channel get() = getString(if (preview) R.string.upd_preview else R.string.upd_stable)
    private lateinit var panel: UpdatePanel
    private var active: UUID? = null
    private var checked: UpdateRelease? = null
    private var resumeInstall = false
    private var pendingPermission = false
    private val settings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (pendingPermission) {
            pendingPermission = false
            if (allowed()) {
                val item = checked
                if (item != null) install(item) else resumeInstall = true
            } else checked?.let { ready(it, true) }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        panel = UpdatePanel(requireContext())
        val dialog = MaterialAlertDialogBuilder(requireContext()).setView(panel).create()
        pendingPermission = savedInstanceState?.getBoolean("permission") == true
        val previous = savedInstanceState?.getString("active")
        when {
            previous != null -> observe(UUID.fromString(previous))
            savedInstanceState == null -> check()
            else -> {
                panel.screen(R.string.upd_manual, channel)
                panel.action(android.R.string.cancel) { dismiss() }
                panel.action(R.string.upd_manual, true) { check() }
            }
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("active", active?.toString())
        outState.putBoolean("permission", pendingPermission)
        super.onSaveInstanceState(outState)
    }

    private fun check() {
        val app = requireContext().applicationContext
        val target = preview
        active = null
        val workKey = key
        val workManager = manager
        panel.screen(R.string.upd_checking, channel)
        panel.busy()
        panel.action(android.R.string.cancel) { dismiss() }
        lifecycleScope.launch {
            val existing = withContext(Dispatchers.IO) {
                runCatching { workManager.getWorkInfosForUniqueWork(workKey).get() }.getOrDefault(emptyList())
            }
            existing.firstOrNull { !it.state.isFinished }?.let { observe(it.id); return@launch }
            val cachedWork = existing.firstOrNull { it.state == WorkInfo.State.SUCCEEDED }
            val cached = cachedWork?.let {
                val saved = UpdateDownload.release(it.outputData)
                withContext(Dispatchers.IO) {
                    val file = UpdatePackage.file(app, saved)
                    saved.takeIf { runCatching { UpdatePackage.verified(app, saved, file, saved.digest) }.getOrDefault(false) }
                }
            }
            val latest = try {
                withContext(Dispatchers.IO) { UpdateHttp().latest(target) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (cached != null) {
                    active = cachedWork.id
                    ready(cached)
                } else problem(R.string.upd_failed_check, R.string.upd_problem)
                return@launch
            }
            if (AboutContent.compareVersionNames(latest.tag, current) <= 0) {
                panel.screen(if (!preview && isPreview) R.string.upd_no_newer else R.string.upd_latest, channel)
                if (!preview && isPreview) panel.message(getString(R.string.check_update_release_no_but_preview_newer,
                    latest.tag, current))
                else panel.message(getString(R.string.upd_current, current))
                panel.action(android.R.string.ok, true) { dismiss() }
                return@launch
            }
            val abi = withContext(Dispatchers.IO) { UpdatePackage.installedAbi(app) }
            val item = UpdateRelease.from(latest, target, abi)
            if (item == null || !(isOss || isPreview)) {
                panel.screen(if (preview) R.string.update_dialog_title_preview else R.string.update_dialog_title_release, latest.tag)
                if (item == null) panel.message(getString(R.string.upd_unavailable, abi ?: "—"))
                panel.action(R.string.close) { dismiss() }
                panel.action(R.string.upd_github, true) { browse(latest.htmlUrl) }
            } else if (cached != null && cached.tag == item.tag && cached.abi == item.abi &&
                (item.digest.isBlank() || item.digest.equals(cached.digest, true))) {
                active = cachedWork.id
                ready(cached)
            } else {
                active = null
                panel.screen(if (preview) R.string.update_dialog_title_preview else R.string.update_dialog_title_release,
                    subtitle(item))
                panel.details(item, BuildConfig.VERSION_NAME)
                panel.action(R.string.upd_later) { dismiss() }
                panel.action(R.string.upd_download, true) { start(item) }
            }
        }
    }

    private fun subtitle(item: UpdateRelease) = "OwnBox ${item.version}  ·  GitHub"

    private fun start(item: UpdateRelease) {
        val request = UpdateDownload.request(item)
        manager.enqueueUniqueWork(key, ExistingWorkPolicy.REPLACE, request)
        observe(request.id)
    }

    private fun observe(id: UUID) {
        active = id
        panel.screen(R.string.upd_downloading, channel)
        panel.transfer()
        panel.update(0, 0, 0)
        panel.action(android.R.string.cancel) {
            manager.cancelWorkById(id)
            dismiss()
        }
        panel.action(R.string.upd_background, true) { dismiss() }
        manager.getWorkInfoByIdLiveData(id).observe(this) { work ->
            if (active != id || work == null) return@observe
            when (work.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val saved = UpdateDownload.release(work.outputData)
                    if (resumeInstall) {
                        resumeInstall = false
                        install(saved)
                    } else ready(saved)
                }
                WorkInfo.State.FAILED -> {
                    active = null
                    if (work.outputData.getBoolean("integrity", false)) problem(R.string.upd_rejected, R.string.upd_mismatch)
                    else problem(R.string.upd_failed, R.string.upd_problem_download) {
                        if (work.outputData.getString("tag") != null) start(UpdateDownload.release(work.outputData))
                        else check()
                    }
                }
                WorkInfo.State.CANCELLED -> dismissAllowingStateLoss()
                else -> {
                    val data = work.progress
                    if (data.getBoolean("verifying", false)) {
                        panel.screen(R.string.upd_verifying, channel)
                        panel.busy()
                        panel.action(R.string.upd_later, true) { dismiss() }
                    } else panel.update(data.getLong("done", 0), data.getLong("total", data.getLong("size", 0)),
                        data.getLong("speed", 0))
                }
            }
        }
    }

    private fun problem(title: Int, message: Int, retry: () -> Unit = ::check) {
        panel.screen(title, channel)
        panel.message(getString(message))
        panel.action(R.string.upd_github) { browse("https://github.com/Own716/OwnBoxForAndroid/releases") }
        panel.action(R.string.retry, true, retry)
    }

    private fun browse(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(context, R.string.msg_version_failed, Toast.LENGTH_SHORT).show() }
    }

    private fun allowed() = Build.VERSION.SDK_INT < 26 || requireContext().packageManager.canRequestPackageInstalls()

    private fun ready(item: UpdateRelease, denied: Boolean = false) {
        checked = item
        panel.screen(R.string.upd_ready, subtitle(item))
        panel.verified()
        if (denied) panel.message(getString(R.string.upd_denied))
        panel.action(R.string.upd_later) { dismiss() }
        panel.action(if (denied) R.string.upd_permission else R.string.upd_install, true) {
            if (allowed()) install(item)
            else if (!denied) ready(item, true)
            else {
                pendingPermission = true
                runCatching { settings.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${requireContext().packageName}"))) }.onFailure {
                    pendingPermission = false
                    problem(R.string.upd_ready, R.string.upd_system)
                }
            }
        }
    }

    private fun install(item: UpdateRelease) {
        val app = requireContext().applicationContext
        val file = UpdatePackage.file(app, item)
        panel.screen(R.string.upd_verifying, subtitle(item))
        panel.busy()
        lifecycleScope.launch {
            val valid = withContext(Dispatchers.IO) {
                runCatching { UpdatePackage.verified(app, item, file, item.digest) }.getOrDefault(false)
            }
            if (!valid) {
                file.delete()
                problem(R.string.upd_rejected, R.string.upd_mismatch)
                return@launch
            }
            ready(item)
            if (!isResumed) return@launch
            runCatching {
                val uri = FileProvider.getUriForFile(app, app.packageName + ".cache", file)
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { problem(R.string.upd_ready, R.string.upd_system) }
        }
    }
}
