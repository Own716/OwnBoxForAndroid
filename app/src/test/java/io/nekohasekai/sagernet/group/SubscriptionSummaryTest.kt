package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.R
import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionSummaryTest {
    @Test fun onlyReorderedNodesHaveChangesWithoutContentDetails() {
        assertEquals(R.string.group_order_changed, subscriptionSummary(12, hasDetails = false))
        assertEquals(R.string.group_no_difference, subscriptionSummary(0, hasDetails = false))
    }

    @Test fun keepContentChangesAndDuplicateOrRetentionDetails() {
        assertEquals(R.string.group_updated, subscriptionSummary(3, hasDetails = true))
        assertEquals(R.string.group_updated, subscriptionSummary(0, hasDetails = true))
    }
}
