package io.nekohasekai.sagernet.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.databinding.LayoutAppsItemBinding
import io.nekohasekai.sagernet.utils.PackageCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun matchesAppSearchQuery(
    name: CharSequence,
    packageName: String,
    uid: Int,
    constraint: CharSequence?,
): Boolean {
    val query = constraint?.toString()?.trim().orEmpty()
    if (query.isEmpty()) return true
    return name.contains(query, ignoreCase = true) ||
        packageName.contains(query, ignoreCase = true) ||
        uid.toString().contains(query)
}

internal fun mergeSelectedPackageNames(
    selectedVisiblePackages: Iterable<String>,
    unlistedPackages: Iterable<String>,
    excludePackage: String? = null,
): String {
    val merged = LinkedHashSet<String>()
    for (pkg in selectedVisiblePackages) {
        val trimmed = pkg.trim()
        if (trimmed.isNotEmpty() && trimmed != excludePackage) {
            merged.add(trimmed)
        }
    }
    for (pkg in unlistedPackages) {
        val trimmed = pkg.trim()
        if (trimmed.isNotEmpty() && trimmed != excludePackage) {
            merged.add(trimmed)
        }
    }
    return merged.joinToString("\n")
}

internal class ProxiedApp(
    private val pm: PackageManager,
    private val appInfo: ApplicationInfo,
    val packageName: String,
) {
    val name = PackageCache.loadLabel(appInfo, pm)
    val uid get() = appInfo.uid
    val sys get() = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

    suspend fun loadIcon() = withContext(Dispatchers.IO) { PackageCache.loadIcon(appInfo, pm) }
}

internal abstract class AppRowHolder(
    private val binding: LayoutAppsItemBinding,
    private val scope: CoroutineScope,
    private val isChecked: (ProxiedApp) -> Boolean,
) : RecyclerView.ViewHolder(binding.root), View.OnClickListener {
    protected lateinit var item: ProxiedApp
    private var iconJob: Job? = null

    init {
        binding.root.setOnClickListener(this)
    }

    fun bind(app: ProxiedApp) {
        if (iconJob == null || item !== app) {
            recycleIcon()
            item = app
            iconJob = scope.launch { binding.itemicon.setImageDrawable(app.loadIcon()) }
        }
        binding.title.text = app.name
        binding.desc.text = "${app.packageName} (${app.uid})"
        refreshCheck()
    }

    fun refreshCheck() {
        binding.itemcheck.isChecked = isChecked(item)
    }

    fun recycleIcon() {
        iconJob?.cancel()
        iconJob = null
        binding.itemicon.setImageDrawable(null)
    }
}
