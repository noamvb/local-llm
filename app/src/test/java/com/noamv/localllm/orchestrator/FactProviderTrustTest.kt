package com.noamv.localllm.orchestrator

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import com.noamv.localllm.contract.v2.AggregateQuery
import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.MetricId
import com.noamv.localllm.contract.v2.QueryPeriod
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FactProviderTrustTest {
    private var binds = 0
    private val context: Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            binds++
            return false
        }
    }
    private val query = AggregateQuery(
        sources = listOf(AppSource.CANNSHEET),
        metrics = listOf(MetricId.CANNSHEET_CONSUMPTION_COUNT),
        period = QueryPeriod.ExplicitDates("2026-01-01", "2026-01-02"),
    )

    @Test
    fun `an untrusted provider is never bound and counts as a failed read`() = runTest {
        val result = FactProviderClient(context, isTrustedProvider = { false })
            .queryFacts(AppSource.CANNSHEET, query)

        assertEquals(0, binds)
        assertTrue(result.revision in FactProviderClient.FAILED_READ_REVISIONS)
    }

    @Test
    fun `a trusted provider that cannot be bound counts as a failed read`() = runTest {
        val result = FactProviderClient(context, isTrustedProvider = { true })
            .queryFacts(AppSource.CANNSHEET, query)

        assertEquals(1, binds)
        assertTrue(result.revision in FactProviderClient.FAILED_READ_REVISIONS)
    }
}
