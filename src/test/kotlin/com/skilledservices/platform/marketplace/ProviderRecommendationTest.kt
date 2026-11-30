package com.skilledservices.platform.marketplace

import com.skilledservices.platform.booking.application.ProviderBookingReliability
import com.skilledservices.platform.marketplace.application.scoreProvider
import java.math.BigDecimal
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ProviderRecommendationTest {
    @Test
    fun `weighted points match the example and add up to the score`() {
        val score = scoreProvider(false, 4.5, 10, 6, BigDecimal("1000"), BigDecimal("900"), ProviderBookingReliability(19, 20))
        assertEquals(BigDecimal("24.00"), score.locationPoints)
        assertEquals(BigDecimal("22.50"), score.ratingPoints)
        assertEquals(BigDecimal("12.00"), score.experiencePoints)
        assertEquals(BigDecimal("13.50"), score.pricePoints)
        assertEquals(BigDecimal("9.50"), score.reliabilityPoints)
        assertEquals(BigDecimal("81.50"), score.matchScore)
    }

    @Test
    fun `caps experience and awards full points for prices within budget`() {
        val score = scoreProvider(true, 5.0, 5, 25, BigDecimal("500"), BigDecimal("750"), ProviderBookingReliability(5, 5))
        assertEquals(BigDecimal("100.00"), score.matchScore)
    }

    @Test
    fun `missing signals receive neutral points while zero experience remains zero`() {
        val score = scoreProvider(true, null, 0, 0, null, BigDecimal("500"), null)
        assertEquals(BigDecimal("12.50"), score.ratingPoints)
        assertEquals(BigDecimal("7.50"), score.pricePoints)
        assertEquals(BigDecimal("5.00"), score.reliabilityPoints)
        assertEquals(BigDecimal("0.00"), score.experiencePoints)
        val withoutBudget = scoreProvider(true, null, 0, 0, BigDecimal("500"), null, null)
        assertEquals(BigDecimal("7.50"), withoutBudget.pricePoints)
    }

    @Test
    fun `early reviews have limited influence and five reviews use the observed average`() {
        val cases = listOf(
            Triple(1.0, 1L, "11.00"),
            Triple(5.0, 1L, "15.00"),
            Triple(5.0, 4L, "22.50"),
            Triple(5.0, 5L, "25.00"),
            Triple(1.0, 5L, "5.00"),
            Triple(4.5, 20L, "22.50"),
        )
        cases.forEach { (average, count, expected) ->
            val score = scoreProvider(true, average, count, 0, null, null, null)
            assertEquals(BigDecimal(expected), score.ratingPoints)
        }
    }

    @Test
    fun `small booking samples blend toward neutral and five bookings use the observed rate`() {
        val cases = listOf(
            Triple(0L, 0L, "5.00"),
            Triple(0L, 1L, "4.00"),
            Triple(1L, 1L, "6.00"),
            Triple(3L, 4L, "7.00"),
            Triple(3L, 5L, "6.00"),
            Triple(0L, 5L, "0.00"),
        )
        cases.forEach { (completed, concluded, expected) ->
            val history = ProviderBookingReliability(completed, concluded)
            assertEquals(BigDecimal(expected), scoreProvider(true, null, 0, 0, null, null, history).reliabilityPoints)
        }
    }
}
