package io.nekohasekai.sagernet.widget

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.attachSmoothPress
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.showSmooth
import io.nekohasekai.sagernet.utils.IpRiskCheckItem
import io.nekohasekai.sagernet.utils.IpRiskGroup
import io.nekohasekai.sagernet.utils.IpRiskReport
import io.nekohasekai.sagernet.utils.IpRiskSeverity
import io.nekohasekai.sagernet.utils.LandingIpInfo
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

object LandingIpBottomSheet {

    fun show(
        activity: Activity,
        initialInfo: LandingIpInfo,
        onRefresh: () -> Unit = {},
    ) {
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

        var anchoredSheet: View? = null
        var anchorListener: View.OnLayoutChangeListener? = null

        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            bottomSheet?.let { sheet ->
                sheet.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    val r = 24f * density
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                    setColor(sheetBgColor)
                }
                val behavior = runCatching { BottomSheetBehavior.from(sheet) }.getOrNull()
                val listener = View.OnLayoutChangeListener { v, _, _, _, bottom, _, _, _, _ ->
                    val parentH = (v.parent as? View)?.height ?: return@OnLayoutChangeListener
                    if (behavior?.state == BottomSheetBehavior.STATE_EXPANDED && parentH > 0 && bottom != parentH) {
                        ViewCompat.offsetTopAndBottom(v, parentH - bottom)
                    }
                }
                anchorListener?.let { prev -> anchoredSheet?.removeOnLayoutChangeListener(prev) }
                anchoredSheet = sheet
                anchorListener = listener
                sheet.addOnLayoutChangeListener(listener)
                sheet.post {
                    val parentH = (sheet.parent as? View)?.height ?: return@post
                    if (behavior?.state == BottomSheetBehavior.STATE_EXPANDED && parentH > 0 && sheet.bottom != parentH) {
                        ViewCompat.offsetTopAndBottom(sheet, parentH - sheet.bottom)
                    }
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
        val switchHideIp = view.findViewById<SwitchMaterial>(R.id.switch_hide_ip)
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

        val fallbackScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val sheetScope = (activity as? LifecycleOwner)?.lifecycleScope ?: fallbackScope
        dialog.setOnDismissListener {
            anchorListener?.let { l -> anchoredSheet?.removeOnLayoutChangeListener(l) }
            anchorListener = null
            anchoredSheet = null
            fallbackScope.cancel()
        }

        fun String?.cleanDisplayPart(): String {
            val v = this?.trim().orEmpty()
            return if (v.isEmpty() || v.equals("null", ignoreCase = true) || v.equals("n/a", ignoreCase = true)) {
                ""
            } else {
                v
            }
        }

        var activeIp = initialInfo.ip
        var currentBasicInfo: LandingIpInfo? = initialInfo
        var currentRiskReport: IpRiskReport? = LandingIpManager.getCachedRiskReport(initialInfo.ip)
        var isCustomIp = false
        var activeRiskJob: Job? = null
        var activeBasicJob: Job? = null

        fun createStyledPill(
            badgeSymbol: String,
            labelText: String,
            bgHex: String,
            borderHex: String,
            textHex: String,
            indicatorBgColor: Int,
            indicatorTextColor: Int,
            indicatorStrokeColor: Int?,
            boldLabel: Boolean,
        ): View {
            val pill = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val hPad = (10f * density).toInt()
                val vPad = (5f * density).toInt()
                setPadding(hPad, vPad, hPad, vPad)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 100f * density
                    setColor(Color.parseColor(bgHex))
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor(borderHex))
                }
            }

            val indicatorSize = (14f * density).toInt()
            val indicator = TextView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(indicatorSize, indicatorSize).apply {
                    marginEnd = (6f * density).toInt()
                }
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                setTypeface(null, Typeface.BOLD)
                text = badgeSymbol
                setTextColor(indicatorTextColor)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(indicatorBgColor)
                    if (indicatorStrokeColor != null) {
                        setStroke((1.5f * density).toInt().coerceAtLeast(1), indicatorStrokeColor)
                    }
                }
            }

            val label = TextView(activity).apply {
                text = labelText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor(textHex))
                if (boldLabel) setTypeface(null, Typeface.BOLD)
            }

            pill.addView(indicator)
            pill.addView(label)
            return pill
        }

        fun createCheckPill(item: IpRiskCheckItem): View {
            val isWarnStyle = item.group == IpRiskGroup.DATACENTER && item.hit == true
            val isDangerStyle = item.group != IpRiskGroup.DATACENTER && item.hit == true
            val isUnknown = item.hit == null
            val neutralTextHex = if (isNight) "#D1D5DB" else "#374151"

            return when {
                isWarnStyle -> createStyledPill(
                    badgeSymbol = "!",
                    labelText = item.label,
                    bgHex = if (isNight) "#382A14" else "#FEF3C7",
                    borderHex = if (isNight) "#78531D" else "#FDE68A",
                    textHex = if (isNight) "#FCD34D" else "#92400E",
                    indicatorBgColor = Color.parseColor("#D97706"),
                    indicatorTextColor = Color.WHITE,
                    indicatorStrokeColor = null,
                    boldLabel = true,
                )
                isDangerStyle -> createStyledPill(
                    badgeSymbol = "!",
                    labelText = item.label,
                    bgHex = if (isNight) "#3E181B" else "#FEE2E2",
                    borderHex = if (isNight) "#7F272E" else "#FECACA",
                    textHex = if (isNight) "#FCA5A5" else "#B91C1C",
                    indicatorBgColor = Color.parseColor("#DC2626"),
                    indicatorTextColor = Color.WHITE,
                    indicatorStrokeColor = null,
                    boldLabel = true,
                )
                isUnknown -> createStyledPill(
                    badgeSymbol = "?",
                    labelText = item.label,
                    bgHex = if (isNight) "#252930" else "#F3F4F6",
                    borderHex = if (isNight) "#363B44" else "#E5E7EB",
                    textHex = neutralTextHex,
                    indicatorBgColor = Color.parseColor(if (isNight) "#4B5563" else "#D1D5DB"),
                    indicatorTextColor = if (isNight) Color.WHITE else Color.parseColor("#4B5563"),
                    indicatorStrokeColor = null,
                    boldLabel = false,
                )
                else -> createStyledPill(
                    badgeSymbol = "",
                    labelText = item.label,
                    bgHex = if (isNight) "#252930" else "#F3F4F6",
                    borderHex = if (isNight) "#363B44" else "#E5E7EB",
                    textHex = neutralTextHex,
                    indicatorBgColor = Color.TRANSPARENT,
                    indicatorTextColor = Color.parseColor(neutralTextHex),
                    indicatorStrokeColor = Color.parseColor(neutralTextHex),
                    boldLabel = false,
                )
            }
        }

        fun createCleanNativePill(): View = createStyledPill(
            badgeSymbol = "✓",
            labelText = activity.getString(R.string.landing_ip_clean_native),
            bgHex = if (isNight) "#163324" else "#E8F7EE",
            borderHex = if (isNight) "#1F4D34" else "#BBF7D0",
            textHex = if (isNight) "#4ADE80" else "#15803D",
            indicatorBgColor = Color.parseColor("#16A34A"),
            indicatorTextColor = Color.WHITE,
            indicatorStrokeColor = null,
            boldLabel = true,
        )

        fun renderHeader() {
            val shouldMask = !isCustomIp && !DataStore.landingIpDetailRiskMode && DataStore.hideLandingIpAddress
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
            val report = currentRiskReport
            val basic = currentBasicInfo
            val unknownText = activity.getString(R.string.unknown)

            if (report != null) {
                val accent = Color.parseColor(report.severity.colorHex)
                val badgeBg = Color.parseColor(if (isNight) report.severity.badgeBgDarkHex else report.severity.badgeBgLightHex)
                tvFraudScoreValue.text = report.score.toString()
                tvFraudScoreValue.setTextColor(accent)
                tvRiskBadge.visibility = View.VISIBLE
                tvRiskBadge.text = report.severity.zhLabel
                tvRiskBadge.setTextColor(accent)
                tvRiskBadge.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 8f * density
                    setColor(badgeBg)
                }
                gaugeRiskScore.setScore(report.score, accent, cardBgColor)

                groupDcProxy.removeAllViews()
                groupBlacklists.removeAllViews()
                groupProxyTypes.removeAllViews()
                val isCleanNative = report.score < 30 &&
                    report.isBroadcastIp != true &&
                    report.checks.none { it.hit == true }
                if (isCleanNative) {
                    groupDcProxy.addView(createCleanNativePill())
                }
                for (item in report.checks) {
                    when (item.group) {
                        IpRiskGroup.DATACENTER -> if (!isCleanNative) groupDcProxy.addView(createCheckPill(item))
                        IpRiskGroup.BLACKLIST -> groupBlacklists.addView(createCheckPill(item))
                        IpRiskGroup.PROXY -> groupProxyTypes.addView(createCheckPill(item))
                    }
                }
                if (!isCleanNative) {
                    report.isBroadcastIp?.let { isBroadcast ->
                        val nativeOrBroadcastItem = if (isBroadcast) {
                            IpRiskCheckItem(
                                group = IpRiskGroup.DATACENTER,
                                key = "Broadcast IP",
                                label = activity.getString(R.string.landing_ip_broadcast_ip),
                                hit = true,
                            )
                        } else {
                            IpRiskCheckItem(
                                group = IpRiskGroup.DATACENTER,
                                key = "Native IP",
                                label = activity.getString(R.string.landing_ip_native_ip),
                                hit = false,
                            )
                        }
                        groupDcProxy.addView(createCheckPill(nativeOrBroadcastItem))
                    }
                }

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
                val fallbackScore = basic?.riskScore ?: 0
                val sev = when {
                    fallbackScore >= 90 -> IpRiskSeverity.VERY_HIGH
                    fallbackScore >= 60 -> IpRiskSeverity.HIGH
                    fallbackScore >= 30 -> IpRiskSeverity.MEDIUM
                    else -> IpRiskSeverity.LOW
                }
                val accent = Color.parseColor(sev.colorHex)
                tvFraudScoreValue.text = if (basic != null) basic.riskScore.toString() else "--"
                tvFraudScoreValue.setTextColor(if (basic != null) accent else primaryTextColor)
                tvRiskBadge.visibility = if (basic != null) View.VISIBLE else View.GONE
                tvRiskBadge.text = sev.zhLabel
                tvRiskBadge.setTextColor(accent)
                tvRiskBadge.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 8f * density
                    setColor(Color.parseColor(if (isNight) sev.badgeBgDarkHex else sev.badgeBgLightHex))
                }
                gaugeRiskScore.setScore(fallbackScore, accent, cardBgColor)

                groupDcProxy.removeAllViews()
                groupBlacklists.removeAllViews()
                groupProxyTypes.removeAllViews()
                val dcHit: Boolean? = basic?.isHosting
                listOf(
                    IpRiskCheckItem(IpRiskGroup.DATACENTER, "Datacenter", "数据中心", dcHit),
                    IpRiskCheckItem(IpRiskGroup.DATACENTER, "Residential Proxy", "住宅代理", null),
                ).forEach { groupDcProxy.addView(createCheckPill(it)) }
                listOf("Firehol", "IP2ProxyLite", "IPsum", "Spamhaus", "X4Bnet Spambot")
                    .forEach { groupBlacklists.addView(createCheckPill(IpRiskCheckItem(IpRiskGroup.BLACKLIST, it, it, null))) }
                listOf(
                    "Anonymizing VPN" to "匿名 VPN",
                    "Tor Exit Node" to "Tor 出口节点",
                    "Server" to "服务器",
                    "Public Proxy" to "公共代理",
                    "Web Proxy" to "Web 代理",
                    "Search Engine Robot" to "搜索引擎爬虫",
                ).forEach { (k, label) ->
                    val hit: Boolean? = when (k) {
                        "Anonymizing VPN" -> basic?.isVpn
                        "Tor Exit Node" -> basic?.isTor
                        "Public Proxy" -> basic?.isProxy
                        else -> null
                    }
                    groupProxyTypes.addView(createCheckPill(IpRiskCheckItem(IpRiskGroup.PROXY, k, label, hit)))
                }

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
                    basic?.source?.ifBlank { "Scamalytics" } ?: "Scamalytics",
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
            tvLevel.text = info.levelLabel.ifBlank { activity.getString(R.string.landing_ip_level_normal) }
            tvType.text = info.typeLabel.ifBlank { activity.getString(R.string.landing_ip_type_datacenter) }
            tvHitTag.text = info.hitTag.ifBlank { activity.getString(R.string.landing_ip_tag_none) }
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
            if (!forceRefresh) {
                LandingIpManager.getCachedRiskReport(targetIp)?.let { cached ->
                    currentRiskReport = cached
                    layoutRiskLoading.visibility = View.GONE
                    cardRiskError.visibility = View.GONE
                    bindRiskView()
                    return
                }
            }
            activeRiskJob?.cancel()
            layoutRiskLoading.visibility = View.VISIBLE
            cardRiskError.visibility = View.GONE
            activeRiskJob = sheetScope.launch {
                val res = LandingIpManager.queryIpRiskReport(
                    rawIp = targetIp,
                    isCurrentEgress = !isCustomIp,
                    forceRefresh = forceRefresh,
                )
                if (!dialog.isShowing || activeIp != targetIp) return@launch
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
                    if (currentRiskReport == null) {
                        cardRiskError.visibility = View.VISIBLE
                    } else {
                        Toast.makeText(activity, activity.getString(R.string.landing_ip_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        fun loadBasicForActiveIp(forceRefresh: Boolean = false) {
            val targetIp = activeIp
            activeBasicJob?.cancel()
            activeBasicJob = sheetScope.launch {
                val res = if (!isCustomIp && forceRefresh) {
                    LandingIpManager.queryLandingIp(DataStore.selectedProxy, forceRefresh = true)
                } else {
                    LandingIpManager.queryIpBasicDetail(targetIp, forceRefresh = forceRefresh)
                }
                if (!dialog.isShowing) return@launch
                res.onSuccess { info ->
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
            isCustomIp = input != initialInfo.ip
            activeIp = input
            currentBasicInfo = if (!isCustomIp) initialInfo else null
            currentRiskReport = LandingIpManager.getCachedRiskReport(input)
            renderHeader()
            bindRiskView()
            bindBasicView()
            loadBasicForActiveIp(forceRefresh = false)
            if (DataStore.landingIpDetailRiskMode) {
                loadRiskForActiveIp(forceRefresh = false)
            }
        }

        // Initial binding
        switchHideIp.isChecked = DataStore.hideLandingIpAddress
        switchHideIp.setOnCheckedChangeListener { _, isChecked ->
            DataStore.hideLandingIpAddress = isChecked
            renderHeader()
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
            activeIp = initialInfo.ip
            currentBasicInfo = LandingIpManager.getCachedInfo() ?: initialInfo
            currentRiskReport = LandingIpManager.getCachedRiskReport(activeIp)
            applyViewMode()
        }

        btnToggleMode.attachSmoothPress(isCompactButton = true)
        btnToggleMode.setOnClickListener {
            DataStore.landingIpDetailRiskMode = !DataStore.landingIpDetailRiskMode
            applyViewMode()
        }

        btnFraudInfo.attachSmoothPress(isCompactButton = true)
        btnFraudInfo.setOnClickListener {
            val note = currentRiskReport?.scoreBreakdownNote?.takeIf { it.isNotBlank() }
                ?: currentRiskReport?.analysisNote?.takeIf { it.isNotBlank() }
                ?: activity.getString(R.string.landing_ip_fraud_note_default)
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.landing_ip_fraud_note_title)
                .setMessage(note)
                .setPositiveButton(android.R.string.ok, null)
                .showSmooth()
        }

        btnRiskRetry.setOnClickListener { loadRiskForActiveIp(forceRefresh = true) }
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

        applyViewMode()
        dialog.showSmooth()

        if (!isCustomIp && DataStore.serviceState.connected) {
            sheetScope.launch {
                val liveResult = LandingIpManager.reverifyLiveEgress(DataStore.selectedProxy)
                if (!dialog.isShowing || isCustomIp) return@launch
                liveResult.onSuccess { freshInfo ->
                    currentBasicInfo = freshInfo
                    bindBasicView()
                    if (freshInfo.ip != activeIp) {
                        activeIp = freshInfo.ip
                        currentRiskReport = LandingIpManager.getCachedRiskReport(freshInfo.ip)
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
    }
}
