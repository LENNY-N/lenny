package com.skilledservices.platform.marketplace.infrastructure.persistence

import com.skilledservices.platform.marketplace.application.ProviderInvitationResponseQuery
import com.skilledservices.platform.marketplace.application.ProviderInvitationResponseSummary
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Repository
class JdbcProviderInvitationResponseQuery(private val jdbc: NamedParameterJdbcTemplate) : ProviderInvitationResponseQuery {
    override fun summaries(providerIds: Set<UUID>, since: Instant): Map<UUID, ProviderInvitationResponseSummary> {
        if (providerIds.isEmpty()) return emptyMap()
        return jdbc.query(
            """
            select provider_id, count(*) as sample_size,
                   round(percentile_cont(0.5) within group (order by seconds))::bigint as median_seconds
            from (
                select i.provider_id, extract(epoch from min(e.occurred_at) - i.created_at) as seconds
                from invitations i join marketplace_activity_events e
                  on e.aggregate_id = i.id and e.aggregate_type = 'INVITATION'
                  and e.event_type in ('INVITATION_ACCEPTED', 'INVITATION_DECLINED')
                  and e.actor_id = i.provider_id and e.occurred_at >= i.created_at
                where i.provider_id in (:providerIds) and i.created_at >= :since
                group by i.id, i.provider_id, i.created_at
            ) response_times
            group by provider_id
            """.trimIndent(), mapOf("providerIds" to providerIds, "since" to since.atOffset(ZoneOffset.UTC)),
        ) { row, _ -> row.getObject("provider_id", UUID::class.java) to
            ProviderInvitationResponseSummary(row.getLong("sample_size"), row.getLong("median_seconds"))
        }.toMap()
    }
}
