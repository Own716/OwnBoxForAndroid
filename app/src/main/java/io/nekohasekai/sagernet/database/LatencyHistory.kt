package io.nekohasekai.sagernet.database

import android.content.Context
import android.content.SharedPreferences
import io.nekohasekai.sagernet.bg.StrategySnapshot
import io.nekohasekai.sagernet.bg.StrategySnapshot.ErrorKind
import io.nekohasekai.sagernet.bg.proto.LatencyOutcome
import io.nekohasekai.sagernet.bg.proto.ProbeSample
import io.nekohasekai.sagernet.ktx.app
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * Keep the most recent result of each method separately from the single sortable Room row.
 * Never copy endpoint addresses, URLs or raw exceptions into test history.
 */
internal object LatencyHistory {
    private val prefs by lazy { app.getSharedPreferences("latency_history", Context.MODE_PRIVATE) }
    private fun prefix(profile: ProxyEntity) = "${profile.groupId}:${profile.id}:"

    private fun SharedPreferences.Editor.write(key: String, sample: ProbeSample) {
        val kind = StrategySnapshot.classifyError(sample.error.orEmpty())
        putString(key, JSONObject().put("at", sample.at).put("ms", sample.ms)
            .put("family", sample.family).put("error", kind.name).toString())
    }

    @Synchronized
    fun save(profile: ProxyEntity, viaTcpMenu: LatencyOutcome? = null) {
        val effective = viaTcpMenu?.finalSample ?: ProbeSample(
            ms = if (profile.status == 1) profile.ping else 0,
            error = profile.error,
        )
        if (profile.status != 1) profile.ping = 0
        val updated = SagerDatabase.proxyDao.updatePingResult(profile.id, profile.status, profile.ping, profile.error)
        if (updated == 0) return
        val key = prefix(profile)
        prefs.edit().apply {
            viaTcpMenu?.tcp?.let { write(key + "tcp", it) }
            if (viaTcpMenu == null || viaTcpMenu.url != null) write(key + "url", effective)
            if (viaTcpMenu?.url != null && effective.ms > 0) putInt(key + "verified", effective.ms)
            else remove(key + "verified")
        }.apply()
        DataStore.recordProfileTestTimestamp(profile.id, effective.at)
    }

    fun label(profile: ProxyEntity, normal: String): String {
        if (profile.status != 1 || profile.ping <= 0) return normal
        return if (prefs.getInt(prefix(profile) + "verified", 0) == profile.ping) {
            "${profile.ping} ms · URL"
        } else normal
    }

    fun details(context: Context, profile: ProxyEntity): String? {
        if (profile.status <= 0) return null
        val key = prefix(profile)
        val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
        val entries = listOf("tcp" to "TCP Ping", "url" to "URLTest").mapNotNull { (method, title) ->
            val raw = prefs.getString(key + method, null) ?: return@mapNotNull null
            runCatching {
                val data = JSONObject(raw)
                val at = data.getLong("at")
                val ms = data.getInt("ms")
                val family = data.optString("family").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                val result = if (ms > 0) "$ms ms" else {
                    val kind = ErrorKind.valueOf(data.getString("error"))
                    StrategySnapshot.formatErrorKind(context, kind)
                }
                at to "$title$family · $result\n${format.format(Date(at))}"
            }.getOrNull()
        }
        return entries.sortedByDescending { it.first }.joinToString("\n\n") { it.second }
            .takeIf { it.isNotBlank() }
    }

    @Synchronized
    fun clear(groupId: Long? = null) {
        val edit = prefs.edit()
        if (groupId == null) edit.clear()
        else prefs.all.keys.filter { it.startsWith("$groupId:") }.forEach { edit.remove(it) }
        edit.apply()
    }

    @Synchronized
    fun remove(groupId: Long, ids: Collection<Long>) {
        val edit = prefs.edit()
        for (id in ids) {
            val key = "$groupId:$id:"
            edit.remove(key + "tcp").remove(key + "url").remove(key + "verified")
        }
        edit.apply()
    }
}
