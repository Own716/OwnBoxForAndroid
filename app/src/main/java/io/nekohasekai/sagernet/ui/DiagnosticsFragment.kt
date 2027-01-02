// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.utils.LandingIpInfo
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.ServiceCategory
import io.nekohasekai.sagernet.utils.ServiceDiagnosticsManager
import io.nekohasekai.sagernet.utils.ServiceStatusItem
import io.nekohasekai.sagernet.utils.ServiceTestState
import io.nekohasekai.sagernet.widget.LandingIpBottomSheet
import io.nekohasekai.sagernet.widget.PinnedDiagnosticsBottomSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DiagnosticsFragment : ToolbarFragment(R.layout.layout_diagnostics) {

    private lateinit var cardSummary: MaterialCardView
    private lateinit var tvCountUnlocked: TextView
    private lateinit var tvCountBlocked: TextView
    private lateinit var tvCountOther: TextView

    private lateinit var layoutIpBar: LinearLayout
    private lateinit var tvOverviewFlag: TextView
    private lateinit var location: TextView
    private lateinit var tvOverviewSummary: TextView
    private lateinit var btnOverviewDetails: TextView

    private lateinit var chipGroupCategory: ChipGroup
    private lateinit var btnPinnedSettings: MaterialButton
    private lateinit var btnRetestAll: MaterialButton
    private lateinit var recyclerServices: RecyclerView

    private lateinit var adapter: ServiceDiagnosticsAdapter
    private val serviceList = mutableListOf<ServiceStatusItem>()
    private var refreshPending = false
    private val refreshServices = Runnable {
        refreshPending = false
        adapter.updateAll()
    }

    private fun scheduleServiceRefresh() {
        if (refreshPending) return
        refreshPending = true
        recyclerServices.postOnAnimation(refreshServices)
    }

    private var testJob: Job? = null
    private var ipOverviewJob: Job? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (isToolbarInitialized) {
            toolbar.setTitle(R.string.diagnostics_title)
        }

        cardSummary = view.findViewById(R.id.card_summary)
        tvCountUnlocked = view.findViewById(R.id.tv_count_unlocked)
        tvCountBlocked = view.findViewById(R.id.tv_count_blocked)
        tvCountOther = view.findViewById(R.id.tv_count_other)

        layoutIpBar = view.findViewById(R.id.layout_ip_bar)
        tvOverviewFlag = view.findViewById(R.id.tv_overview_flag)
        location = view.findViewById(R.id.tv_overview_location)
        tvOverviewSummary = view.findViewById(R.id.tv_overview_summary)
        btnOverviewDetails = view.findViewById(R.id.btn_overview_details)

        chipGroupCategory = view.findViewById(R.id.chip_group_category)
        btnPinnedSettings = view.findViewById(R.id.btn_pinned_settings)
        btnRetestAll = view.findViewById(R.id.btn_retest_all)
        recyclerServices = view.findViewById(R.id.recycler_services)

        placePanelActions(view, toolbar)

        // Initialize Services
        serviceList.clear()
        serviceList.addAll(ServiceDiagnosticsManager.createInitialList())

        adapter = ServiceDiagnosticsAdapter(
            context = requireContext(),
            allItems = serviceList,
            onStatsChanged = { unlocked, blocked, other ->
                tvCountUnlocked.text = "$unlocked"
                tvCountBlocked.text = "$blocked"
                tvCountOther.text = "$other"
            },
            onItemClick = { item ->
                testSingleService(item)
            }
        )
        recyclerServices.layoutManager = LinearLayoutManager(requireContext())
        recyclerServices.adapter = adapter

        val categories = mapOf(
            R.id.chip_all to ServiceCategory.ALL, R.id.chip_ai to ServiceCategory.AI,
            R.id.chip_streaming to ServiceCategory.STREAMING, R.id.chip_social to ServiceCategory.SOCIAL,
            R.id.chip_gaming_dev to ServiceCategory.GAMING_DEV, R.id.chip_crypto to ServiceCategory.CRYPTO,
        )
        categories.forEach { (id, category) ->
            val chip = view.findViewById<android.widget.TextView>(id)
            val count = serviceList.count { category == ServiceCategory.ALL || it.category == category }
            val name = if (category == ServiceCategory.AI) "AI" else chip.text
            chip.text = "$name · $count"
        }

        view.findViewById<View>(R.id.diag_more).setOnClickListener { anchor ->
            val popup = PopupMenu(requireContext(), anchor)
            categories.keys.forEach { id ->
                popup.menu.add(0, id, 0, view.findViewById<TextView>(id).text)
            }
            popup.setOnMenuItemClickListener {
                chipGroupCategory.check(it.itemId)
                true
            }
            popup.show()
        }
        chipGroupCategory.setOnCheckedStateChangeListener { _, ids ->
            val id = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            adapter.filterByCategory(categories[id] ?: ServiceCategory.ALL)
            chipGroupCategory.findViewById<View>(id)?.revealInStrip()
            updateRetestLabel()
        }

        // IP Overview click listeners
        val openDetails = View.OnClickListener { showFullIpDetails() }
        layoutIpBar.setOnClickListener(openDetails)
        btnOverviewDetails.setOnClickListener(openDetails)

        // Pinned settings button
        btnPinnedSettings.setOnClickListener {
            val act = activity ?: return@setOnClickListener
            PinnedDiagnosticsBottomSheet.show(act) { newPinned ->
                startTestPinnedServices(newPinned)
            }
        }

        // Retest All
        btnRetestAll.setOnClickListener {
            startTestAllServices()
        }

        // Initial Load: Only test the 3 pinned services!
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var lastProfile: Long? = null
                while (isActive) {
                    val profile = activeProfileId()
                    if (profile != lastProfile) {
                        lastProfile = profile
                        loadIpOverview()
                    }
                    delay(1000)
                }
            }
        }
        startTestPinnedServices(DataStore.getPinnedDiagnostics())
    }

    private fun activeProfileId(): Long = DataStore.currentProfile.takeIf {
        DataStore.serviceState.connected && it == DataStore.selectedProxy
    } ?: 0L

    private fun loadIpOverview() {
        if (!DataStore.landingIpMode.automatic) {
            ipOverviewJob?.cancel()
            location.isVisible = false
            tvOverviewFlag.text = "🌐"
            tvOverviewSummary.setText(if (activeProfileId() > 0L) R.string.landing_tap_query else R.string.diagnostics_not_connected)
            return
        }
        val cached = LandingIpManager.getCachedInfo(expectedProfileId = activeProfileId())
        if (cached != null) {
            bindIpInfo(cached)
        } else {
            refreshIpOverview(force = false)
        }
    }

    private fun refreshIpOverview(force: Boolean) {
        ipOverviewJob?.cancel()
        location.isVisible = false
        val profileId = activeProfileId()
        if (profileId <= 0L) {
            tvOverviewFlag.text = "🌐"
            tvOverviewSummary.text = getString(R.string.diagnostics_not_connected)
            return
        }

        tvOverviewFlag.text = "🌐"
        tvOverviewSummary.text = getString(R.string.landing_ip_querying)

        ipOverviewJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = LandingIpManager.queryLandingIp(profileId, forceRefresh = force, manual = force)
                if (activeProfileId() != profileId) return@launch
                result.onSuccess { info ->
                    bindIpInfo(info)
                }.onFailure { err ->
                    tvOverviewFlag.text = "⚠️"
                    tvOverviewSummary.text = err.message ?: getString(R.string.msg_ip_failure)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (activeProfileId() != profileId) return@launch
                tvOverviewFlag.text = "⚠️"
                tvOverviewSummary.text = getString(R.string.msg_ip_failed)
            }
        }
    }

    private fun bindIpInfo(info: LandingIpInfo) {
        tvOverviewFlag.text = info.countryFlag.ifBlank { "🌐" }
        tvOverviewSummary.text = info.ip
        val region = info.locationText.removePrefix(info.countryFlag).trim()
        val type = requireContext().ipLabel(info.typeLabel.ifBlank { info.networkType })
        location.text = listOf(region, type).filter { it.isNotBlank() }.joinToString("\n")
        location.isVisible = location.text.isNotBlank()
    }

    private fun updateRetestLabel() {
        if (!btnRetestAll.isEnabled) return
        val id = chipGroupCategory.checkedChipId
        btnRetestAll.text = if (id == R.id.chip_all || id == View.NO_ID) {
            getString(R.string.diagnostics_retest_all)
        } else {
            getString(R.string.panel_test_scope, chipGroupCategory.findViewById<TextView>(id).text)
        }
    }

    private fun showFullIpDetails() {
        val cached = LandingIpManager.getCachedInfo(expectedProfileId = activeProfileId())
        val act = activity ?: return
        if (cached != null) {
            LandingIpBottomSheet.show(act, cached) {
                refreshIpOverview(force = true)
            }
        } else {
            refreshIpOverview(force = true)
            Toast.makeText(requireContext(), getString(R.string.landing_ip_querying), Toast.LENGTH_SHORT).show()
        }
    }

    private fun startTestPinnedServices(pinnedIds: List<String>) {
        if (!DataStore.serviceState.connected) {
            return
        }

        serviceList.filter { it.id in pinnedIds }.forEach { testSingleService(it) }
    }

    private fun startTestAllServices() {
        if (!DataStore.serviceState.connected) {
            Toast.makeText(requireContext(), R.string.diagnostics_not_connected, Toast.LENGTH_SHORT).show()
            return
        }
        if (testJob?.isActive == true) return
        val targets = adapter.getCurrentCategoryItems()
        testJob = viewLifecycleOwner.lifecycleScope.launch {
            btnRetestAll.isEnabled = false
            btnRetestAll.setText(R.string.panel_testing)
            try {
                coroutineScope {
                    targets.forEach { item -> launch { test(item) } }
                }
            } finally {
                if (view != null) {
                    btnRetestAll.isEnabled = true
                    updateRetestLabel()
                }
            }
        }
    }

    private fun testSingleService(item: ServiceStatusItem) {
        if (!DataStore.serviceState.connected) {
            Toast.makeText(requireContext(), R.string.diagnostics_not_connected, Toast.LENGTH_SHORT).show()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch { test(item) }
    }

    // Claim the row on the main thread before the test switches to IO.
    private suspend fun test(item: ServiceStatusItem) {
        if (item.state == ServiceTestState.TESTING) return
        item.state = ServiceTestState.TESTING
        scheduleServiceRefresh()
        try {
            ServiceDiagnosticsManager.testService(item)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            item.state = ServiceTestState.UNAVAILABLE
            item.subtitle = "-"
        }
        scheduleServiceRefresh()
    }

    override fun onDestroyView() {
        recyclerServices.removeCallbacks(refreshServices)
        refreshPending = false
        super.onDestroyView()
        testJob?.cancel()
        ipOverviewJob?.cancel()
    }
}
