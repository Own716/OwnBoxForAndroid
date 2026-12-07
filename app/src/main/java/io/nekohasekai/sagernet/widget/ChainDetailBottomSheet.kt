package io.nekohasekai.sagernet.widget

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.ActiveOutboundTracker
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.attachSmoothPress
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.showSmooth
import io.nekohasekai.sagernet.utils.ChainDisplayHelper
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.Protocols.getProtocolColor
import kotlin.math.roundToInt

/**
 * Read-only bottom sheet displaying a chain proxy's full hop topology in traffic order.
 */
object ChainDetailBottomSheet {

    fun show(
        activity: Activity,
        chainEntity: ProxyEntity,
        isConnected: Boolean,
        onEditClick: (() -> Unit)? = null,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = BottomSheetDialog(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).roundToInt()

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
        val handleColor = if (isNight) Color.parseColor("#3E4450") else Color.parseColor("#CBD5E1")
        val accentColor = activity.getProtocolColor(ProxyEntity.TYPE_CHAIN)
        val okGreen = if (isNight) Color.parseColor("#34D399") else Color.parseColor("#059669")
        val warnAmber = if (isNight) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
        val errorRed = if (isNight) Color.parseColor("#F87171") else Color.parseColor("#DC2626")

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dp(18), dp(10), dp(18), dp(18))
        }

        val handleView = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(handleColor)
            }
        }
        root.addView(handleView)

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val titleText = TextView(activity).apply {
            text = chainEntity.displayName().ifBlank { activity.getString(R.string.chain_detail_title) }
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(titleText)

        if (isConnected) {
            val readOnlyBadge = TextView(activity).apply {
                text = activity.getString(R.string.chain_detail_connected_readonly)
                setTextColor(okGreen)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(ColorUtils.setAlphaComponent(okGreen, (255 * 0.14).toInt()))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = dp(8)
                }
            }
            headerRow.addView(readOnlyBadge)
        }
        root.addView(headerRow)

        val subtitleText = TextView(activity).apply {
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            }
            visibility = View.GONE
        }
        root.addView(subtitleText)

        val contentContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val loadingSpinner = ProgressBar(activity).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(20)
                bottomMargin = dp(20)
            }
        }
        contentContainer.addView(loadingSpinner)

        val scrollView = NestedScrollView(activity).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            addView(contentContainer)
        }
        root.addView(scrollView)

        val footerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(14)
            }
        }

        if (!isConnected && onEditClick != null) {
            val editButton = MaterialButton(
                activity,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle,
            ).apply {
                text = activity.getString(R.string.chain_detail_edit_chain)
                setTextColor(accentColor)
                this.strokeColor = android.content.res.ColorStateList.valueOf(
                    ColorUtils.setAlphaComponent(accentColor, (255 * 0.45).toInt())
                )
                cornerRadius = dp(12)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = dp(8)
                }
                attachSmoothPress(isCompactButton = true)
                setOnClickListener {
                    dialog.dismiss()
                    onEditClick()
                }
            }
            footerRow.addView(editButton)
        }

        val closeButton = MaterialButton(activity).apply {
            text = activity.getString(R.string.chain_detail_close)
            cornerRadius = dp(12)
            setBackgroundColor(accentColor)
            setTextColor(Color.WHITE)
            attachSmoothPress(isCompactButton = true)
            setOnClickListener { dialog.dismiss() }
        }
        footerRow.addView(closeButton)
        root.addView(footerRow)

        dialog.setContentView(root)
        val maxSheetHeight = (activity.resources.displayMetrics.heightPixels * 0.85f).toInt()
        runCatching {
            dialog.behavior.isFitToContents = true
            dialog.behavior.skipCollapsed = true
            dialog.behavior.maxHeight = maxSheetHeight
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }

        var anchoredSheet: View? = null
        var anchorListener: View.OnLayoutChangeListener? = null
        val sheetScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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

        dialog.setOnDismissListener {
            sheetScope.cancel()
            anchorListener?.let { prev -> anchoredSheet?.removeOnLayoutChangeListener(prev) }
            anchoredSheet = null
            anchorListener = null
        }

        dialog.showSmooth()

        sheetScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                loadSnapshot(activity, chainEntity, isConnected)
            }
            if (!dialog.isShowing) return@launch

            contentContainer.removeAllViews()

            if (snapshot.hops.isEmpty()) {
                subtitleText.visibility = View.GONE
                val emptyText = TextView(activity).apply {
                    text = activity.getString(R.string.chain_detail_empty)
                    setTextColor(secondaryTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(24), dp(12), dp(24))
                }
                contentContainer.addView(emptyText)
                return@launch
            }

            subtitleText.text = activity.getString(R.string.chain_detail_subtitle_hops, snapshot.hops.size)
            subtitleText.visibility = View.VISIBLE

            if (snapshot.hasMissing || snapshot.hasCycle) {
                val warnColor = if (snapshot.hasMissing) errorRed else warnAmber
                val warnCard = MaterialCardView(activity).apply {
                    setCardBackgroundColor(ColorUtils.setAlphaComponent(warnColor, (255 * 0.10).toInt()))
                    this.strokeColor = ColorUtils.setAlphaComponent(warnColor, (255 * 0.35).toInt())
                    strokeWidth = dp(1)
                    radius = dp(12).toFloat()
                    cardElevation = 0f
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = dp(10)
                    }
                }
                val warnMsg = buildList {
                    if (snapshot.hasMissing) add(activity.getString(R.string.chain_detail_warning_missing))
                    if (snapshot.hasCycle) add(activity.getString(R.string.chain_detail_warning_cycle))
                }.joinToString("\n")
                val warnTv = TextView(activity).apply {
                    text = warnMsg
                    setTextColor(warnColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                warnCard.addView(warnTv)
                contentContainer.addView(warnCard)
            }

            var relayIndex = 0
            snapshot.hops.forEachIndexed { index, hop ->
                if (index > 0) {
                    val arrowView = TextView(activity).apply {
                        text = "↓"
                        setTextColor(secondaryTextColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setTypeface(null, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            topMargin = dp(2)
                            bottomMargin = dp(2)
                        }
                    }
                    contentContainer.addView(arrowView)
                }

                if (hop.role == ChainDisplayHelper.ChainHopRole.MIDDLE) {
                    relayIndex++
                }

                val hopCard = MaterialCardView(activity).apply {
                    setCardBackgroundColor(cardBgColor)
                    this.strokeColor = if (hop.missing || hop.cyclic) {
                        ColorUtils.setAlphaComponent(errorRed, (255 * 0.45).toInt())
                    } else {
                        strokeColor
                    }
                    strokeWidth = dp(1)
                    radius = dp(14).toFloat()
                    cardElevation = 0f
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }

                val cardBody = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                }

                val metaRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }

                val roleLabel = when (hop.role) {
                    ChainDisplayHelper.ChainHopRole.ENTRY -> activity.getString(R.string.chain_hop_entry)
                    ChainDisplayHelper.ChainHopRole.MIDDLE -> activity.getString(R.string.chain_hop_middle, relayIndex)
                    ChainDisplayHelper.ChainHopRole.EXIT -> activity.getString(R.string.chain_hop_exit)
                    ChainDisplayHelper.ChainHopRole.SINGLE -> activity.getString(R.string.chain_hop_single)
                }
                val roleColor = when {
                    hop.missing || hop.cyclic -> errorRed
                    hop.role == ChainDisplayHelper.ChainHopRole.EXIT -> okGreen
                    else -> accentColor
                }
                val rolePill = TextView(activity).apply {
                    text = roleLabel
                    setTextColor(roleColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(7), dp(2), dp(7), dp(2))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(6).toFloat()
                        setColor(ColorUtils.setAlphaComponent(roleColor, (255 * 0.13).toInt()))
                    }
                }
                metaRow.addView(rolePill)

                if (hop.protocolLabel.isNotBlank()) {
                    val protoColor = if (hop.protocolTypeInt >= 0) {
                        activity.getProtocolColor(hop.protocolTypeInt)
                    } else {
                        secondaryTextColor
                    }
                    val protoPill = TextView(activity).apply {
                        text = hop.protocolLabel
                        setTextColor(protoColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTypeface(null, Typeface.BOLD)
                        setPadding(dp(7), dp(2), dp(7), dp(2))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(6).toFloat()
                            setColor(ColorUtils.setAlphaComponent(protoColor, (255 * 0.12).toInt()))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            marginStart = dp(6)
                        }
                    }
                    metaRow.addView(protoPill)
                }

                val spacer = View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
                }
                metaRow.addView(spacer)

                if (!hop.missing && !hop.cyclic && hop.status == 1 && hop.ping > 0) {
                    val pingColor = when {
                        hop.ping < 180 -> okGreen
                        hop.ping < 400 -> warnAmber
                        else -> errorRed
                    }
                    val pingText = TextView(activity).apply {
                        text = activity.getString(R.string.available, hop.ping)
                        setTextColor(pingColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTypeface(null, Typeface.BOLD)
                    }
                    metaRow.addView(pingText)
                }

                cardBody.addView(metaRow)

                val nameTv = TextView(activity).apply {
                    text = hop.name
                    setTextColor(if (hop.missing || hop.cyclic) errorRed else primaryTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 4
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(6)
                    }
                }
                cardBody.addView(nameTv)

                val subParts = ArrayList<String>()
                if (hop.groupName.isNotBlank()) subParts.add(hop.groupName)
                val activeLeaf = hop.activeLeafName?.takeIf { it.isNotBlank() }
                if (activeLeaf != null) {
                    subParts.add(activity.getString(R.string.chain_detail_active_leaf, activeLeaf))
                }
                if (subParts.isNotEmpty()) {
                    val subTv = TextView(activity).apply {
                        text = subParts.joinToString(" · ")
                        setTextColor(if (activeLeaf != null) okGreen else secondaryTextColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            topMargin = dp(3)
                        }
                    }
                    cardBody.addView(subTv)
                }

                hopCard.addView(cardBody)
                contentContainer.addView(hopCard)
            }
        }
    }

    private fun loadSnapshot(
        activity: Activity,
        chainEntity: ProxyEntity,
        isConnected: Boolean,
    ): ChainDisplayHelper.ChainSnapshot {
        val rawIds = chainEntity.chainBean?.proxies
            ?: (chainEntity.requireBean() as? ChainBean)?.proxies
            ?: emptyList()
        if (rawIds.isEmpty()) {
            return ChainDisplayHelper.ChainSnapshot(
                chainId = chainEntity.id,
                hops = emptyList(),
                hasMissing = false,
                hasCycle = false,
            )
        }

        val groupNames = runCatching {
            SagerDatabase.groupDao.allGroups().associate { it.id to it.displayName() }
        }.getOrDefault(emptyMap())

        val nodeMap = ChainDisplayHelper.collectReferencedIds(
            chains = listOf(chainEntity.id to rawIds),
        ) { batchIds ->
            val entities = ArrayList<ProxyEntity>()
            batchIds.distinct().chunked(500).forEach { chunk ->
                runCatching {
                    entities.addAll(SagerDatabase.proxyDao.getEntities(chunk))
                }
            }
            entities.associate { entity ->
                val nested = if (entity.type == ProxyEntity.TYPE_CHAIN) {
                    entity.chainBean?.proxies ?: (entity.requireBean() as? ChainBean)?.proxies
                } else {
                    null
                }
                entity.id to ChainDisplayHelper.ChainNodeMeta(
                    id = entity.id,
                    name = entity.displayName(),
                    type = entity.type,
                    protocolLabel = entity.displayType(),
                    groupId = entity.groupId,
                    groupName = groupNames[entity.groupId].orEmpty(),
                    ping = entity.ping,
                    status = entity.status,
                    nestedChainProxies = nested,
                )
            }
        }

        val activeBalancerId = runCatching { DataStore.activeBalancerId }.getOrDefault(0L)
        val liveLeafName = if (isConnected) {
            runCatching { DataStore.activeLeafProfileName }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: ActiveOutboundTracker.activeLeafProfileName.takeIf { it.isNotBlank() }
        } else {
            null
        }

        return ChainDisplayHelper.resolveHops(
            chainId = chainEntity.id,
            rawProxyIds = rawIds,
            nodeLookup = { nodeMap[it] },
            activeBalancerLeafLookup = { balancerId ->
                if (!isConnected) {
                    null
                } else if (activeBalancerId == 0L || activeBalancerId == balancerId) {
                    liveLeafName
                } else {
                    null
                }
            },
            balancerTypeInt = ProxyEntity.TYPE_BALANCER,
            chainTypeInt = ProxyEntity.TYPE_CHAIN,
            missingLabel = activity.getString(R.string.chain_hop_missing),
            cycleLabel = activity.getString(R.string.chain_hop_cycle),
        )
    }
}
