package io.nekohasekai.sagernet.bg

import io.nekohasekai.sagernet.database.TrafficStatsDb
import org.json.JSONArray
import org.json.JSONObject

/**
 * Buffers per-tick traffic deltas in the :bg service process and persists them in batches to [TrafficStatsDb].
 * Also tracks current session breakdowns for instant "Current session" display without extra DB queries.
 */
object TrafficStatsRecorder {

    private const val FLUSH_INTERVAL_MS = 30_000L

    private var pendingDay = TrafficStatsDb.formatDay()
    private var pendingDaily = TrafficStatsDb.DailyDelta()
    private val pendingProfiles = HashMap<Long, TrafficStatsDb.ProfileDelta>()
    private val pendingApps = HashMap<String, TrafficStatsDb.AppDelta>()
    private val pendingHosts = HashMap<String, TrafficStatsDb.HostDelta>()
    private val pendingRules = HashMap<String, TrafficStatsDb.RuleDelta>()
    private val pendingHours = HashMap<Int, TrafficStatsDb.HourlyDelta>()

    private var sessionSummary = TrafficStatsDb.DailyDelta()
    private val sessionProfiles = HashMap<Long, TrafficStatsDb.ProfileDelta>()
    private val sessionApps = HashMap<String, TrafficStatsDb.AppDelta>()
    private var sessionDay = TrafficStatsDb.formatDay()

    private var lastFlushMs = 0L
    private var lastPruneDay = ""

    @Synchronized
    fun onSessionStart() {
        sessionSummary = TrafficStatsDb.DailyDelta()
        sessionProfiles.clear()
        sessionApps.clear()
        sessionDay = TrafficStatsDb.formatDay()
        lastFlushMs = System.currentTimeMillis()
    }

    @Synchronized
    fun recordTrafficDelta(proxyRx: Long, proxyTx: Long, directRx: Long, directTx: Long) {
        if (proxyRx <= 0L && proxyTx <= 0L && directRx <= 0L && directTx <= 0L) return
        rollDayIfNeeded()
        val pRx = proxyRx.coerceAtLeast(0L)
        val pTx = proxyTx.coerceAtLeast(0L)
        val dRx = directRx.coerceAtLeast(0L)
        val dTx = directTx.coerceAtLeast(0L)

        pendingDaily.proxyRx += pRx
        pendingDaily.proxyTx += pTx
        pendingDaily.directRx += dRx
        pendingDaily.directTx += dTx

        sessionSummary.proxyRx += pRx
        sessionSummary.proxyTx += pTx
        sessionSummary.directRx += dRx
        sessionSummary.directTx += dTx
    }

    @Synchronized
    fun recordProfileDelta(
        profileId: Long,
        profileName: String,
        profileType: String,
        rx: Long,
        tx: Long,
    ) {
        if (profileId <= 0L || (rx <= 0L && tx <= 0L)) return
        rollDayIfNeeded()
        val addRx = rx.coerceAtLeast(0L)
        val addTx = tx.coerceAtLeast(0L)

        val pending = pendingProfiles.getOrPut(profileId) {
            TrafficStatsDb.ProfileDelta(profileId, profileName, profileType)
        }
        if (profileName.isNotBlank()) pending.profileName = profileName
        if (profileType.isNotBlank()) pending.profileType = profileType
        pending.rx += addRx
        pending.tx += addTx

        val sess = sessionProfiles.getOrPut(profileId) {
            TrafficStatsDb.ProfileDelta(profileId, profileName, profileType)
        }
        if (profileName.isNotBlank()) sess.profileName = profileName
        if (profileType.isNotBlank()) sess.profileType = profileType
        sess.rx += addRx
        sess.tx += addTx
    }

    @Synchronized
    fun recordAppDeltasJson(json: String?) {
        if (json.isNullOrBlank()) return
        rollDayIfNeeded()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val pkg = obj.optString("packageName", "").trim()
            val uid = obj.optInt("uid", -1)
            val pRx = obj.optLong("proxyDown", 0L).coerceAtLeast(0L)
            val pTx = obj.optLong("proxyUp", 0L).coerceAtLeast(0L)
            val dRx = obj.optLong("directDown", 0L).coerceAtLeast(0L)
            val dTx = obj.optLong("directUp", 0L).coerceAtLeast(0L)
            if (pRx == 0L && pTx == 0L && dRx == 0L && dTx == 0L) continue

            val appKey = when {
                pkg.isNotEmpty() -> pkg
                uid >= 0 -> "uid:$uid"
                else -> "system"
            }

            val pending = pendingApps.getOrPut(appKey) {
                TrafficStatsDb.AppDelta(appKey, uid, pkg)
            }
            pending.proxyRx += pRx
            pending.proxyTx += pTx
            pending.directRx += dRx
            pending.directTx += dTx

            val sess = sessionApps.getOrPut(appKey) {
                TrafficStatsDb.AppDelta(appKey, uid, pkg)
            }
            sess.proxyRx += pRx
            sess.proxyTx += pTx
            sess.directRx += dRx
            sess.directTx += dTx
        }
    }

    @Synchronized
    fun recordToolboxDeltasJson(json: String?) {
        if (json.isNullOrBlank()) return
        rollDayIfNeeded()
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return
        root.optJSONArray("hosts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val host = obj.optString("host", "").trim()
                if (host.isEmpty()) continue
                val pRx = obj.optLong("proxyRx", 0L).coerceAtLeast(0L)
                val pTx = obj.optLong("proxyTx", 0L).coerceAtLeast(0L)
                val dRx = obj.optLong("directRx", 0L).coerceAtLeast(0L)
                val dTx = obj.optLong("directTx", 0L).coerceAtLeast(0L)
                val hits = obj.optLong("hits", 0L).coerceAtLeast(0L)
                if (pRx == 0L && pTx == 0L && dRx == 0L && dTx == 0L && hits == 0L) continue
                val pending = pendingHosts.getOrPut(host) { TrafficStatsDb.HostDelta(host) }
                pending.proxyRx += pRx
                pending.proxyTx += pTx
                pending.directRx += dRx
                pending.directTx += dTx
                pending.hits += hits
            }
        }
        root.optJSONArray("rules")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rule = obj.optString("rule", "").trim()
                if (rule.isEmpty()) continue
                val pRx = obj.optLong("proxyRx", 0L).coerceAtLeast(0L)
                val pTx = obj.optLong("proxyTx", 0L).coerceAtLeast(0L)
                val dRx = obj.optLong("directRx", 0L).coerceAtLeast(0L)
                val dTx = obj.optLong("directTx", 0L).coerceAtLeast(0L)
                val hits = obj.optLong("hits", 0L).coerceAtLeast(0L)
                if (pRx == 0L && pTx == 0L && dRx == 0L && dTx == 0L && hits == 0L) continue
                val pending = pendingRules.getOrPut(rule) { TrafficStatsDb.RuleDelta(rule) }
                pending.proxyRx += pRx
                pending.proxyTx += pTx
                pending.directRx += dRx
                pending.directTx += dTx
                pending.hits += hits
            }
        }
        val localHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY).coerceIn(0, 23)
        root.optJSONArray("hourly")?.let { arr ->
            var pRxSum = 0L
            var pTxSum = 0L
            var dRxSum = 0L
            var dTxSum = 0L
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                pRxSum += obj.optLong("proxyRx", 0L).coerceAtLeast(0L)
                pTxSum += obj.optLong("proxyTx", 0L).coerceAtLeast(0L)
                dRxSum += obj.optLong("directRx", 0L).coerceAtLeast(0L)
                dTxSum += obj.optLong("directTx", 0L).coerceAtLeast(0L)
            }
            if (pRxSum > 0L || pTxSum > 0L || dRxSum > 0L || dTxSum > 0L) {
                val pending = pendingHours.getOrPut(localHour) { TrafficStatsDb.HourlyDelta(localHour) }
                pending.proxyRx += pRxSum
                pending.proxyTx += pTxSum
                pending.directRx += dRxSum
                pending.directTx += dTxSum
            }
        }
    }

    fun flushToDb(force: Boolean = false, intervalMs: Long = FLUSH_INTERVAL_MS) {
        val snapshotDay: String
        val daily: TrafficStatsDb.DailyDelta
        val profiles: List<TrafficStatsDb.ProfileDelta>
        val apps: List<TrafficStatsDb.AppDelta>
        val hosts: List<TrafficStatsDb.HostDelta>
        val rules: List<TrafficStatsDb.RuleDelta>
        val hours: List<TrafficStatsDb.HourlyDelta>
        var needPrune = false

        synchronized(this) {
            val now = System.currentTimeMillis()
            if (!force && now - lastFlushMs < intervalMs) return
            lastFlushMs = now
            if (pendingDaily.isEmpty && pendingProfiles.isEmpty() && pendingApps.isEmpty() &&
                pendingHosts.isEmpty() && pendingRules.isEmpty() && pendingHours.isEmpty() &&
                lastPruneDay == pendingDay) return

            snapshotDay = pendingDay
            daily = pendingDaily
            profiles = pendingProfiles.values.toList()
            apps = pendingApps.values.toList()
            hosts = pendingHosts.values.toList()
            rules = pendingRules.values.toList()
            hours = pendingHours.values.toList()

            pendingDaily = TrafficStatsDb.DailyDelta()
            pendingProfiles.clear()
            pendingApps.clear()
            pendingHosts.clear()
            pendingRules.clear()
            pendingHours.clear()

            if (lastPruneDay != snapshotDay) {
                lastPruneDay = snapshotDay
                needPrune = true
            }
        }

        if (!daily.isEmpty || profiles.isNotEmpty() || apps.isNotEmpty()) {
            TrafficStatsDb.addBatch(snapshotDay, daily, profiles, apps)
        }
        if (hosts.isNotEmpty() || rules.isNotEmpty() || hours.isNotEmpty()) {
            TrafficStatsDb.addToolboxBatch(snapshotDay, hosts, rules, hours)
        }
        if (needPrune) {
            TrafficStatsDb.pruneOlderThanDays(90)
        }
    }

    @Synchronized
    fun removeProfile(profileId: Long) {
        if (profileId <= 0L) return
        pendingProfiles.remove(profileId)
        sessionProfiles.remove(profileId)
    }

    @Synchronized
    fun clearSession() {
        pendingDaily = TrafficStatsDb.DailyDelta()
        pendingProfiles.clear()
        pendingApps.clear()
        pendingHosts.clear()
        pendingRules.clear()
        pendingHours.clear()
        sessionSummary = TrafficStatsDb.DailyDelta()
        sessionProfiles.clear()
        sessionApps.clear()
        sessionDay = TrafficStatsDb.formatDay()
    }

    @Synchronized
    fun getPendingToolboxJson(): String {
        val root = JSONObject()
        root.put("day", pendingDay)
        val hArr = JSONArray()
        for (h in pendingHosts.values) {
            if (h.proxyRx + h.proxyTx + h.directRx + h.directTx + h.hits <= 0L) continue
            hArr.put(JSONObject().apply {
                put("host", h.host)
                put("proxyRx", h.proxyRx)
                put("proxyTx", h.proxyTx)
                put("directRx", h.directRx)
                put("directTx", h.directTx)
                put("hits", h.hits)
            })
        }
        root.put("hosts", hArr)
        val rArr = JSONArray()
        for (r in pendingRules.values) {
            if (r.proxyRx + r.proxyTx + r.directRx + r.directTx + r.hits <= 0L) continue
            rArr.put(JSONObject().apply {
                put("rule", r.rule)
                put("proxyRx", r.proxyRx)
                put("proxyTx", r.proxyTx)
                put("directRx", r.directRx)
                put("directTx", r.directTx)
                put("hits", r.hits)
            })
        }
        root.put("rules", rArr)
        val hrArr = JSONArray()
        for (hr in pendingHours.values) {
            if (hr.proxyRx + hr.proxyTx + hr.directRx + hr.directTx <= 0L) continue
            hrArr.put(JSONObject().apply {
                put("hour", hr.hour)
                put("proxyRx", hr.proxyRx)
                put("proxyTx", hr.proxyTx)
                put("directRx", hr.directRx)
                put("directTx", hr.directTx)
            })
        }
        root.put("hourly", hrArr)
        return root.toString()
    }

    @Synchronized
    fun getPendingJson(): String {
        return buildStatsJson(pendingDay, pendingDaily, pendingProfiles.values, pendingApps.values)
    }

    @Synchronized
    fun getSessionJson(): String {
        return buildStatsJson(sessionDay, sessionSummary, sessionProfiles.values, sessionApps.values)
    }

    private fun buildStatsJson(
        day: String,
        summary: TrafficStatsDb.DailyDelta,
        profiles: Collection<TrafficStatsDb.ProfileDelta>,
        apps: Collection<TrafficStatsDb.AppDelta>,
    ): String {
        val root = JSONObject()
        root.put("day", day)
        root.put("summary", JSONObject().apply {
            put("proxyRx", summary.proxyRx)
            put("proxyTx", summary.proxyTx)
            put("directRx", summary.directRx)
            put("directTx", summary.directTx)
        })
        val pArr = JSONArray()
        for (p in profiles) {
            if (p.rx + p.tx <= 0L) continue
            pArr.put(JSONObject().apply {
                put("profileId", p.profileId)
                put("profileName", p.profileName)
                put("profileType", p.profileType)
                put("rx", p.rx)
                put("tx", p.tx)
            })
        }
        root.put("profiles", pArr)

        val aArr = JSONArray()
        for (a in apps) {
            if (a.proxyRx + a.proxyTx + a.directRx + a.directTx <= 0L) continue
            aArr.put(JSONObject().apply {
                put("appKey", a.appKey)
                put("uid", a.uid)
                put("packageName", a.packageName)
                put("proxyRx", a.proxyRx)
                put("proxyTx", a.proxyTx)
                put("directRx", a.directRx)
                put("directTx", a.directTx)
            })
        }
        root.put("apps", aArr)
        return root.toString()
    }

    // All callers hold the recorder lock. A batch can touch hundreds of nodes in one second.
    private var lastDayCheckSecond = Long.MIN_VALUE

    private fun rollDayIfNeeded() {
        val now = System.currentTimeMillis()
        val second = now / 1000L
        if (second == lastDayCheckSecond) return
        val today = TrafficStatsDb.formatDay(now)
        lastDayCheckSecond = second
        if (today == pendingDay) return
        val oldDay = pendingDay
        val oldDaily = pendingDaily
        val oldProfiles = pendingProfiles.values.toList()
        val oldApps = pendingApps.values.toList()
        val oldHosts = pendingHosts.values.toList()
        val oldRules = pendingRules.values.toList()
        val oldHours = pendingHours.values.toList()
        pendingDay = today
        pendingDaily = TrafficStatsDb.DailyDelta()
        pendingProfiles.clear()
        pendingApps.clear()
        pendingHosts.clear()
        pendingRules.clear()
        pendingHours.clear()
        sessionDay = today
        if (!oldDaily.isEmpty || oldProfiles.isNotEmpty() || oldApps.isNotEmpty()) {
            TrafficStatsDb.addBatch(oldDay, oldDaily, oldProfiles, oldApps)
        }
        if (oldHosts.isNotEmpty() || oldRules.isNotEmpty() || oldHours.isNotEmpty()) {
            TrafficStatsDb.addToolboxBatch(oldDay, oldHosts, oldRules, oldHours)
        }
    }
}
