package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.util.Linkify
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.component1
import androidx.activity.result.component2
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.danielstone.materialaboutlibrary.MaterialAboutFragment
import com.danielstone.materialaboutlibrary.items.MaterialAboutActionItem
import com.danielstone.materialaboutlibrary.model.MaterialAboutCard
import com.danielstone.materialaboutlibrary.model.MaterialAboutList
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutAboutBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.plugin.PluginManager.loadString
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.widget.ListListener
import libcore.Libcore
import moe.matsuri.nb4a.plugin.Plugins
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ui.about.AboutProjectFragment
import io.nekohasekai.sagernet.ui.about.ContributorItem
import io.nekohasekai.sagernet.ui.about.ContributorRepository
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.StringReader
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

class AboutFragment : ToolbarFragment(R.layout.layout_about) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val binding = LayoutAboutBinding.bind(view)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_about)
        binding.aboutHeroVersion.text = SagerNet.appVersionNameForDisplay

        binding.license.maxLines = LICENSE_COLLAPSED_MAX_LINES
        var isLicenseExpanded = false
        binding.licenseToggle.setOnClickListener {
            val scrollY = binding.aboutScroll.scrollY
            isLicenseExpanded = !isLicenseExpanded
            binding.license.maxLines = if (isLicenseExpanded) {
                Int.MAX_VALUE
            } else {
                LICENSE_COLLAPSED_MAX_LINES
            }
            binding.licenseIndicator.text = if (isLicenseExpanded) "▲" else "▼"
            binding.aboutScroll.doOnPreDraw {
                binding.aboutScroll.scrollTo(0, scrollY)
            }
        }

        binding.contributorsCard.apply {
            strokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_width)
            strokeColor = ContextCompat.getColor(requireContext(), R.color.card_stroke)
            radius = resources.getDimension(R.dimen.card_corner_radius)
            cardElevation = 0f
        }
        binding.contributorsCloud.onContributorClick = { item, bitmap ->
            showContributorDetailDialog(item, bitmap)
        }

        val appCtx = requireContext().applicationContext
        binding.contributorsRefresh.setOnClickListener {
            binding.contributorsRefresh.isEnabled = false
            binding.contributorsRefresh.text = getString(R.string.contributors_refreshing)
            runOnIoDispatcher {
                val remote = ContributorRepository.refreshRemoteIfNeeded(appCtx, force = true)
                if (remote != null) {
                    val randomized = pinnedShuffle(remote)
                    onMainDispatcher {
                        if (isAdded && view != null) {
                            binding.contributorsCard.isVisible = true
                            binding.contributorsCloud.setContributors(randomized)
                            Toast.makeText(
                                requireContext(),
                                R.string.contributors_refreshed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                    loadContributorAvatars(appCtx, binding, randomized, cachedOnly = true)
                    loadContributorAvatars(appCtx, binding, randomized, forceRefresh = true)
                } else {
                    onMainDispatcher {
                        if (isAdded && view != null) {
                            Toast.makeText(
                                requireContext(),
                                R.string.contributors_refresh_failed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
                onMainDispatcher {
                    if (isAdded && view != null) {
                        binding.contributorsRefresh.isEnabled = true
                        binding.contributorsRefresh.text =
                            getString(R.string.contributors_refresh)
                    }
                }
            }
        }

        if (savedInstanceState == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.about_fragment_holder, AboutContent())
                .replace(R.id.about_project_holder, AboutProjectFragment())
                .commitAllowingStateLoss()
        }

        runOnDefaultDispatcher {
            val initial = ContributorRepository.loadInitial(appCtx)
            if (initial.isNotEmpty()) {
                val randomized = pinnedShuffle(initial)
                onMainDispatcher {
                    if (!isAdded || view == null) return@onMainDispatcher
                    binding.contributorsCard.isVisible = true
                    binding.contributorsCloud.setContributors(randomized)
                }
                loadContributorAvatars(appCtx, binding, randomized, cachedOnly = true)
                loadContributorAvatars(appCtx, binding, randomized)
            }

            runOnIoDispatcher {
                val remote = ContributorRepository.refreshRemoteIfNeeded(appCtx) ?: return@runOnIoDispatcher
                if (remote != initial) {
                    val randomized = pinnedShuffle(remote)
                    onMainDispatcher {
                        if (!isAdded || view == null) return@onMainDispatcher
                        binding.contributorsCard.isVisible = true
                        binding.contributorsCloud.setContributors(randomized)
                    }
                    loadContributorAvatars(appCtx, binding, randomized)
                }
            }
        }

        runOnDefaultDispatcher {
            val license = view.context.assets.open("LICENSE").bufferedReader().readText()
            onMainDispatcher {
                binding.license.text = license
                Linkify.addLinks(binding.license, Linkify.EMAIL_ADDRESSES or Linkify.WEB_URLS)
            }
        }
    }

    /**
     * First [PINNED_CONTRIBUTORS] entries keep their list order (core maintainer
     * in the center, the next ones around them); the rest are shuffled.
     */
    private fun pinnedShuffle(items: List<ContributorItem>): List<ContributorItem> =
        items.take(PINNED_CONTRIBUTORS) + items.drop(PINNED_CONTRIBUTORS).shuffled()

    private suspend fun loadContributorAvatars(
        appCtx: Context,
        binding: LayoutAboutBinding,
        items: List<ContributorItem>,
        forceRefresh: Boolean = false,
        cachedOnly: Boolean = false,
    ) {
        val client = if (cachedOnly) null else ContributorRepository.newAvatarHttpClient()
        val semaphore = Semaphore(AVATAR_PARALLELISM)
        coroutineScope {
            val jobs = items.map { item ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val bmp = if (cachedOnly) {
                            ContributorRepository.loadCachedAvatarBitmap(appCtx, item)
                        } else {
                            ContributorRepository.loadAvatarBitmap(
                                appCtx,
                                item,
                                forceRefresh = forceRefresh,
                                client = client,
                            )
                        } ?: return@withPermit
                        onMainDispatcher {
                            if (isAdded && view != null) {
                                binding.contributorsCloud.updateAvatar(item.name, bmp)
                            }
                        }
                    }
                }
            }
            // A single stuck download must not hold the whole batch (or the
            // refresh button) hostage; late finishers still update the wall.
            withTimeoutOrNull(AVATAR_BATCH_TIMEOUT_MS) { jobs.awaitAll() }
        }
    }

    private fun showContributorDetailDialog(item: ContributorItem, bitmap: Bitmap?) {
        val ctx = context ?: return
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val padH = dp2px(24)
            val padTop = dp2px(20)
            val padBottom = dp2px(8)
            setPadding(padH, padTop, padH, padBottom)
        }

        if (bitmap != null) {
            val avatarPx = dp2px(68)
            val avatarView = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(avatarPx, avatarPx).apply {
                    bottomMargin = dp2px(12)
                }
                setImageBitmap(ContributorRepository.createCircularBitmap(bitmap, avatarPx))
            }
            container.addView(avatarView)
        }

        val nameView = TextView(ctx).apply {
            text = item.name
            textSize = 17f
            setTextColor(ctx.getColorAttr(android.R.attr.textColorPrimary))
            gravity = Gravity.CENTER
        }
        container.addView(nameView)

        val roleText = item.role.trim()
        if (roleText.isNotEmpty()) {
            val metaView = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp2px(6)
                }
                text = roleText
                textSize = 13.5f
                setTextColor(ctx.getColorAttr(android.R.attr.textColorSecondary))
                gravity = Gravity.CENTER
            }
            container.addView(metaView)
        }

        MaterialAlertDialogBuilder(ctx).apply {
            setView(container)
            setPositiveButton(R.string.close, null)
        }.show()
    }

    companion object {
        private const val LICENSE_COLLAPSED_MAX_LINES = 8
        private const val PINNED_CONTRIBUTORS = 6
        private const val AVATAR_PARALLELISM = 8
        private const val AVATAR_BATCH_TIMEOUT_MS = 20_000L

        internal fun applyOwnBoxAboutCardListStyle(fragment: MaterialAboutFragment, view: View) {
            val ctx = fragment.context ?: return
            view.layoutParams = (view.layoutParams ?: ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )).apply {
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            view.findViewById<RecyclerView>(R.id.mal_recyclerview)?.apply {
                isNestedScrollingEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                layoutParams = (layoutParams ?: ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )).apply {
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                }

                val cardStrokeWidth = ctx.resources.getDimensionPixelSize(R.dimen.card_stroke_width)
                val cardStrokeColor = ContextCompat.getColor(ctx, R.color.card_stroke)
                val cardCornerRadius = ctx.resources.getDimension(R.dimen.card_corner_radius)
                fun applyApplicationCardStyle(child: View) {
                    (child as? MaterialCardView)?.apply {
                        strokeWidth = cardStrokeWidth
                        strokeColor = cardStrokeColor
                        radius = cardCornerRadius
                        cardElevation = 0f
                    }
                }

                addOnChildAttachStateChangeListener(
                    object : RecyclerView.OnChildAttachStateChangeListener {
                        override fun onChildViewAttachedToWindow(child: View) {
                            applyApplicationCardStyle(child)
                        }

                        override fun onChildViewDetachedFromWindow(child: View) = Unit
                    }
                )
                for (index in 0 until childCount) {
                    applyApplicationCardStyle(getChildAt(index))
                }
            }
        }
    }

    class AboutContent : MaterialAboutFragment() {

        val requestIgnoreBatteryOptimizations = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { (resultCode, _) ->
            if (resultCode == Activity.RESULT_OK) {
                parentFragmentManager.beginTransaction()
                    .replace(R.id.about_fragment_holder, AboutContent())
                    .commitAllowingStateLoss()
            }
        }

        override fun getMaterialAboutList(activityContext: Context): MaterialAboutList {
            return MaterialAboutList.Builder()
                .addCard(
                    MaterialAboutCard.Builder()
                        .outline(true)
                        .addItem(
                            MaterialAboutActionItem.Builder()
                                .icon(R.drawable.ic_baseline_update_24)
                                .text(R.string.app_version)
                                .subText(SagerNet.appVersionNameForDisplay)
                                .setOnClickAction {
                                    requireContext().launchCustomTab(
                                        "https://github.com/Own716/OwnBoxForAndroid/releases"
                                    )
                                }
                                .build())
                        .addItem(
                            MaterialAboutActionItem.Builder()
                                .text(R.string.check_update_release)
                                .setOnClickAction {
                                    checkUpdate(targetIsPreview = false)
                                }
                                .build())
                        .addItem(
                            MaterialAboutActionItem.Builder()
                                .text(R.string.check_update_preview)
                                .setOnClickAction {
                                    checkUpdate(targetIsPreview = true)
                                }
                                .build())
                        .addItem(
                            MaterialAboutActionItem.Builder()
                                .icon(R.drawable.ic_baseline_layers_24)
                                .text(getString(R.string.version_x, "sing-box"))
                                .subText(Libcore.versionBox().lineSequence().firstOrNull().orEmpty())
                                .setOnClickAction {
                                    val host = activity ?: return@setOnClickAction
                                    MaterialAlertDialogBuilder(host)
                                        .setTitle(getString(R.string.version_x, "sing-box"))
                                        .setMessage(Libcore.versionBox().lineSequence().joinToString("\n") { it.replace(",", ", ") })
                                        .setPositiveButton(android.R.string.ok, null)
                                        .show()
                                }
                                .build())
                        .apply {
                            PackageCache.awaitLoadSync()
                            for ((_, pkg) in PackageCache.installedPluginPackages) {
                                try {
                                    val pluginId =
                                        pkg.providers?.get(0)?.loadString(Plugins.METADATA_KEY_ID)
                                    if (pluginId.isNullOrBlank()) continue
                                    addItem(
                                        MaterialAboutActionItem.Builder()
                                            .icon(R.drawable.ic_baseline_nfc_24)
                                            .text(
                                                getString(
                                                    R.string.version_x,
                                                    pluginId
                                                ) + " (${Plugins.displayExeProvider(pkg.packageName)})"
                                            )
                                            .subText("v" + pkg.versionName)
                                            .setOnClickAction {
                                                startActivity(Intent().apply {
                                                    action =
                                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                                                    data = Uri.fromParts(
                                                        "package", pkg.packageName, null
                                                    )
                                                })
                                            }
                                            .build())
                                } catch (e: Exception) {
                                    Logs.w(e)
                                }
                            }
                        }
                        .apply {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
                                if (!pm.isIgnoringBatteryOptimizations(app.packageName)) {
                                    addItem(
                                        MaterialAboutActionItem.Builder()
                                            .icon(R.drawable.ic_baseline_running_with_errors_24)
                                            .text(R.string.ignore_battery_optimizations)
                                            .subText(R.string.ignore_battery_optimizations_sum)
                                            .setOnClickAction {
                                                requestIgnoreBatteryOptimizations.launch(
                                                    Intent(
                                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                                        "package:${app.packageName}".toUri()
                                                    )
                                                )
                                            }
                                            .build())
                                }
                            }
                        }
                        .build())
                .build()
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            applyOwnBoxAboutCardListStyle(this, view)
        }

        fun checkUpdate(targetIsPreview: Boolean = false) {
            runOnIoDispatcher {
                val client = Libcore.newHttpClient().apply {
                    modernTLS()
                    tryProxyOutbound()
                }
                try {
                    val isCurrentlyPreview = isPreview
                    val currentCompareVersion = if (isCurrentlyPreview && BuildConfig.PRE_VERSION_NAME.isNotBlank()) {
                        BuildConfig.PRE_VERSION_NAME
                    } else {
                        BuildConfig.VERSION_NAME
                    }

                    var releaseCompareVersion: String? = null
                    var releaseDisplayName: String? = null
                    var releaseUrl: String? = null

                    // 1. 首先尝试 GitHub Releases API
                    try {
                        if (targetIsPreview) {
                            // 检查预览版更新：抓取 releases 列表（每页 100 条），选取版本号最高的非草稿预发布版
                            val response = client.newRequest().apply {
                                setURL("https://api.github.com/repos/Own716/OwnBoxForAndroid/releases?per_page=100")
                                setUserAgent("OwnBox/${BuildConfig.VERSION_NAME}")
                                setHeader("Accept", "application/vnd.github.v3+json")
                            }.execute()
                            val responseStr = Util.getStringBox(response.contentString)
                            selectBestRelease(JSONArray(responseStr), targetIsPreview = true)?.let { candidate ->
                                releaseCompareVersion = candidate.tag
                                releaseDisplayName = candidate.displayName
                                releaseUrl = candidate.htmlUrl
                            }
                        } else {
                            // 检查正式版更新：首先尝试 /releases/latest (官方稳定版接口)
                            try {
                                val response = client.newRequest().apply {
                                    setURL("https://api.github.com/repos/Own716/OwnBoxForAndroid/releases/latest")
                                    setUserAgent("OwnBox/${BuildConfig.VERSION_NAME}")
                                    setHeader("Accept", "application/vnd.github.v3+json")
                                }.execute()
                                val responseStr = Util.getStringBox(response.contentString)
                                val release = JSONObject(responseStr)
                                val tag = release.optString("tag_name").trim()
                                val name = release.optString("name").trim()
                                if (!release.optBoolean("draft", false) &&
                                    !release.optBoolean("prerelease", false) &&
                                    tag.isNotBlank() &&
                                    !isPreKeyword(tag) &&
                                    !isPreKeyword(name)
                                ) {
                                    releaseCompareVersion = tag
                                    releaseDisplayName = name.ifBlank { tag }
                                    releaseUrl = resolveTrustedReleaseUrl(release.optString("html_url"), tag)
                                }
                            } catch (e: Exception) {
                                Logs.w("GitHub /releases/latest query failed, trying /releases", e)
                            }

                            // 若 /releases/latest 未取到，在 /releases 列表中查找版本号最高的非预发布正式版本
                            if (releaseCompareVersion.isNullOrBlank()) {
                                val response = client.newRequest().apply {
                                    setURL("https://api.github.com/repos/Own716/OwnBoxForAndroid/releases?per_page=100")
                                    setUserAgent("OwnBox/${BuildConfig.VERSION_NAME}")
                                    setHeader("Accept", "application/vnd.github.v3+json")
                                }.execute()
                                val responseStr = Util.getStringBox(response.contentString)
                                selectBestRelease(JSONArray(responseStr), targetIsPreview = false)?.let { candidate ->
                                    releaseCompareVersion = candidate.tag
                                    releaseDisplayName = candidate.displayName
                                    releaseUrl = candidate.htmlUrl
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Logs.w("GitHub API check failed, falling back to static metadata", e)
                    }

                    // 2. 若 API 受到 403 限流或网络异常，优先直连实时仓库配置并降级 CDN 兜底源
                    if (releaseCompareVersion.isNullOrBlank() || releaseUrl.isNullOrBlank()) {
                        val staticUrls = buildFallbackMetadataUrls(System.currentTimeMillis())
                        var propsContent: String? = null
                        for (staticUrl in staticUrls) {
                            try {
                                val resp = client.newRequest().apply {
                                    setURL(staticUrl)
                                    setUserAgent("OwnBox/${BuildConfig.VERSION_NAME}")
                                }.execute()
                                val body = Util.getStringBox(resp.contentString)
                                if (body.contains("VERSION_NAME=")) {
                                    propsContent = body
                                    break
                                }
                            } catch (e: Exception) {
                                Logs.w("Failed to fetch $staticUrl: ${e.message}")
                            }
                        }
                        if (!propsContent.isNullOrBlank()) {
                            val props = Properties().apply {
                                load(StringReader(propsContent))
                            }
                            val targetVer = resolveFallbackVersion(props, targetIsPreview)
                            if (targetVer.isNotBlank()) {
                                releaseCompareVersion = "v$targetVer"
                                releaseDisplayName = "v$targetVer"
                                releaseUrl = "https://github.com/Own716/OwnBoxForAndroid/releases/tag/v$targetVer"
                            }
                        }
                    }

                    val compareTag = releaseCompareVersion?.trim().orEmpty()
                    val targetUrl = releaseUrl?.trim().orEmpty()
                    if (compareTag.isBlank() || targetUrl.isBlank()) {
                        throw IllegalStateException("无法获取版本信息，请检查网络或稍后重试")
                    }

                    val shownVersion = releaseDisplayName?.trim()?.ifBlank { compareTag } ?: compareTag
                    val cmp = compareVersionNames(compareTag, currentCompareVersion)
                    val haveUpdate = cmp > 0

                    runOnMainDispatcher {
                        val context = context ?: return@runOnMainDispatcher
                        if (haveUpdate) {
                            val dialogTitle = if (targetIsPreview) {
                                R.string.update_dialog_title_preview
                            } else {
                                R.string.update_dialog_title_release
                            }
                            MaterialAlertDialogBuilder(context)
                                .setTitle(dialogTitle)
                                .setMessage(
                                    context.getString(
                                        R.string.update_dialog_message,
                                        SagerNet.appVersionNameForDisplay,
                                        shownVersion
                                    )
                                )
                                .setPositiveButton(R.string.yes) { _, _ ->
                                    val safeUrl = resolveTrustedReleaseUrl(targetUrl, compareTag)
                                    val intent = Intent(Intent.ACTION_VIEW, safeUrl.toUri())
                                    context.startActivity(intent)
                                }
                                .setNegativeButton(R.string.no, null)
                                .show()
                        } else {
                            if (!targetIsPreview && isCurrentlyPreview) {
                                Toast.makeText(
                                    app,
                                    context.getString(
                                        R.string.check_update_release_no_but_preview_newer,
                                        shownVersion,
                                        SagerNet.appVersionNameForDisplay
                                    ),
                                    Toast.LENGTH_LONG
                                ).show()
                            } else if (targetIsPreview) {
                                Toast.makeText(app, R.string.check_update_preview_no, Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(app, R.string.check_update_release_no, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    runOnMainDispatcher {
                        Toast.makeText(app, e.readableMessage, Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    runCatching { client.close() }
                }
            }
        }

        companion object {

            data class ReleaseCandidate(
                val tag: String,
                val displayName: String,
                val htmlUrl: String,
            )

            private val numberRegex = Regex("\\d+")

            fun isTrustedReleaseUrl(url: String): Boolean {
                val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
                return uri.scheme.equals("https", ignoreCase = true) &&
                    uri.host.equals("github.com", ignoreCase = true) &&
                    uri.userInfo == null &&
                    (uri.port == -1 || uri.port == 443) &&
                    (uri.path?.startsWith("/Own716/OwnBoxForAndroid/releases/") == true ||
                        uri.path == "/Own716/OwnBoxForAndroid/releases")
            }

            fun resolveTrustedReleaseUrl(candidateUrl: String?, tag: String?): String {
                val trimmed = candidateUrl?.trim().orEmpty()
                if (isTrustedReleaseUrl(trimmed)) return trimmed
                val cleanTag = tag?.trim().orEmpty()
                return if (cleanTag.isNotEmpty() && !cleanTag.contains('/') && !cleanTag.contains('\\') && !cleanTag.contains("..")) {
                    "https://github.com/Own716/OwnBoxForAndroid/releases/tag/${java.net.URLEncoder.encode(cleanTag, "UTF-8")}"
                } else {
                    "https://github.com/Own716/OwnBoxForAndroid/releases"
                }
            }

            fun selectBestRelease(arr: JSONArray, targetIsPreview: Boolean): ReleaseCandidate? {
                var best: ReleaseCandidate? = null
                for (i in 0 until arr.length()) {
                    val rel = arr.optJSONObject(i) ?: continue
                    if (rel.optBoolean("draft", false)) continue
                    val tag = rel.optString("tag_name").trim()
                    if (tag.isBlank()) continue
                    val name = rel.optString("name").trim()
                    val isPre = rel.optBoolean("prerelease", false) ||
                        isPreKeyword(tag) ||
                        isPreKeyword(name)
                    if (isPre != targetIsPreview) continue
                    val htmlUrl = resolveTrustedReleaseUrl(rel.optString("html_url"), tag)
                    if (best == null || compareVersionNames(tag, best.tag) > 0) {
                        best = ReleaseCandidate(
                            tag = tag,
                            displayName = name.ifBlank { tag },
                            htmlUrl = htmlUrl,
                        )
                    }
                }
                return best
            }

            fun buildFallbackMetadataUrls(cacheBuster: Long): List<String> = listOf(
                "https://raw.githubusercontent.com/Own716/OwnBoxForAndroid/main/nb4a.properties?t=$cacheBuster",
                "https://fastly.jsdelivr.net/gh/Own716/OwnBoxForAndroid@main/nb4a.properties?t=$cacheBuster",
                "https://cdn.jsdelivr.net/gh/Own716/OwnBoxForAndroid@main/nb4a.properties?t=$cacheBuster",
            )

            fun resolveFallbackVersion(props: Properties, targetIsPreview: Boolean): String {
                return if (targetIsPreview) {
                    (props.getProperty("PRE_VERSION_NAME") ?: props.getProperty("VERSION_NAME")).orEmpty().trim()
                } else {
                    (props.getProperty("LATEST_RELEASE_VERSION") ?: props.getProperty("VERSION_NAME")).orEmpty().trim()
                }
            }

            /**
             * Compares two version strings according to Semantic Versioning principles:
             * 1. Strips leading 'v', 'V', or 'OwnBox ' prefix.
             * 2. Extracts base version numbers (before '-') and compares them numerically segment by segment.
             * 3. When numeric segments are identical:
             *    - A version without a prerelease suffix (e.g. "26.11.2") is HIGHER than a version with a prerelease suffix (e.g. "26.11.2-preview").
             *    - If both have prerelease suffixes, compares the numbers in the suffix.
             *
             * Returns > 0 if [a] is newer than [b], < 0 if older, and 0 if equal.
             */
            fun compareVersionNames(a: String, b: String): Int {
                val cleanA = cleanVersion(a)
                val cleanB = cleanVersion(b)

                val baseA = cleanA.substringBefore("-")
                val baseB = cleanB.substringBefore("-")

                val numsA = extractVersionNumbers(baseA)
                val numsB = extractVersionNumbers(baseB)

                val maxLen = maxOf(numsA.size, numsB.size)
                for (i in 0 until maxLen) {
                    val na = numsA.getOrElse(i) { 0L }
                    val nb = numsB.getOrElse(i) { 0L }
                    if (na != nb) {
                        return if (na > nb) 1 else -1
                    }
                }

                // Base numbers are completely identical
                val isPreA = cleanA.contains("-") || isPreKeyword(cleanA)
                val isPreB = cleanB.contains("-") || isPreKeyword(cleanB)

                if (!isPreA && isPreB) {
                    // a is a stable release, b is a preview of the same base -> a is newer!
                    return 1
                }
                if (isPreA && !isPreB) {
                    // a is a preview, b is a stable release of the same base -> a is older!
                    return -1
                }
                if (isPreA && isPreB) {
                    // Both are prereleases: compare numbers in the suffix if any
                    val suffixA = cleanA.substringAfter("-", "")
                    val suffixB = cleanB.substringAfter("-", "")
                    val sufNumsA = extractNumbers(suffixA)
                    val sufNumsB = extractNumbers(suffixB)
                    val maxSufLen = maxOf(sufNumsA.size, sufNumsB.size)
                    if (maxSufLen > 0) {
                        for (i in 0 until maxSufLen) {
                            val sa = sufNumsA.getOrElse(i) { 0L }
                            val sb = sufNumsB.getOrElse(i) { 0L }
                            if (sa != sb) {
                                return if (sa > sb) 1 else -1
                            }
                        }
                    }
                    return suffixA.compareTo(suffixB)
                }

                return 0
            }

            private fun cleanVersion(v: String): String =
                v.trim()
                    .replace(Regex("(?i)^Ownbox\\s*"), "")
                    .replace(Regex("(?i)^v"), "")
                    .trim()

            private fun isPreKeyword(s: String): Boolean =
                s.contains("preview", ignoreCase = true) ||
                        s.contains("beta", ignoreCase = true) ||
                        s.contains("alpha", ignoreCase = true) ||
                        s.contains("rc", ignoreCase = true)

            private fun extractVersionNumbers(base: String): List<Long> =
                base.split(".").mapNotNull { it.trim().toLongOrNull() }

            private fun extractNumbers(segment: String): List<Long> =
                numberRegex.findAll(segment).mapNotNull { it.value.toLongOrNull() }.toList()

        }

    }

}
