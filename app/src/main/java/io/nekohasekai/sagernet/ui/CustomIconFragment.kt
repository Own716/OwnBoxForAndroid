package io.nekohasekai.sagernet.ui

import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.content.pm.ShortcutManagerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.TileService
import io.nekohasekai.sagernet.databinding.LayoutCustomIconBinding
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.nekohasekai.sagernet.ktx.snackbar
import io.nekohasekai.sagernet.utils.CustomIconManager
import android.service.quicksettings.TileService as BaseTileService

class CustomIconFragment : NamedFragment(R.layout.layout_custom_icon) {

    private lateinit var binding: LayoutCustomIconBinding
    private var isTileActive = false
    private var previewJob: Job? = null

    override val nameRes = R.string.custom_icon

    private val pickZipPack = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val context = requireContext().applicationContext
            viewLifecycleOwner.lifecycleScope.launch {
                setBusy(true)
                try {
                    val result = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            CustomIconManager.importIconPack(stream, context)
                        } ?: CustomIconManager.ImportResult.Error(context.getString(R.string.action_import_err))
                    }
                    when (result) {
                        is CustomIconManager.ImportResult.Success -> {
                            snackbar(getString(R.string.panel_imported)).show()
                        }
                        is CustomIconManager.ImportResult.MissingFile -> {
                            snackbar(getString(R.string.panel_missing, result.fileName)).show()
                        }
                        is CustomIconManager.ImportResult.InvalidDimension -> {
                            snackbar(
                                getString(
                                    R.string.panel_bad_size,
                                    result.fileName,
                                    result.width,
                                    result.height
                                )
                            ).show()
                        }
                        is CustomIconManager.ImportResult.NotPng -> {
                            snackbar(getString(R.string.panel_bad_png, result.fileName)).show()
                        }
                        is CustomIconManager.ImportResult.SecurityError -> {
                            snackbar(getString(R.string.custom_icon_error_security, result.reason)).show()
                        }
                        is CustomIconManager.ImportResult.Error -> {
                            snackbar(result.message).show()
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    snackbar(e.message ?: getString(R.string.action_import_err)).show()
                } finally {
                    if (view != null) {
                        refreshPreview()
                    }
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding = LayoutCustomIconBinding.bind(view)

        binding.btnImportPack.setOnClickListener {
            // 采用通用选择器，并在代码中严格校验 ZIP
            pickZipPack.launch("*/*")
        }

        binding.btnResetDefault.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.custom_icon_reset)
                .setMessage(R.string.panel_reset)
                .setPositiveButton(R.string.custom_icon_reset) { _, _ ->
                    val app = requireContext().applicationContext
                    viewLifecycleOwner.lifecycleScope.launch {
                        setBusy(true)
                        val reset = withContext(Dispatchers.IO) { CustomIconManager.reset(app) }
                        isTileActive = false
                        snackbar(getString(if (reset) R.string.custom_icon_reset_success else R.string.panel_reset_failed)).show()
                        refreshPreview()
                        notifyTileUpdate()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        binding.cardSimulatedTile.setOnClickListener {
            isTileActive = !isTileActive
            updateSimulatedTileUi(isTileActive)
        }

        refreshPreview()
    }

    private fun setBusy(busy: Boolean) {
        binding.btnImportPack.isEnabled = !busy
        binding.btnResetDefault.isEnabled = !busy
        binding.btnApplyPack.isEnabled = !busy
    }

    private fun applyIconPack(icon: android.graphics.Bitmap) {
        val context = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            setBusy(true)
            val error = withContext(Dispatchers.IO) {
                when {
                    !CustomIconManager.isCustomActive(context) -> R.string.custom_icon_no_pack_to_apply
                    !CustomIconManager.applyTile(context) -> R.string.panel_apply_failed
                    else -> null
                }
            }
            setBusy(false)
            if (error != null) {
                snackbar(getString(error)).show()
                return@launch
            }
            notifyTileUpdate()
            val requested = ShortcutManagerCompat.isRequestPinShortcutSupported(context) && runCatching {
                val intent = Intent(context, MainActivity::class.java).apply { action = Intent.ACTION_MAIN }
                val shortcut = ShortcutInfoCompat.Builder(context, "custom_icon_shortcut")
                    .setShortLabel(getString(R.string.app_name))
                    .setLongLabel(getString(R.string.app_name))
                    .setIcon(IconCompat.createWithBitmap(icon))
                    .setIntent(intent)
                    .build()
                ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
            }.getOrDefault(false)
            snackbar(getString(if (requested) R.string.panel_pin else R.string.panel_no_pin)).show()
        }
    }

    private fun notifyTileUpdate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                BaseTileService.requestListeningState(
                    requireContext(),
                    ComponentName(requireContext(), TileService::class.java)
                )
            } catch (e: Throwable) {
                // ignore
            }
        }
    }

    private fun refreshPreview() {
        val app = requireContext().applicationContext
        setBusy(true)
        previewJob?.cancel()
        previewJob = viewLifecycleOwner.lifecycleScope.launch {
            val (icon, tile) = withContext(Dispatchers.IO) {
                CustomIconManager.loadIconBitmap(app) to CustomIconManager.loadTileAlphaBitmap(app, preview = true)
            }
            if (icon != null) binding.ivAppIconPreview.setImageBitmap(icon)
            else binding.ivAppIconPreview.setImageResource(R.mipmap.ic_launcher)
            if (tile != null) binding.ivSimulatedTileIcon.setImageBitmap(tile)
            else binding.ivSimulatedTileIcon.setImageResource(R.drawable.ic_throne_tile)
            setBusy(false)
            binding.btnApplyPack.isEnabled = icon != null && tile != null
            binding.btnApplyPack.setOnClickListener { if (icon != null) applyIconPack(icon) }
            updateSimulatedTileUi(isTileActive)
        }
    }

    private fun updateSimulatedTileUi(active: Boolean) {
        val context = context ?: return
        val bg = if (active) R.color.panel_accent else R.color.panel_track
        val fg = ContextCompat.getColor(context, if (active) R.color.panel_on_accent else R.color.panel_ink)
        binding.cardSimulatedTile.setCardBackgroundColor(ContextCompat.getColor(context, bg))
        binding.tvSimulatedTileName.setTextColor(fg)
        binding.tvSimulatedTileState.setTextColor(if (active) fg else ContextCompat.getColor(context, R.color.panel_muted))
        binding.tvSimulatedTileState.setText(if (active) R.string.panel_on else R.string.panel_off)
        binding.ivSimulatedTileIcon.imageTintList = ColorStateList.valueOf(fg)
        binding.previewSwitch.isChecked = active
    }
}
