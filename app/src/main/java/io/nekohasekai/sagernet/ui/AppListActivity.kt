package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.util.SparseBooleanArray
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Filter
import android.widget.Filterable
import androidx.annotation.UiThread
import androidx.core.util.contains
import androidx.core.util.set
import androidx.core.view.ViewCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.widget.SmoothFastScrollRecyclerView
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutAppListBinding
import io.nekohasekai.sagernet.databinding.LayoutAppsItemBinding
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.crossFadeFrom
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.route.AppClassifier
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.widget.ListListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class AppListActivity : ThemedActivity() {
    companion object {
        private const val SWITCH = "switch"

        private val cachedApps
            get() = PackageCache.allInstalledPackages.toMutableMap().apply {
                remove(BuildConfig.APPLICATION_ID)
            }

        private val autoSelectCandidateApps
            get() = PackageCache.installedPackages.toMutableMap().apply {
                remove(BuildConfig.APPLICATION_ID)
            }
    }

    private fun buildRoutePackagesSnapshot(): String {
        return mergeSelectedPackageNames(
            selectedVisiblePackages = apps.filter { isProxiedApp(it) }.map { it.packageName },
            unlistedPackages = unlistedPackages,
            excludePackage = BuildConfig.APPLICATION_ID,
        )
    }

    private inner class AppViewHolder(binding: LayoutAppsItemBinding) :
        AppRowHolder(binding, lifecycleScope, ::isProxiedApp) {
        override fun onClick(v: View?) {
            hasSelectionChanged = true
            if (isProxiedApp(item)) proxiedUids.delete(item.uid) else proxiedUids[item.uid] = true
            DataStore.routePackages = buildRoutePackagesSnapshot()
            appsAdapter.filteredApps.forEachIndexed { index, app ->
                if (app.uid == item.uid) appsAdapter.notifyItemChanged(index, SWITCH)
            }
        }
    }

    private inner class AppsAdapter : RecyclerView.Adapter<AppViewHolder>(),
        Filterable,
        SmoothFastScrollRecyclerView.SectionedAdapter {
        var filteredApps = apps

        suspend fun reload(proxiedSnapshot: SparseBooleanArray): List<ProxiedApp> {
            return cachedApps.mapNotNull { (packageName, packageInfo) ->
                coroutineContext[Job]!!.ensureActive()
                val appInfo = packageInfo.applicationInfo ?: return@mapNotNull null
                try {
                    ProxiedApp(packageManager, appInfo, packageName)
                } catch (t: Throwable) {
                    Logs.e(t)
                    null
                }
            }.sortedWith(compareBy({ !proxiedSnapshot[it.uid] }, { it.name.toString() }))
        }

        override fun onBindViewHolder(holder: AppViewHolder, position: Int) =
            holder.bind(filteredApps[position])

        override fun onBindViewHolder(holder: AppViewHolder, position: Int, payloads: List<Any>) {
            if (SWITCH in payloads) holder.refreshCheck() else onBindViewHolder(holder, position)
        }

        override fun onViewRecycled(holder: AppViewHolder) = holder.recycleIcon()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder =
            AppViewHolder(LayoutAppsItemBinding.inflate(layoutInflater, parent, false))

        override fun getItemCount(): Int = filteredApps.size

        private val filterImpl = object : Filter() {
            override fun performFiltering(constraint: CharSequence) = FilterResults().apply {
                var filteredApps = if (constraint.isBlank()) apps else apps.filter {
                    matchesAppSearchQuery(it.name, it.packageName, it.uid, constraint)
                }
                if (!sysApps) filteredApps = filteredApps.filter { !it.sys }
                count = filteredApps.size
                values = filteredApps
            }

            override fun publishResults(constraint: CharSequence, results: FilterResults) {
                @Suppress("UNCHECKED_CAST")
                filteredApps = results.values as List<ProxiedApp>
                notifyDataSetChanged()
            }
        }

        override fun getFilter(): Filter = filterImpl

        override fun getSectionName(position: Int): String {
            return filteredApps[position].name.firstOrNull()?.toString() ?: ""
        }

    }

    private val loading by lazy { findViewById<View>(R.id.loading) }

    private lateinit var binding: LayoutAppListBinding
    private val proxiedUids = SparseBooleanArray()
    private val unlistedPackages = LinkedHashSet<String>()
    private var hasSelectionChanged = false
    private var loader: Job? = null
    private var apps = emptyList<ProxiedApp>()
    private val appsAdapter = AppsAdapter()

    private fun initProxiedUids(str: String = DataStore.routePackages) {
        proxiedUids.clear()
        unlistedPackages.clear()
        val apps = cachedApps
        for (rawLine in str.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line == BuildConfig.APPLICATION_ID) continue
            val app = apps[line]
            val uid = app?.applicationInfo?.uid
            if (uid != null) {
                proxiedUids[uid] = true
            } else {
                unlistedPackages.add(line)
            }
        }
    }

    private fun isProxiedApp(app: ProxiedApp) = proxiedUids[app.uid]

    @UiThread
    private fun loadApps() {
        loader?.cancel()
        loader = lifecycleScope.launch {
            binding.appPlaceholder.root.visibility = View.GONE
            loading.crossFadeFrom(binding.list)
            val adapter = binding.list.adapter as AppsAdapter
            withContext(Dispatchers.IO) {
                try {
                    PackageCache.reload()
                } catch (t: Throwable) {
                    Logs.e(t)
                }
            }
            if (!hasSelectionChanged) {
                initProxiedUids()
            }
            val proxiedSnapshot = proxiedUids.clone()
            apps = withContext(Dispatchers.IO) { adapter.reload(proxiedSnapshot) }
            adapter.filter.filter(binding.search.text?.toString() ?: "")
            if (apps.isEmpty()) {
                binding.list.visibility = View.GONE
                binding.appPlaceholder.root.crossFadeFrom(loading)
            } else {
                binding.appPlaceholder.root.visibility = View.GONE
                binding.list.crossFadeFrom(loading)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = LayoutAppListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.appPlaceholder.openSettings.setOnClickListener {
            val intent =
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.fromParts("package", packageName, null)
                }
            startActivity(intent)
        }

        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setTitle(R.string.select_apps)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        initProxiedUids()
        binding.list.layoutManager = LinearLayoutManager(this, RecyclerView.VERTICAL, false)
        binding.list.itemAnimator = DefaultItemAnimator()
        binding.list.adapter = appsAdapter

        ViewCompat.setOnApplyWindowInsetsListener(binding.root, ListListener)

        binding.search.addTextChangedListener {
            appsAdapter.filter.filter(it?.toString() ?: "")
        }

        binding.showSystemApps.isChecked = sysApps
        binding.showSystemApps.setOnCheckedChangeListener { _, isChecked ->
            sysApps = isChecked
            appsAdapter.filter.filter(binding.search.text?.toString() ?: "")
        }

        loadApps()
    }

    private var sysApps = false

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.app_list_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_invert_selections -> {
                runOnDefaultDispatcher {
                    hasSelectionChanged = true
                    val proxiedUidsOld = proxiedUids.clone()
                    for (app in apps) {
                        if (proxiedUidsOld.contains(app.uid)) {
                            proxiedUids.delete(app.uid)
                        } else {
                            proxiedUids[app.uid] = true
                        }
                    }
                    DataStore.routePackages = buildRoutePackagesSnapshot()
                    apps = apps.sortedWith(compareBy({ !isProxiedApp(it) }, { it.name.toString() }))
                    onMainDispatcher {
                        appsAdapter.filter.filter(binding.search.text?.toString() ?: "")
                    }
                }

                return true
            }

            R.id.action_preset_cn_apps -> {
                val options = AppClassifier.BypassAutoSelectOptions(
                    includeDomesticApps = true,
                    includeChineseOemSystemApps = false,
                    includeDomesticBrowsers = false,
                )
                applyPresetSelection { signals, bundledForeign ->
                    AppClassifier.shouldSelectForBypass(signals, bundledForeign, options)
                }
                return true
            }

            R.id.action_preset_foreign_apps -> {
                val options = AppClassifier.ProxyAutoSelectOptions(
                    includeInternationalBrowsers = true,
                    includeGoogleCoreServices = true,
                    includePlayStoreHeuristic = false,
                )
                applyPresetSelection { signals, bundledForeign ->
                    AppClassifier.shouldSelectForProxy(signals, bundledForeign, options)
                }
                return true
            }

            R.id.action_clear_selections -> {
                runOnDefaultDispatcher {
                    hasSelectionChanged = true
                    proxiedUids.clear()
                    unlistedPackages.clear()
                    DataStore.routePackages = ""
                    apps = apps.sortedWith(compareBy({ !isProxiedApp(it) }, { it.name.toString() }))
                    onMainDispatcher {
                        appsAdapter.filter.filter(binding.search.text?.toString() ?: "")
                    }
                }
            }

            R.id.action_export_clipboard -> {
                val success = SagerNet.trySetPrimaryClip("false\n${DataStore.routePackages}")
                Snackbar.make(
                    binding.list,
                    if (success) R.string.action_export_msg else R.string.action_export_err,
                    Snackbar.LENGTH_LONG
                ).show()
                return true
            }

            R.id.action_import_clipboard -> {
                val proxiedAppString =
                    SagerNet.clipboard.primaryClip?.getItemAt(0)?.text?.toString()
                if (!proxiedAppString.isNullOrEmpty()) {
                    val i = proxiedAppString.indexOf('\n')
                    try {
                        val apps = if (i < 0) "" else proxiedAppString.substring(i + 1)
                        hasSelectionChanged = true
                        DataStore.routePackages = apps
                        Snackbar.make(
                            binding.list, R.string.action_import_msg, Snackbar.LENGTH_LONG
                        ).show()
                        initProxiedUids(apps)
                        appsAdapter.notifyItemRangeChanged(0, appsAdapter.itemCount, SWITCH)
                        return true
                    } catch (_: IllegalArgumentException) {
                    }
                }
                Snackbar.make(binding.list, R.string.action_import_err, Snackbar.LENGTH_LONG).show()
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun applyPresetSelection(
        predicate: (AppClassifier.AppSignals, Set<String>) -> Boolean,
    ) {
        lifecycleScope.launch {
            val candidates = autoSelectCandidateApps
            val matchedUids = withContext(Dispatchers.Default) {
                AppClassifier.collectMatchingUids(applicationContext, candidates, predicate)
            }
            hasSelectionChanged = true
            for (uid in matchedUids) {
                proxiedUids[uid] = true
            }
            val snapshot = if (apps.isNotEmpty()) {
                buildRoutePackagesSnapshot()
            } else {
                mergeSelectedPackageNames(
                    selectedVisiblePackages = cachedApps.values.mapNotNull { info ->
                        val uid = info.applicationInfo?.uid ?: return@mapNotNull null
                        if (proxiedUids[uid]) info.packageName else null
                    },
                    unlistedPackages = unlistedPackages,
                    excludePackage = BuildConfig.APPLICATION_ID,
                )
            }
            withContext(Dispatchers.IO) {
                DataStore.routePackages = snapshot
            }
            apps = apps.sortedWith(compareBy({ !isProxiedApp(it) }, { it.name.toString() }))
            appsAdapter.filter.filter(binding.search.text?.toString() ?: "")
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        if (!super.onSupportNavigateUp()) finish()
        return true
    }

    override fun supportNavigateUpTo(upIntent: Intent) =
        super.supportNavigateUpTo(upIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))

    override fun onKeyUp(keyCode: Int, event: KeyEvent?) = if (keyCode == KeyEvent.KEYCODE_MENU) {
        if (binding.toolbar.isOverflowMenuShowing) binding.toolbar.hideOverflowMenu() else binding.toolbar.showOverflowMenu()
    } else super.onKeyUp(keyCode, event)

    override fun onDestroy() {
        loader?.cancel()
        super.onDestroy()
    }
}
