package com.skilledservices.platform.profiles.infrastructure.persistence

import com.skilledservices.platform.profiles.domain.VerificationUploadObject
import com.skilledservices.platform.profiles.domain.VerificationUploadState
import com.skilledservices.platform.profiles.domain.VerificationUploadRecoveryStore
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Repository
class JdbcVerificationUploadRecoveryStore(private val jdbc: NamedParameterJdbcTemplate) : VerificationUploadRecoveryStore {
    private val uploadObject = RowMapper { result, _ ->
        VerificationUploadObject(
            result.getObject("object_id", UUID::class.java),
            result.getObject("verification_id", UUID::class.java),
            VerificationUploadState.valueOf(result.getString("write_state")),
        )
    }

    override fun add(objects: List<VerificationUploadObject>, retryAt: Instant) {
        val params = objects.map {
            mapOf("id" to it.objectId, "verification" to it.verificationId, "retryAt" to Timestamp.from(retryAt))
        }.toTypedArray()
        jdbc.batchUpdate(
            "insert into verification_upload_recovery (object_id, verification_id, retry_at) values (:id, :verification, :retryAt)",
            params,
        )
    }

    override fun lockByIds(ids: List<UUID>): List<VerificationUploadObject> = jdbc.query(
        "select object_id, verification_id, write_state from verification_upload_recovery where object_id in (:ids) order by object_id for update",
        mapOf("ids" to ids),
        uploadObject,
    )

    override fun lockDue(now: Instant): List<VerificationUploadObject> = jdbc.query(
        """
        select object_id, verification_id, write_state from verification_upload_recovery where retry_at <= :now
        order by retry_at, object_id limit 10 for update skip locked
        """.trimIndent(),
        mapOf("now" to Timestamp.from(now)),
        uploadObject,
    )

    override fun remove(ids: List<UUID>) {
        jdbc.update("delete from verification_upload_recovery where object_id in (:ids)", mapOf("ids" to ids))
    }

    override fun defer(id: UUID, retryAt: Instant, state: VerificationUploadState) {
        jdbc.update(
            "update verification_upload_recovery set retry_at = :retryAt, write_state = :state where object_id = :id",
            mapOf("id" to id, "retryAt" to Timestamp.from(retryAt), "state" to state.name),
        )
    }
}
