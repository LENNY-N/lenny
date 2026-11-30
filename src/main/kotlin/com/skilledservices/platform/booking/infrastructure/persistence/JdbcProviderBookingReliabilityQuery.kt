package com.skilledservices.platform.booking.infrastructure.persistence

import com.skilledservices.platform.booking.application.ProviderBookingReliability
import com.skilledservices.platform.booking.application.ProviderBookingReliabilityQuery
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
class JdbcProviderBookingReliabilityQuery(private val jdbc: NamedParameterJdbcTemplate) : ProviderBookingReliabilityQuery {
    override fun summaries(providerIds: Set<UUID>): Map<UUID, ProviderBookingReliability> {
        if (providerIds.isEmpty()) return emptyMap()
        return jdbc.query(
            """
            select provider_id, count(*) filter (where status = 'COMPLETED') as completed, count(*) as concluded
            from bookings
            where provider_id in (:providerIds)
              and (status = 'COMPLETED' or (status = 'CANCELLED' and cancellation_actor_id = provider_id))
            group by provider_id
            """.trimIndent(),
            mapOf("providerIds" to providerIds),
        ) { row, _ ->
            row.getObject("provider_id", UUID::class.java) to ProviderBookingReliability(
                row.getLong("completed"), row.getLong("concluded"),
            )
        }.toMap()
    }
}
