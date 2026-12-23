package br.yoofree.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuspiciousBehaviorMonitorTest {
    private val zone = SuspiciousBehaviorMonitor.NormalizedZone(0.4f, 0.4f, 0.8f, 0.9f)

    @Test fun longStayProducesOneAlert() {
        val monitor = SuspiciousBehaviorMonitor(zone, longStayMillis = 10_000)
        assertTrue(monitor.observe(listOf(obs(1_000, 0.5f, 0.5f))).isEmpty())
        assertTrue(monitor.observe(listOf(obs(5_000, 0.5f, 0.5f))).isEmpty())
        assertTrue(monitor.observe(listOf(obs(9_000, 0.5f, 0.5f))).isEmpty())
        val alerts = monitor.observe(listOf(obs(11_000, 0.5f, 0.5f)))
        assertEquals(1, alerts.size)
        assertEquals(SuspiciousBehaviorMonitor.AlertType.LONG_STAY, alerts.single().type)
        assertTrue(monitor.observe(listOf(obs(12_000, 0.5f, 0.5f))).isEmpty())
    }

    @Test fun repeatedEntriesProduceAlert() {
        val monitor = SuspiciousBehaviorMonitor(zone, repeatedApproaches = 3)
        monitor.observe(listOf(obs(1_000, 0.1f, 0.1f)))
        monitor.observe(listOf(obs(2_000, 0.5f, 0.5f)))
        monitor.observe(listOf(obs(3_000, 0.1f, 0.1f)))
        monitor.observe(listOf(obs(4_000, 0.5f, 0.5f)))
        monitor.observe(listOf(obs(5_000, 0.1f, 0.1f)))
        val alerts = monitor.observe(listOf(obs(6_000, 0.5f, 0.5f)))
        assertEquals(SuspiciousBehaviorMonitor.AlertType.REPEATED_APPROACH, alerts.single().type)
    }

    @Test fun doesNotCountBriefTrackerLossAsContinuousPresence() {
        val monitor = SuspiciousBehaviorMonitor(zone, longStayMillis = 10_000)
        monitor.observe(listOf(obs(1_000, 0.5f, 0.5f)))
        assertTrue(monitor.observe(listOf(obs(20_000, 0.5f, 0.5f))).isEmpty())
    }


    @Test fun expiresPeopleWhenFramesContainNoDetections() {
        val monitor = SuspiciousBehaviorMonitor(zone)
        monitor.observe(listOf(obs(1_000, 0.5f, 0.5f)))
        monitor.advanceTime(12_001)
        // Reappearance starts a fresh identity state; it cannot inherit old stay time.
        assertTrue(monitor.observe(listOf(obs(12_002, 0.5f, 0.5f))).isEmpty())
    }

    private fun obs(time: Long, x: Float, y: Float) =
        SuspiciousBehaviorMonitor.Observation("person-1", x, y, time)
}
