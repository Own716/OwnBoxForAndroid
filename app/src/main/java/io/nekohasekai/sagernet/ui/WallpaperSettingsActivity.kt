// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import android.app.Application
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class WallpaperEditor(app: Application) : AndroidViewModel(app) {
    var style = HomeWallpaper.read(app)
    var original: Bitmap? = null
        private set
    private var cropped: Bitmap? = null
    var draft: WallpaperDraft? = null
        private set
    var preview: Bitmap? = null
        private set
    var busy = false
    var saved = false
    var error = 0
    private var replaced = false
    private var blurJob: Job? = null
    val changes = MutableLiveData<Unit>()

    init { load(null) }

    private fun runTask(message: Int, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        changes.value = Unit
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = message
            } finally {
                busy = false
                changes.value = Unit
            }
        }
    }

    fun load(uri: Uri?) = runTask(R.string.wallpaper_error) {
        val next = withContext(Dispatchers.IO) {
            if (uri == null) HomeWallpaper.loadSource(getApplication())
            else HomeWallpaper.decode(getApplication(), uri)
        }
        if (uri != null) {
            draft = WallpaperDraft(requireNotNull(next), style.centered().copy(enabled = true))
        } else if (next != null) {
            original = next
            cropped = withContext(Dispatchers.Default) { style.selectedImage(next) }
            preview = cropped
            updateBlur()
        }
    }

    fun recrop() {
        val image = original ?: return
        draft = WallpaperDraft(image, style)
        changes.value = Unit
    }

    fun cancelCrop() {
        if (busy) return
        draft = null
        changes.value = Unit
    }

    fun acceptCrop() = runTask(R.string.wallpaper_error) {
        val item = requireNotNull(draft)
        val selection = item.style
        check(selection.aspect > 0f)
        val region = withContext(Dispatchers.Default) { selection.selectedImage(item.image) }
        replaced = replaced || item.image !== original
        style = selection
        original = item.image
        cropped = region
        preview = region
        draft = null
        updateBlur()
    }

    fun updateBlur() {
        blurJob?.cancel()
        val source = cropped ?: return
        val amount = style.blur
        blurJob = viewModelScope.launch {
            delay(90)
            preview = withContext(Dispatchers.Default) { HomeWallpaper.soften(source, amount) }
            changes.value = Unit
        }
    }

    fun save(remove: Boolean = false) = runTask(R.string.wallpaper_save_error) {
        blurJob?.cancel()
        withContext(Dispatchers.IO) {
            if (remove) HomeWallpaper.save(getApplication(), null, WallpaperStyle(), false)
            else HomeWallpaper.save(getApplication(), original, style, replaced, cropped)
        }
        saved = true
    }
}

class WallpaperSettingsActivity : ThemedActivity() {
    private val editor by lazy { ViewModelProvider(this)[WallpaperEditor::class.java] }
    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) editor.load(uri)
    }
    private val accent by lazy { Theme.resolveReadableThemeColor(this, getColorAttr(R.attr.colorPrimary)) }
    private val ink by lazy { getColorAttr(android.R.attr.textColorPrimary) }
    private val secondary by lazy { getColorAttr(android.R.attr.textColorSecondary) }
    private val base by lazy { getColorAttr(android.R.attr.colorBackground) }

    private fun panel(vertical: Boolean = false) = LinearLayout(this).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun card(vertical: Boolean = false) = panel(vertical).apply {
        val pad = dp2px(16)
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply {
            setColor(getColorAttr(R.attr.colorSurface))
            cornerRadius = dp2px(24).toFloat()
            setStroke(dp2px(1), ColorUtils.setAlphaComponent(ink, 16))
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp2px(12) }
    }

    private fun label(title: Int, size: Int = 15, color: Int = ink, bold: Boolean = false) =
        TextView(this).apply {
            if (title != 0) setText(title)
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(dp2px(2).toFloat(), 1f)
        }

    private fun action(title: Int, solid: Boolean = false, onClick: () -> Unit) =
        MaterialButton(this, null, if (solid) com.google.android.material.R.attr.materialButtonStyle
            else com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setText(title)
            textSize = 14f
            isAllCaps = false
            cornerRadius = dp2px(24)
            minWidth = 0
            minimumHeight = dp2px(48)
            setPadding(dp2px(12), 0, dp2px(12), 0)
            if (solid) {
                backgroundTintList = ColorStateList.valueOf(accent)
                setTextColor(if (ColorUtils.calculateLuminance(accent) > .4) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            } else setTextColor(accent)
            setOnClickListener { onClick() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = panel(true).apply { setBackgroundColor(base) }
        val toolbar = Toolbar(this).apply {
            id = R.id.toolbar
            title = getString(R.string.wallpaper_title)
            setTitleTextColor(ink)
            setNavigationIcon(R.drawable.baseline_arrow_back_24)
            navigationIcon?.setTint(ink)
            setNavigationContentDescription(android.R.string.cancel)
            setNavigationOnClickListener {
                if (editor.draft != null) editor.cancelCrop() else if (!editor.busy) finish()
            }
        }
        val save = action(R.string.save) {
            if (editor.draft != null) editor.acceptCrop() else editor.save()
        }
        toolbar.addView(save, Toolbar.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END))
        root.addView(AppBarLayout(this).apply {
            id = R.id.appbar
            setBackgroundColor(base)
            elevation = 0f
            addView(toolbar, AppBarLayout.LayoutParams(MATCH_PARENT, dp2px(54)))
        })
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }
        root.addView(progress, MATCH_PARENT, dp2px(3))
        val scroll = NestedScrollView(this).apply { clipToPadding = false }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val content = panel(true)
        scroll.addView(content)
        fun weighted() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        fun choose() { picker.launch("image/*") }

        val toggle = SwitchMaterial(this).apply {
            contentDescription = getString(R.string.wallpaper_enable)
            setOnClickListener {
                if (editor.original == null) {
                    isChecked = false
                    choose()
                } else editor.style = editor.style.copy(enabled = isChecked)
            }
        }
        content.addView(card().apply {
            addView(panel(true).apply {
                addView(label(R.string.wallpaper_enable, 17, bold = true))
                addView(label(R.string.wallpaper_scope, 13, secondary))
            }, weighted())
            addView(toggle)
            setOnClickListener { toggle.performClick() }
        })
        val preview = WallpaperPreview(this, lifecycleScope)
        fun draw() = preview.render(editor.preview, if (editor.style.aspect > 0f) editor.style.centered() else editor.style)
        preview.setOnClickListener { if (editor.original == null) choose() else editor.recrop() }
        val pick = action(R.string.wallpaper_choose, true) { choose() }
        val recenter = action(R.string.wallpaper_recrop) { editor.recrop() }
        val tip = label(R.string.wallpaper_local, 13, secondary)
        content.addView(card().apply {
            val dm = resources.displayMetrics
            val ratio = dm.widthPixels.toFloat() / dm.heightPixels
            val width = minOf((dm.widthPixels * .36f).toInt(), (dp2px(306) * ratio).toInt(), dp2px(280))
            addView(preview, LinearLayout.LayoutParams(width, (width / ratio).toInt()))
            addView(panel(true).apply {
                setPaddingRelative(dp2px(18), 0, 0, 0)
                addView(label(R.string.wallpaper_preview, 17, bold = true))
                tip.setPadding(0, dp2px(10), 0, dp2px(14))
                addView(tip)
                addView(pick, MATCH_PARENT, WRAP_CONTENT)
                addView(recenter, MATCH_PARENT, WRAP_CONTENT)
            }, weighted())
        })

        val updates = mutableListOf<() -> Unit>()
        val reset = action(R.string.wallpaper_reset) {
            val defaults = WallpaperStyle()
            editor.style = editor.style.copy(fade = defaults.fade, blur = defaults.blur, opacity = defaults.opacity)
            updates.forEach { it() }
            editor.updateBlur()
            draw()
        }
        val effects = card(true)
        content.addView(effects)
        effects.addView(panel().apply {
            addView(label(R.string.wallpaper_effects, 17, bold = true), weighted())
            addView(reset)
        })
        fun control(title: Int, min: Int, max: Int, unit: String, valueOf: () -> Int, change: (Int) -> Unit) {
            val number = label(0, 14, accent, true)
            effects.addView(panel().apply {
                addView(label(title), weighted())
                addView(number)
            })
            val slider = Slider(this).apply {
                contentDescription = getString(title)
                valueTo = max.toFloat()
                valueFrom = min.toFloat()
                stepSize = 1f
                isTickVisible = false
                labelBehavior = LabelFormatter.LABEL_GONE
                thumbTintList = ColorStateList.valueOf(accent)
                trackActiveTintList = ColorStateList.valueOf(accent)
                trackInactiveTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 34))
                thumbRadius = dp2px(8)
                trackHeight = dp2px(5)
                addOnChangeListener { _, v, user ->
                    if (user) {
                        change(v.toInt())
                        number.text = v.toInt().toString() + unit
                        draw()
                    }
                }
            }
            updates.add {
                val current = valueOf().coerceIn(min, max)
                number.text = current.toString() + unit
                slider.value = current.toFloat()
                slider.isEnabled = editor.original != null && !editor.busy
            }
            effects.addView(slider, MATCH_PARENT, dp2px(48))
        }
        control(R.string.wallpaper_fade, 0, 100, "%", { editor.style.fade }) {
            editor.style = editor.style.copy(fade = it)
        }
        control(R.string.wallpaper_blur, 0, 24, " px", { editor.style.blur }) {
            editor.style = editor.style.copy(blur = it)
            editor.updateBlur()
        }
        control(R.string.wallpaper_opacity, 0, 100, "%", { editor.style.opacity }) {
            editor.style = editor.style.copy(opacity = it)
        }
        val remove = action(R.string.wallpaper_remove) {
            MaterialAlertDialogBuilder(this)
                .setMessage(R.string.wallpaper_remove_hint)
                .setPositiveButton(R.string.wallpaper_remove) { _, _ -> editor.save(remove = true) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        remove.setTextColor(secondary)
        content.addView(remove, MATCH_PARENT, WRAP_CONTENT)
        val cropPanel = panel(true).apply { isVisible = false }
        root.addView(cropPanel, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val zoomValue = label(0, 14, accent, true)
        val zoom = Slider(this).apply {
            contentDescription = getString(R.string.wallpaper_zoom)
            valueFrom = 1f
            valueTo = 4f
            value = 1f
            labelBehavior = LabelFormatter.LABEL_GONE
            thumbTintList = ColorStateList.valueOf(accent)
            trackActiveTintList = ColorStateList.valueOf(accent)
            trackInactiveTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 34))
            thumbRadius = dp2px(8)
        }
        val crop = WallpaperCropView(this) { scale ->
            zoom.value = scale
            zoomValue.text = java.lang.String.format(java.util.Locale.getDefault(), "%.2f×", scale)
        }
        zoom.addOnChangeListener { _, value, user -> if (user) crop.zoom(value) }
        val homeRatio = label(0, 14, accent, true)
        val center = action(R.string.wallpaper_position) { crop.reset() }
        cropPanel.addView(crop, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        cropPanel.addView(panel(true).apply {
            setPadding(dp2px(20), dp2px(4), dp2px(20), dp2px(6))
            addView(panel().apply {
                addView(homeRatio, weighted())
                addView(center)
            })
            addView(label(R.string.wallpaper_drag, 13, secondary))
            addView(panel().apply {
                addView(label(R.string.wallpaper_zoom, 14))
                addView(zoom, weighted())
                addView(zoomValue)
            })
        })
        fun layoutCrop() {
            if (editor.draft == null || root.width <= 0 || root.height <= 0) return
            val ratio = root.width.toFloat() / root.height
            crop.display(editor.draft, ratio)
            homeRatio.text = getString(R.string.wallpaper_frame, root.width, root.height)
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutCrop() }
        val back = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = editor.cancelCrop()
        }
        onBackPressedDispatcher.addCallback(this, back)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            scroll.setPadding(dp2px(16) + bars.left, 0, dp2px(16) + bars.right, dp2px(20) + bars.bottom)
            cropPanel.setPadding(bars.left, 0, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        editor.changes.observe(this) {
            if (editor.saved) {
                finish()
                return@observe
            }
            if (editor.error != 0) {
                Toast.makeText(this, editor.error, Toast.LENGTH_SHORT).show()
                editor.error = 0
            }
            val ready = editor.original != null
            val cropping = editor.draft != null
            back.isEnabled = cropping || editor.busy
            cropPanel.isVisible = cropping
            scroll.isVisible = !cropping
            toolbar.setTitle(if (cropping) R.string.wallpaper_crop else R.string.wallpaper_title)
            save.setText(if (cropping) R.string.done else R.string.save)
            if (cropping) layoutCrop() else crop.display(null, 1f)
            progress.visibility = if (editor.busy) View.VISIBLE else View.INVISIBLE
            toggle.isChecked = ready && editor.style.enabled
            save.isEnabled = (cropping || ready) && !editor.busy
            save.alpha = if (save.isEnabled) 1f else .4f
            listOf(toggle, pick, preview, recenter, reset, remove, center, zoom, crop).forEach { it.isEnabled = !editor.busy }
            pick.setText(if (ready) R.string.wallpaper_replace else R.string.wallpaper_choose)
            tip.setText(if (ready) R.string.wallpaper_cropped else R.string.wallpaper_local)
            recenter.isVisible = ready
            effects.isVisible = ready
            remove.isVisible = ready
            updates.forEach { it() }
            draw()
        }
    }
}
