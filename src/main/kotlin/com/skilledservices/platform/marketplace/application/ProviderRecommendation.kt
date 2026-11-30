package com.skilledservices.platform.marketplace.application

import com.skilledservices.platform.booking.application.ProviderBookingReliability
import java.math.BigDecimal
import java.math.RoundingMode

private const val NEUTRAL_SCORE = 0.5
private const val MIN_FULL_WEIGHT_REVIEWS = 5L
private const val MIN_RELIABILITY_BOOKINGS = 5L

data class ProviderRecommendation(
    val matchScore: BigDecimal,
    val locationPoints: BigDecimal,
    val ratingPoints: BigDecimal,
    val experiencePoints: BigDecimal,
    val pricePoints: BigDecimal,
    val reliabilityPoints: BigDecimal,
)

internal fun scoreProvider(
    fullAreaMatch: Boolean,
    averageRating: Double?,
    ratingCount: Long,
    experienceYears: Int,
    startingRate: BigDecimal?,
    budgetMax: BigDecimal?,
    reliability: ProviderBookingReliability?,
): ProviderRecommendation {
    val location = weightedPoints(if (fullAreaMatch) 1.0 else 0.8, 30)
    val rating = weightedPoints(averageRating?.let {
        val confidence = ratingCount.coerceIn(0, MIN_FULL_WEIGHT_REVIEWS).toDouble() / MIN_FULL_WEIGHT_REVIEWS
        NEUTRAL_SCORE + confidence * (it / 5 - NEUTRAL_SCORE)
    }, 25)
    val experience = weightedPoints(experienceYears / 10.0, 20)
    val price = weightedPoints(
        if (budgetMax != null && startingRate != null) {
            if (startingRate <= budgetMax) 1.0 else budgetMax.divide(startingRate, 8, RoundingMode.HALF_UP).toDouble()
        } else null,
        15,
    )
    val reliabilityPoints = weightedPoints(
        reliability?.let {
            // Blend small samples with the neutral baseline until five eligible bookings are concluded.
            val missingBookings = (MIN_RELIABILITY_BOOKINGS - it.concluded).coerceAtLeast(0)
            (it.completed + missingBookings * NEUTRAL_SCORE) / (it.concluded + missingBookings)
        },
        10,
    )
    return ProviderRecommendation(
        location + rating + experience + price + reliabilityPoints,
        location, rating, experience, price, reliabilityPoints,
    )
}

private fun weightedPoints(normalized: Double?, weight: Int): BigDecimal =
    BigDecimal.valueOf((normalized ?: NEUTRAL_SCORE).coerceIn(0.0, 1.0))
        .multiply(BigDecimal.valueOf(weight.toLong()))
        .setScale(2, RoundingMode.HALF_UP)
