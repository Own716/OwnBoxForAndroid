package io.nekohasekai.sagernet.widget

import io.nekohasekai.sagernet.ui.ipLabel
import io.nekohasekai.sagernet.ui.ipCheckText
import io.nekohasekai.sagernet.ui.ipBlacklistSummary
import io.nekohasekai.sagernet.ui.ipBreakdown
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.database.LandingIpMode
import io.nekohasekai.sagernet.ui.applyLandingIpMode
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.attachSmoothPress
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.showSmooth
import io.nekohasekai.sagernet.utils.IpRiskCheckItem
import io.nekohasekai.sagernet.utils.IpRiskGroup
import io.nekohasekai.sagernet.utils.IpRiskReport
import io.nekohasekai.sagernet.utils.IpRiskParser
import io.nekohasekai.sagernet.utils.IpRiskSeverity
import io.nekohasekai.sagernet.utils.LandingIpInfo
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

object LandingIpBottomSheet {

    fun show(
        activity: Activity,
        initialInfo: LandingIpInfo?,
        onRefresh: () -> Unit = {},
    ): BottomSheetDialog {
        val profileId = DataStore.currentProfile
        val leafId = DataStore.activeLeafProfileId
        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.layout_landing_ip_details, null)
        dialog.setContentView(view)

        val maxSheetHeight = (activity.resources.displayMetrics.heightPixels * 0.86f).toInt()
        runCatching {
            dialog.behavior.isFitToContents = true
            dialog.behavior.skipCollapsed = true
            dialog.behavior.maxHeight = maxSheetHeight
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }

        val density = activity.resources.displayMetrics.density
        val isNight = Theme.usingNightMode(activity)
        val isBlack = Theme.isBlackTheme(activity)

        val sheetBgColor = when {
            isBlack -> Color.parseColor("#0B0B0D")
            isNight -> Color.parseColor("#141619")
            else -> Color.parseColor("#F5F6F8")
        }
        val cardBgColor = when {
            isBlack -> Color.parseColor("#151618")
            isNight -> Color.parseColor("#1D2025")
            else -> Color.parseColor("#FFFFFF")
        }
        val strokeColor = when {
            isBlack -> Color.parseColor("#2A2B30")
            isNight -> Color.parseColor("#2E333B")
            else -> Color.parseColor("#E3E6EC")
        }
        val primaryTextColor = if (isNight) Color.parseColor("#F3F4F6") else Color.parseColor("#181A1F")
        val secondaryTextColor = if (isNight) Color.parseColor("#9CA3AF") else Color.parseColor("#6B7280")
        val iconCircleBgColor = if (isNight) Color.parseColor("#262B33") else Color.parseColor("#EDF2F7")

        // BottomSheetBehavior anchors both the compact loading state and the expanded content.
        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            bottomSheet?.let { sheet ->
                sheet.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    val r = 24f * density
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                    setColor(sheetBgColor)
                }
            }
        }

        // Apply surface, card, stroke, and text colors cleanly
        view.findViewById<View>(R.id.icon_ip_circle)?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(iconCircleBgColor)
        }
        listOf(
            R.id.card_ip_header,
            R.id.card_risk_error,
            R.id.card_fraud_score,
            R.id.card_risk_checks,
            R.id.card_geo_operator,
            R.id.card_basic_info,
            R.id.card_network,
            R.id.card_other,
        ).forEach { id ->
            view.findViewById<MaterialCardView>(id)?.apply {
                setCardBackgroundColor(cardBgColor)
                this.strokeColor = strokeColor
            }
        }
        listOf(
            R.id.divider_basic_1,
            R.id.divider_basic_2,
            R.id.divider_basic_3,
            R.id.divider_network_1,
            R.id.divider_network_2,
        ).forEach { id ->
            view.findViewById<View>(id)?.setBackgroundColor(strokeColor)
        }

        val tvTitle = view.findViewById<TextView>(R.id.tv_title)
        val layoutIpDisplay = view.findViewById<View>(R.id.layout_ip_display)
        val layoutIpEdit = view.findViewById<View>(R.id.layout_ip_edit)
        val tvIpAddress = view.findViewById<TextView>(R.id.tv_ip_address)
        val btnEditIp = view.findViewById<ImageView>(R.id.btn_edit_ip)
        val etCustomIp = view.findViewById<EditText>(R.id.et_custom_ip)
        val btnConfirmIp = view.findViewById<ImageView>(R.id.btn_confirm_ip)
        val btnCancelEditIp = view.findViewById<ImageView>(R.id.btn_cancel_edit_ip)
        val btnResetIp = view.findViewById<ImageView>(R.id.btn_reset_ip)
        val btnToggleMode = view.findViewById<ImageView>(R.id.btn_toggle_mode)

        val containerRiskMode = view.findViewById<View>(R.id.container_risk_mode)
        val containerBasicMode = view.findViewById<View>(R.id.container_basic_mode)
        val layoutRiskLoading = view.findViewById<View>(R.id.layout_risk_loading)
        val cardRiskError = view.findViewById<View>(R.id.card_risk_error)
        val btnRiskRetry = view.findViewById<MaterialButton>(R.id.btn_risk_retry)

        val btnFraudInfo = view.findViewById<ImageView>(R.id.btn_fraud_info)
        val tvFraudLabel = view.findViewById<TextView>(R.id.tv_label_fraud_score)
        val tvFraudScoreValue = view.findViewById<TextView>(R.id.tv_fraud_score_value)
        val tvFraudScoreMax = view.findViewById<TextView>(R.id.tv_fraud_score_max)
        val tvRiskBadge = view.findViewById<TextView>(R.id.tv_risk_badge)
        val gaugeRiskScore = view.findViewById<RiskScoreGaugeView>(R.id.gauge_risk_score)

        val groupDcProxy = view.findViewById<ChipGroup>(R.id.group_dc_proxy)
        val groupBlacklists = view.findViewById<ChipGroup>(R.id.group_blacklists)
        val groupProxyTypes = view.findViewById<ChipGroup>(R.id.group_proxy_types)

        val tvRiskCountry = view.findViewById<TextView>(R.id.tv_risk_country)
        val tvRiskCity = view.findViewById<TextView>(R.id.tv_risk_city)
        val tvRiskOrgAsn = view.findViewById<TextView>(R.id.tv_risk_org_asn)
        val tvRiskIsp = view.findViewById<TextView>(R.id.tv_risk_isp)
        val btnRiskRefresh = view.findViewById<TextView>(R.id.btn_risk_refresh)
        val tvRiskSource = view.findViewById<TextView>(R.id.tv_risk_source)

        val tvBasicLocation = view.findViewById<TextView>(R.id.tv_basic_location)
        val tvLevel = view.findViewById<TextView>(R.id.tv_level)
        val tvType = view.findViewById<TextView>(R.id.tv_type)
        val tvHitTag = view.findViewById<TextView>(R.id.tv_hit_tag)
        val tvOrg = view.findViewById<TextView>(R.id.tv_org)
        val tvAsn = view.findViewById<TextView>(R.id.tv_asn)
        val tvSource = view.findViewById<TextView>(R.id.tv_source)
        val modeSummary = view.findViewById<TextView>(R.id.landing_mode_summary)
        val btnBasicRefresh = view.findViewById<TextView>(R.id.btn_basic_refresh)

        listOf(
            tvTitle, tvIpAddress, tvFraudScoreValue, tvRiskCountry, tvRiskCity,
            tvRiskOrgAsn, tvRiskIsp, tvBasicLocation, tvType, tvHitTag, tvOrg, tvAsn, tvSource,
            view.findViewById<TextView>(R.id.tv_label_hide_ip),
        ).forEach { it?.setTextColor(primaryTextColor) }
        etCustomIp.setTextColor(primaryTextColor)
        etCustomIp.setHintTextColor(secondaryTextColor)

        listOf(
            R.id.tv_label_ip_address,
            R.id.tv_label_fraud_score,
            R.id.tv_fraud_score_max,
            R.id.tv_gauge_low,
            R.id.tv_gauge_high,
            R.id.tv_section_dc_proxy,
            R.id.tv_section_blacklists,
            R.id.tv_section_proxy_types,
            R.id.tv_label_country_region,
            R.id.tv_label_province_city,
            R.id.tv_label_org_asn,
            R.id.tv_label_carrier,
            R.id.tv_risk_source,
            R.id.tv_label_basic_location,
            R.id.tv_label_level,
            R.id.tv_label_type,
            R.id.tv_label_hit_tag,
            R.id.tv_label_org,
            R.id.tv_label_asn,
            R.id.tv_label_source,
            R.id.tv_basic_disclaimer,
            R.id.tv_risk_loading,
            R.id.tv_risk_error,
        ).forEach { id ->
            view.findViewById<TextView>(id)?.setTextColor(secondaryTextColor)
        }

        val ownerJob = (activity as? LifecycleOwner)?.lifecycleScope?.coroutineContext?.get(Job)
        val sheetScope = CoroutineScope(Dispatchers.Main + SupervisorJob(ownerJob))
        dialog.setOnDismissListener {
            sheetScope.cancel()
        }

        fun String?.cleanDisplayPart(): String {
            val v = this?.trim().orEmpty()
            return if (v.isEmpty() || v.equals("null", ignoreCase = true) || v.equals("n/a", ignoreCase = true)) {
                ""
            } else {
                v
            }
        }

        var exitInfo = initialInfo
        var activeIp = initialInfo?.ip.orEmpty()
        var currentBasicInfo: LandingIpInfo? = initialInfo
        var currentRiskReport: IpRiskReport? = initialInfo?.let { LandingIpManager.getCachedRiskReport(it.ip, true) }
        var isCustomIp = false
        var activeRiskJob: Job? = null
        var activeBasicJob: Job? = null

        fun createStyledPill(
            label: String,
            bgHex: String,
            borderHex: String,
            textHex: String,
            bold: Boolean = false,
        ): TextView = TextView(activity).apply {
            val hPad = (10f * density).toInt()
            val vPad = (5f * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(textHex))
            if (bold) setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 100f * density
                setColor(Color.parseColor(bgHex))
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor(borderHex))
            }
        }

        fun neutralPill(label: String) = createStyledPill(
            label, if (isNight) "#252930" else "#F3F4F6", if (isNight) "#363B44" else "#E5E7EB",
            if (isNight) "#D1D5DB" else "#374151",
        )

        fun warningPill(label: String) = createStyledPill(
            label, if (isNight) "#382A14" else "#FEF3C7", if (isNight) "#78531D" else "#FDE68A",
            if (isNight) "#FCD34D" else "#92400E", bold = true,
        )

        fun createCheckPill(item: IpRiskCheckItem): View {
            val label = activity.ipCheckText(item, compact = true)
            val pill = when {
                item.hit != true -> neutralPill(label)
                item.group == IpRiskGroup.DATACENTER -> warningPill(label)
                else -> createStyledPill(
                    label, if (isNight) "#3E181B" else "#FEE2E2", if (isNight) "#7F272E" else "#FECACA",
                    if (isNight) "#FCA5A5" else "#B91C1C", bold = true,
                )
            }
            pill.contentDescription = activity.ipCheckText(item)
            return pill
        }

        fun createNativePill() = createStyledPill(
            activity.getString(R.string.landing_ip_native_ip),
            if (isNight) "#163324" else "#E8F7EE", if (isNight) "#1F4D34" else "#BBF7D0",
            if (isNight) "#4ADE80" else "#15803D", bold = true,
        )

        fun renderHeader() {
            val shouldMask = !isCustomIp && !DataStore.landingIpDetailRiskMode && !DataStore.showLandingIp
            val basic = currentBasicInfo
            tvIpAddress.text = if (shouldMask && basic != null) basic.getMaskedIp() else activeIp
            btnResetIp.visibility = if (isCustomIp) View.VISIBLE else View.GONE
            if (!DataStore.landingIpDetailRiskMode && basic != null) {
                when (basic.levelLabel) {
                    "优" -> tvIpAddress.setTextColor(Color.parseColor("#10B981"))
                    "风险" -> tvIpAddress.setTextColor(Color.parseColor("#EF4444"))
                    else -> tvIpAddress.setTextColor(primaryTextColor)
                }
            } else {
                tvIpAddress.setTextColor(primaryTextColor)
            }
        }

        fun bindRiskView() {
            val report = currentRiskReport?.takeIf { it.ip == activeIp }
            val basic = currentBasicInfo?.takeIf { it.ip == activeIp }
            val unknownText = activity.getString(R.string.unknown)
            val rating = report?.displayRating
            val visibility = if (rating == null) View.GONE else View.VISIBLE
            tvFraudScoreMax.visibility = visibility
            tvRiskBadge.visibility = visibility
            gaugeRiskScore.visibility = visibility
            view.findViewById<View>(R.id.tv_gauge_low).visibility = visibility
            view.findViewById<View>(R.id.tv_gauge_high).visibility = visibility
            tvFraudScoreValue.text = rating?.value?.toString() ?: "—"
            tvFraudScoreValue.setTextColor(primaryTextColor)
            tvFraudLabel.setText(R.string.landing_ip_fraud_score)
            if (rating != null) {
                val label = if (rating.isFraud) R.string.landing_ip_fraud_score else R.string.toolbox_ip_lookup_risk_score
                tvFraudLabel.text = activity.getString(label) + " · " + rating.source
                val severity = rating.severity
                val accent = Color.parseColor(severity.colorHex)
                tvFraudScoreValue.setTextColor(accent)
                tvRiskBadge.setText(when (severity) {
                    IpRiskSeverity.LOW -> R.string.landing_ip_risk_low
                    IpRiskSeverity.MEDIUM -> R.string.landing_ip_risk_medium
                    IpRiskSeverity.HIGH -> R.string.landing_ip_risk_high
                    IpRiskSeverity.VERY_HIGH -> R.string.landing_ip_risk_very_high
                })
                tvRiskBadge.setTextColor(accent)
                tvRiskBadge.background = GradientDrawable().apply {
                    cornerRadius = 8f * density
                    setColor(Color.parseColor(if (isNight) severity.badgeBgDarkHex else severity.badgeBgLightHex))
                }
                gaugeRiskScore.setScore(rating.value, accent, cardBgColor)
            }

            if (report?.hasConflictingResults == true) {
                tvFraudLabel.append("\n" + activity.getString(R.string.ip_report_disagreement))
            }
            groupDcProxy.removeAllViews()
            groupBlacklists.removeAllViews()
            groupProxyTypes.removeAllViews()
            val blacklistTitle = activity.getString(R.string.landing_ip_section_blacklists)
            view.findViewById<TextView>(R.id.tv_section_blacklists).text = if (report == null) blacklistTitle
                else blacklistTitle + " · " + activity.ipBlacklistSummary(report.blacklistChecks)
            if (report?.isBroadcastIp == false) groupDcProxy.addView(createNativePill())
            if (report?.isBroadcastIp == true) {
                groupDcProxy.addView(warningPill(activity.getString(R.string.landing_ip_broadcast_ip)))
            }
            report?.isResidentialIp?.let { residential ->
                val label = if (residential) R.string.panel_ip_residential else R.string.panel_ip_non_residential
                groupDcProxy.addView(neutralPill(activity.getString(label) + " · " + report.residentialSource))
            }
            for (item in report?.checks ?: IpRiskParser.emptyChecks()) {
                val container = when (item.group) {
                    IpRiskGroup.DATACENTER -> groupDcProxy
                    IpRiskGroup.BLACKLIST -> groupBlacklists
                    IpRiskGroup.PROXY -> groupProxyTypes
                }
                container.addView(createCheckPill(item))
            }
            if (report != null) {
                val flag = report.countryFlag.ifBlank { basic?.countryFlag.orEmpty() }
                val country = report.country.cleanDisplayPart()
                    .ifBlank { basic?.country.cleanDisplayPart() }
                    .ifBlank { unknownText }
                tvRiskCountry.text = listOf(flag, country).filter { it.isNotBlank() }.joinToString(" ")
                val cityDisplay = listOf(report.region.cleanDisplayPart(), report.city.cleanDisplayPart())
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" · ")
                    .ifBlank {
                        listOf(basic?.region.cleanDisplayPart(), basic?.city.cleanDisplayPart())
                            .filter { it.isNotBlank() }
                            .distinct()
                            .joinToString(" · ")
                    }
                    .ifBlank { unknownText }
                tvRiskCity.text = cityDisplay

                val orgText = report.org.cleanDisplayPart().ifBlank { basic?.org.cleanDisplayPart() }
                val asnText = report.asn.cleanDisplayPart().ifBlank { basic?.asn.cleanDisplayPart() }
                tvRiskOrgAsn.text = listOf(orgText, asnText)
                    .filter { it.isNotBlank() && it != unknownText }
                    .joinToString(" · ")
                    .ifBlank { unknownText }
                tvRiskIsp.text = report.isp.cleanDisplayPart()
                    .ifBlank { basic?.isp.cleanDisplayPart() }
                    .ifBlank { unknownText }
                tvRiskSource.text = activity.getString(R.string.landing_ip_source_prefix, report.source)
            } else {
                val flag = basic?.countryFlag.orEmpty()
                val country = basic?.country.orEmpty().ifBlank { unknownText }
                tvRiskCountry.text = listOf(flag, country).filter { it.isNotBlank() }.joinToString(" ")
                tvRiskCity.text = listOfNotNull(basic?.region, basic?.city)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" · ")
                    .ifBlank { unknownText }
                tvRiskOrgAsn.text = listOfNotNull(basic?.org, basic?.asn)
                    .filter { it.isNotBlank() && it != unknownText }
                    .joinToString(" · ")
                    .ifBlank { unknownText }
                tvRiskIsp.text = basic?.isp.orEmpty().ifBlank { unknownText }
                tvRiskSource.text = activity.getString(
                    R.string.landing_ip_source_prefix,
                    basic?.source?.ifBlank { unknownText } ?: unknownText,
                )
            }
        }

        fun bindBasicView() {
            val info = currentBasicInfo
            val unknownText = activity.getString(R.string.unknown)
            if (info == null) {
                tvBasicLocation.text = unknownText
                tvLevel.text = unknownText
                tvType.text = unknownText
                tvHitTag.text = unknownText
                tvOrg.text = unknownText
                tvAsn.text = unknownText
                tvSource.text = unknownText
                return
            }
            tvBasicLocation.text = info.locationText.ifBlank { unknownText }
            tvLevel.text = activity.ipLabel(info.levelLabel).ifBlank { unknownText }
            tvType.text = activity.ipLabel(info.typeLabel).ifBlank { unknownText }
            tvHitTag.text = activity.ipLabel(info.hitTag).ifBlank { unknownText }
            tvOrg.text = info.org.ifBlank { unknownText }
            tvAsn.text = info.asn.ifBlank { unknownText }
            tvSource.text = info.source.ifBlank { unknownText }

            when (info.levelLabel) {
                "优" -> tvLevel.setTextColor(Color.parseColor("#10B981"))
                "风险" -> tvLevel.setTextColor(Color.parseColor("#EF4444"))
                else -> tvLevel.setTextColor(primaryTextColor)
            }
        }

        fun loadRiskForActiveIp(forceRefresh: Boolean = false) {
            val targetIp = activeIp
            val custom = isCustomIp
            activeRiskJob?.cancel()
            if (!forceRefresh) {
                LandingIpManager.getCachedRiskReport(targetIp, !isCustomIp)?.let { cached ->
                    currentRiskReport = cached
                    layoutRiskLoading.visibility = View.GONE
                    cardRiskError.visibility = View.GONE
                    bindRiskView()
                    return
                }
            }
            currentRiskReport = null
            bindRiskView()
            layoutRiskLoading.visibility = View.VISIBLE
            cardRiskError.visibility = View.GONE
            activeRiskJob = sheetScope.launch {
                val res = LandingIpManager.queryIpRiskReport(
                    rawIp = targetIp,
                    isCurrentEgress = !custom,
                    forceRefresh = forceRefresh,
                )
                if (!dialog.isShowing || activeIp != targetIp || custom != isCustomIp) return@launch
                layoutRiskLoading.visibility = View.GONE
                res.onSuccess { report ->
                    currentRiskReport = report
                    cardRiskError.visibility = View.GONE
                    bindRiskView()
                    renderHeader()
                    if (!isCustomIp && report.countryCode.isNotBlank()) {
                        onRefresh()
                    }
                }.onFailure {
                    cardRiskError.visibility = View.VISIBLE
                }
            }
        }

        fun loadBasicForActiveIp(forceRefresh: Boolean = false) {
            val targetIp = activeIp
            activeBasicJob?.cancel()
            val custom = isCustomIp
            if (forceRefresh) activeRiskJob?.cancel()
            activeBasicJob = sheetScope.launch {
                val res = if (!custom && forceRefresh) {
                    LandingIpManager.queryLandingIp(DataStore.selectedProxy, forceRefresh = true, manual = true)
                } else {
                    LandingIpManager.queryIpBasicDetail(targetIp, forceRefresh = forceRefresh)
                }
                if (!dialog.isShowing || targetIp != activeIp || custom != isCustomIp) return@launch
                res.onSuccess { info ->
                    if (activeIp != info.ip) currentRiskReport = LandingIpManager.getCachedRiskReport(info.ip, !isCustomIp)
                    activeIp = info.ip
                    currentBasicInfo = info
                    renderHeader()
                    bindBasicView()
                    if (DataStore.landingIpDetailRiskMode) {
                        bindRiskView()
                        loadRiskForActiveIp(forceRefresh = forceRefresh)
                    }
                    if (!isCustomIp) {
                        onRefresh()
                    }
                }.onFailure {
                    if (forceRefresh) {
                        layoutRiskLoading.visibility = View.GONE
                        Toast.makeText(activity, activity.getString(R.string.landing_ip_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        fun applyViewMode() {
            val isRiskMode = DataStore.landingIpDetailRiskMode
            containerRiskMode.visibility = if (isRiskMode) View.VISIBLE else View.GONE
            containerBasicMode.visibility = if (isRiskMode) View.GONE else View.VISIBLE
            renderHeader()
            if (isRiskMode) {
                bindRiskView()
                loadRiskForActiveIp(forceRefresh = false)
            } else {
                bindBasicView()
                if (currentBasicInfo == null) {
                    loadBasicForActiveIp(forceRefresh = false)
                }
            }
        }

        fun setEditing(editing: Boolean) {
            layoutIpDisplay.visibility = if (editing) View.GONE else View.VISIBLE
            layoutIpEdit.visibility = if (editing) View.VISIBLE else View.GONE
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            if (editing) {
                etCustomIp.setText(activeIp)
                etCustomIp.setSelection(etCustomIp.text.length)
                etCustomIp.requestFocus()
                etCustomIp.post { imm?.showSoftInput(etCustomIp, InputMethodManager.SHOW_IMPLICIT) }
            } else {
                etCustomIp.clearFocus()
                imm?.hideSoftInputFromWindow(etCustomIp.windowToken, 0)
            }
        }

        fun submitCustomIp() {
            val input = etCustomIp.text?.toString()?.trim().orEmpty()
            if (input.isEmpty() || !input.isIpAddress()) {
                Toast.makeText(activity, activity.getString(R.string.landing_ip_invalid_input), Toast.LENGTH_SHORT).show()
                return
            }
            setEditing(false)
            activeRiskJob?.cancel()
            isCustomIp = true
            activeIp = input
            currentBasicInfo = null
            currentRiskReport = LandingIpManager.getCachedRiskReport(input, !isCustomIp)
            renderHeader()
            bindRiskView()
            bindBasicView()
            if (DataStore.landingIpDetailRiskMode) {
                loadRiskForActiveIp(forceRefresh = false)
            } else {
                loadBasicForActiveIp(forceRefresh = false)
            }
        }

        val labels = activity.resources.getStringArray(R.array.landing_ip_modes)
        modeSummary.setTextColor(secondaryTextColor)
        modeSummary.text = labels[DataStore.landingIpMode.ordinal]
        val modeCard = view.findViewById<View>(R.id.card_other)
        modeCard.setOnClickListener {
            androidx.appcompat.widget.PopupMenu(activity, it).apply {
                labels.forEachIndexed { i, label -> menu.add(0, i, i, label) }
                menu.setGroupCheckable(0, true, true)
                menu.getItem(DataStore.landingIpMode.ordinal).isChecked = true
                setOnMenuItemClickListener { item ->
                    val mode = LandingIpMode.entries[item.itemId]
                    activity.applyLandingIpMode(mode)
                    modeSummary.text = labels[mode.ordinal]
                    renderHeader()
                    onRefresh()
                    true
                }
                show()
            }
        }

        tvIpAddress.setOnClickListener {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("IP", activeIp))
            Toast.makeText(activity, activity.getString(R.string.copy_success), Toast.LENGTH_SHORT).show()
        }

        btnEditIp.attachSmoothPress(isCompactButton = true)
        btnEditIp.setOnClickListener { setEditing(true) }
        btnCancelEditIp.setOnClickListener { setEditing(false) }
        btnConfirmIp.setOnClickListener { submitCustomIp() }
        etCustomIp.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                submitCustomIp()
                true
            } else {
                false
            }
        }

        btnResetIp.attachSmoothPress(isCompactButton = true)
        btnResetIp.setOnClickListener {
            setEditing(false)
            isCustomIp = false
            activeBasicJob?.cancel()
            activeRiskJob?.cancel()
            val current = LandingIpManager.getCachedInfo(profileId) ?: exitInfo ?: return@setOnClickListener
            activeIp = current.ip
            currentBasicInfo = current
            currentRiskReport = LandingIpManager.getCachedRiskReport(activeIp, true)
            applyViewMode()
        }

        btnToggleMode.attachSmoothPress(isCompactButton = true)
        btnToggleMode.setOnClickListener {
            DataStore.landingIpDetailRiskMode = !DataStore.landingIpDetailRiskMode
            applyViewMode()
        }

        btnFraudInfo.attachSmoothPress(isCompactButton = true)
        btnFraudInfo.setOnClickListener {
            val note = currentRiskReport?.let { activity.ipBreakdown(it) }
                ?: activity.getString(R.string.ip_report_explanation)
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.landing_ip_fraud_note_title)
                .setMessage(note)
                .setPositiveButton(android.R.string.ok, null)
                .showSmooth()
        }

        // Use the existing sheet for cold starts too, so a failed lookup can be retried
        // without a second long press. No request runs until the user opens the sheet.
        fun loadExit() {
            if (activeBasicJob?.isActive == true) return
            fun stillCurrent() = DataStore.serviceState.connected && profileId > 0L &&
                profileId == DataStore.currentProfile && profileId == DataStore.selectedProxy &&
                leafId == DataStore.activeLeafProfileId

            val details = listOf(
                R.id.card_ip_header, R.id.card_fraud_score, R.id.card_risk_checks,
                R.id.card_geo_operator, R.id.risk_footer,
            )
            details.forEach { view.findViewById<View>(it).visibility = View.GONE }
            containerBasicMode.visibility = View.GONE
            containerRiskMode.visibility = View.VISIBLE
            val loadingText = view.findViewById<TextView>(R.id.tv_risk_loading)
            val errorText = view.findViewById<TextView>(R.id.tv_risk_error)
            loadingText.setText(R.string.landing_ip_querying)
            errorText.setText(R.string.landing_ip_failed)
            layoutRiskLoading.visibility = View.VISIBLE
            cardRiskError.visibility = View.GONE
            activeBasicJob = sheetScope.launch {
                // Share a pending homepage lookup instead of aborting and restarting it.
                withTimeoutOrNull(10_000L) {
                    while (LandingIpManager.isCurrentlyQuerying() && stillCurrent()) delay(100)
                }
                if (!isActive || !dialog.isShowing) return@launch
                if (!stillCurrent()) {
                    dialog.dismiss()
                    return@launch
                }
                val info = LandingIpManager.queryLandingIp(profileId, manual = true).getOrNull()
                if (!isActive || !dialog.isShowing) return@launch
                if (!stillCurrent()) {
                    dialog.dismiss()
                    return@launch
                }
                layoutRiskLoading.visibility = View.GONE
                if (info == null) {
                    cardRiskError.visibility = View.VISIBLE
                    return@launch
                }
                loadingText.setText(R.string.landing_ip_risk_loading)
                errorText.setText(R.string.landing_ip_risk_failed)
                details.forEach { view.findViewById<View>(it).visibility = View.VISIBLE }
                exitInfo = info
                activeIp = info.ip
                currentBasicInfo = info
                currentRiskReport = LandingIpManager.getCachedRiskReport(info.ip, true)
                applyViewMode()
                onRefresh()
            }
        }

        btnRiskRetry.setOnClickListener {
            if (exitInfo == null) loadExit() else loadRiskForActiveIp(forceRefresh = true)
        }
        btnRiskRefresh.setOnClickListener {
            if (isCustomIp) {
                loadRiskForActiveIp(forceRefresh = true)
            } else {
                loadBasicForActiveIp(forceRefresh = true)
            }
        }
        btnBasicRefresh.setOnClickListener {
            loadBasicForActiveIp(forceRefresh = true)
        }

        if (initialInfo == null) loadExit() else applyViewMode()
        dialog.showSmooth()

        if (initialInfo != null && DataStore.landingIpMode.automatic && DataStore.serviceState.connected) {
            sheetScope.launch {
                val liveResult = LandingIpManager.reverifyLiveEgress(profileId)
                if (!dialog.isShowing || isCustomIp) return@launch
                liveResult.onSuccess { freshInfo ->
                    currentBasicInfo = freshInfo
                    bindBasicView()
                    if (freshInfo.ip != activeIp) {
                        activeIp = freshInfo.ip
                        currentRiskReport = LandingIpManager.getCachedRiskReport(freshInfo.ip, true)
                        renderHeader()
                        if (DataStore.landingIpDetailRiskMode) {
                            bindRiskView()
                            loadRiskForActiveIp(forceRefresh = false)
                        }
                        onRefresh()
                    }
                }
            }
        }
        return dialog
    }
}
