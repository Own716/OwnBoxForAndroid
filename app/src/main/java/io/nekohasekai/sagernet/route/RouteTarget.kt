package io.nekohasekai.sagernet.route

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.internal.BalancerMemberResolver
import io.nekohasekai.sagernet.ktx.app

internal data class RouteTarget(val name: String, val emptyGroup: Boolean) {
    companion object {
        // May query group members. Resolve once per referenced ID, off the UI thread.
        fun inspect(profile: ProxyEntity): RouteTarget {
            val bean = profile.balancerBean
            val empty = bean != null && BalancerMemberResolver.resolve(bean, selfId = profile.id).members.isEmpty()
            return RouteTarget(profile.displayName(), empty)
        }
    }
}

internal fun RuleEntity.referencesProfile() =
    outbound > 0 && RouteRuleEditor.needsOutbound(config, outbound)

internal class RouteTargetException(rule: RuleEntity, emptyGroup: String?) :
    IllegalStateException(
        if (emptyGroup == null) app.getString(
            R.string.route_target_missing, rule.id, rule.displayName().take(80), rule.outbound
        ) else app.getString(
            R.string.route_target_empty, rule.id, rule.displayName().take(80), emptyGroup.take(80)
        )
    ) {
    // The service callback only carries a String. Keep the stable database ID separate from
    // localized text and user-controlled names, including names containing delimiters.
    val serviceMessage = "$PREFIX${rule.id}] $message"

    companion object {
        private const val PREFIX = "[route#"

        fun decode(value: String): Pair<Long, String>? {
            if (!value.startsWith(PREFIX)) return null
            val end = value.indexOf("] ", PREFIX.length)
            if (end < 0) return null
            val id = value.substring(PREFIX.length, end).toLongOrNull() ?: return null
            if (id <= 0 || end + 2 == value.length) return null
            return id to value.substring(end + 2)
        }
    }
}
