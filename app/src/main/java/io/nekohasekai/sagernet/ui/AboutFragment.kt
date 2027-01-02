package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.util.Linkify
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.databinding.LayoutAboutBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.plugin.PluginManager.loadString
import io.nekohasekai.sagernet.ui.about.ContributorCloudView
import io.nekohasekai.sagernet.ui.about.ContributorItem
import io.nekohasekai.sagernet.ui.about.ContributorRepository
import io.nekohasekai.sagernet.ui.about.UpdateDialog
import io.nekohasekai.sagernet.ui.about.addAboutLink
import io.nekohasekai.sagernet.ui.about.addContributorProfile
import io.nekohasekai.sagernet.ui.about.contributorBadge
import io.nekohasekai.sagernet.ui.about.profiles
import io.nekohasekai.sagernet.ui.about.showAboutSheet
import io.nekohasekai.sagernet.ui.about.showCoreDetails
import io.nekohasekai.sagernet.ui.motion.SmoothMotion
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.widget.ListListener
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libcore.Libcore
import moe.matsuri.nb4a.plugin.Plugins
import org.json.JSONArray

class AboutFragment : ToolbarFragment(R.layout.layout_about) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val binding = LayoutAboutBinding.bind(view)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_about)
        val background = ContextCompat.getColor(requireContext(), R.color.about_page)
        toolbar.setTitleTextColor(ContextCompat.getColor(requireContext(), R.color.about_primary))
        view.setBackgroundColor(background)
        SeamlessAppBarHelper.attach(view, view.findViewById(R.id.appbar))
        val version = SagerNet.appVersionNameForDisplay
        binding.aboutHeroVersion.text = if (isPreview) version.replace("-preview", "") else version
        if (isPreview) {
            binding.aboutPreviewBadge.apply {
                val accent = context.getColorAttr(R.attr.colorPrimary)
                val fill = ColorUtils.blendARGB(ContextCompat.getColor(context, R.color.about_card), accent, 0.19f)
                this.background = GradientDrawable().apply {
                    cornerRadius = 7f * resources.displayMetrics.density
                    setColor(fill)
                }
                setTextColor(Theme.resolveReadableThemeColor(context, accent, fill))
                isVisible = true
            }
        }
        binding.aboutVersionRow.setOnClickListener {
            requireContext().launchCustomTab("https://github.com/Own716/OwnBoxForAndroid/releases")
        }
        if (savedInstanceState == null && SmoothMotion.isEnabled()) {
            binding.aboutLogo.apply {
                scaleX = 0.91f
                scaleY = 0.91f
                alpha = 0f
                animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240).start()
            }
        }

        binding.aboutLinks.apply {
            addAboutLink(R.drawable.ic_about_source, getString(R.string.about_source), "GitHub", external = true) {
                context.launchCustomTab("https://github.com/Own716/OwnBoxForAndroid")
            }
            addAboutLink(R.drawable.ic_about_channel, getString(R.string.about_channel), external = true) {
                context.launchCustomTab("https://t.me/OwnBoxs")
            }
            addAboutLink(R.drawable.ic_about_license, getString(R.string.about_license), getString(R.string.about_gpl)) {
                showLicense(it)
            }
        }
        binding.aboutBattery.setOnClickListener {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.fromParts("package", app.packageName, null)))
        }

        binding.contributorsCloud.onContributorClick = { item, index, anchor ->
            showContributorDetailDialog(item, index, anchor, binding.contributorsCloud)
        }

        val appCtx = requireContext().applicationContext
        val scope = viewLifecycleOwner.lifecycleScope
        var manuallyRefreshed = false
        var portraitJob: Job? = null
        fun populate(items: List<ContributorItem>, force: Boolean) {
            val randomized = items.shuffled()
            binding.contributorsCard.isVisible = randomized.isNotEmpty()
            binding.contributorsCloud.setContributors(randomized)
            portraitJob?.cancel()
            portraitJob = scope.launch(Dispatchers.IO) {
                val client = ContributorRepository.newAvatarHttpClient()
                val slots = Semaphore(8)
                try {
                    // Repaint both rows from cache before slow requests can occupy the download slots.
                    for (cachedOnly in listOf(true, false)) {
                        coroutineScope {
                            randomized.forEach { item ->
                                launch avatar@{
                                    val image = slots.withPermit {
                                        if (cachedOnly) ContributorRepository.loadCachedAvatarBitmap(appCtx, item)
                                        else ContributorRepository.loadAvatarBitmap(appCtx, item, force, client)
                                    } ?: return@avatar
                                    withContext(Dispatchers.Main) {
                                        binding.contributorsCloud.updateAvatar(item, image)
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    runCatching { client.close() }
                }
            }
        }
        binding.contributorsRefresh.setOnClickListener {
            manuallyRefreshed = true
            binding.contributorsRefresh.isVisible = false
            binding.contributorsProgress.isVisible = true
            scope.launch {
                try {
                    val remote = withContext(Dispatchers.IO) {
                        ContributorRepository.refreshRemoteIfNeeded(appCtx, force = true)
                    }
                    if (remote != null) populate(remote, force = true)
                    val message = if (remote != null) R.string.contributors_refreshed
                        else R.string.contributors_refresh_failed
                    Toast.makeText(appCtx, message, Toast.LENGTH_SHORT).show()
                } finally {
                    binding.contributorsProgress.isVisible = false
                    binding.contributorsRefresh.isVisible = true
                }
            }
        }
        scope.launch {
            val initial = withContext(Dispatchers.IO) { ContributorRepository.loadInitial(appCtx) }
            if (initial.isNotEmpty()) populate(initial, force = false)
            val remote = withContext(Dispatchers.IO) {
                ContributorRepository.refreshRemoteIfNeeded(appCtx)
            }
            if (!manuallyRefreshed && remote != null && remote != initial) populate(remote, force = false)
        }
    }

    override fun onResume() {
        super.onResume()
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        requireView().findViewById<View>(R.id.about_battery).isVisible =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !pm.isIgnoringBatteryOptimizations(app.packageName)
    }

    private fun showLicense(anchor: View) {
        val ctx = anchor.context
        viewLifecycleOwner.lifecycleScope.launch {
            val combined = withContext(Dispatchers.IO) {
                val notice = runCatching {
                    ctx.assets.open("NOTICE").bufferedReader().use { it.readText().trim() }
                }.getOrNull().orEmpty()
                val license = ctx.assets.open("LICENSE").bufferedReader().use { it.readText() }
                if (notice.isNotEmpty()) {
                    "$notice\n\n===================================================================\n\n$license"
                } else {
                    license
                }
            }
            if (!isAdded) return@launch
            val content = TextView(ctx).apply {
                text = combined
                textSize = 13f
                setTextIsSelectable(true)
                setTextColor(ctx.getColorAttr(android.R.attr.textColorPrimary))
                setLineSpacing(0f, 1.25f)
                Linkify.addLinks(this, Linkify.EMAIL_ADDRESSES or Linkify.WEB_URLS)
            }
            ctx.showAboutSheet(anchor, content, getString(R.string.about_license))
        }
    }

    private fun showContributorDetailDialog(
        item: ContributorItem, index: Int, anchor: View, wall: ContributorCloudView,
    ) {
        val ctx = anchor.context
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val size = dp2px(72)
        val avatar = anchor.contributorBadge(item, index, size)
        container.addView(avatar, LinearLayout.LayoutParams(size, size).apply {
            bottomMargin = dp2px(14)
        })
        container.addView(TextView(ctx).apply {
            text = item.name
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ctx.getColorAttr(android.R.attr.textColorPrimary))
            gravity = Gravity.CENTER
        })
        if (item.role.isNotBlank()) container.addView(TextView(ctx).apply {
            text = item.role
            setPadding(0, dp2px(6), 0, 0)
            textSize = 14f
            setTextColor(ctx.getColorAttr(android.R.attr.textColorSecondary))
            gravity = Gravity.CENTER
        })
        fun render(bitmap: Bitmap) {
            avatar.text = ""
            avatar.background = ContributorRepository.createCircularBitmap(bitmap, size).toDrawable(resources)
        }
        wall.avatarFor(item)?.let(::render)
        wall.onAvatarReady = { updated, image -> if (updated == item) render(image) }
        val profiles = item.profiles()
        profiles.forEachIndexed { i, profile -> container.addContributorProfile(profile, first = i == 0) }
        ctx.showAboutSheet(anchor, container, secondaryClose = profiles.isNotEmpty())
            .setOnDismissListener { wall.onAvatarReady = null }
    }

    companion object {
        private const val PINNED_CONTRIBUTORS = 6
    }

    class AboutContent : Fragment() {

        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) =
            LinearLayout(inflater.context).apply { orientation = LinearLayout.VERTICAL }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            val list = view as LinearLayout
            for (preview in listOf(isPreview, !isPreview)) {
                list.addAboutLink(
                    if (preview) R.drawable.ic_about_preview else R.drawable.ic_about_release,
                    getString(if (preview) R.string.check_update_preview else R.string.check_update_release),
                    if (preview == isPreview) getString(R.string.about_current_channel) else "",
                ) { UpdateDialog.open(this@AboutContent, preview) }
            }
            val info = Libcore.versionBox()
            list.addAboutLink(R.drawable.ic_about_core, getString(R.string.about_core),
                info.lineSequence().first().substringAfter(":").trim()
            ) { anchor -> anchor.context.showCoreDetails(anchor, info) }

            viewLifecycleOwner.lifecycleScope.launch {
                val plugins = withContext(Dispatchers.IO) {
                    PackageCache.awaitLoadSync()
                    PackageCache.installedPluginPackages.values.mapNotNull { pkg ->
                        try {
                            val id = pkg.providers?.firstOrNull()?.loadString(Plugins.METADATA_KEY_ID)
                            if (id.isNullOrBlank()) null else id to pkg
                        } catch (e: Exception) {
                            Logs.w(e)
                            null
                        }
                    }
                }
                for ((id, pkg) in plugins) {
                    list.addAboutLink(R.drawable.ic_baseline_nfc_24,
                        getString(R.string.version_x, id) + " (" + Plugins.displayExeProvider(pkg.packageName) + ")",
                        "v" + pkg.versionName, external = true
                    ) {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", pkg.packageName, null)))
                    }
                }
            }
        }

        companion object {

            data class ReleaseCandidate(
                val tag: String,
                val displayName: String,
                val htmlUrl: String,
                val notes: String = "",
                val assets: JSONArray? = null,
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
                            notes = rel.optString("body"),
                            assets = rel.optJSONArray("assets") ?: JSONArray(),
                        )
                    }
                }
                return best
            }

            fun buildFallbackMetadataUrls(cacheBuster: Long, preview: Boolean): List<String> {
                val branch = if (preview) "beta1-1.15" else "main"
                return listOf(
                    "https://raw.githubusercontent.com/Own716/OwnBoxForAndroid/$branch/nb4a.properties?t=$cacheBuster",
                    "https://fastly.jsdelivr.net/gh/Own716/OwnBoxForAndroid@$branch/nb4a.properties?t=$cacheBuster",
                    "https://cdn.jsdelivr.net/gh/Own716/OwnBoxForAndroid@$branch/nb4a.properties?t=$cacheBuster",
                )
            }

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
