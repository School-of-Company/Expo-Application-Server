package team.startup.application.domain.application.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
class ManagedParticipantRepository(
    private val jdbc: JdbcTemplate,
) {
    fun confirmed(
        expoId: UUID,
        participantId: Long,
    ): Boolean =
        requireNotNull(
            jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM tb_preregister_application WHERE expo_id = ? AND participant_id = ? AND status = 'CONFIRMED')",
                Boolean::class.java,
                expoId,
                participantId,
            ),
        )

    fun confirmedRepresentatives(
        expoId: UUID,
        participantId: Long,
    ): List<Long> =
        jdbc.query(
            "SELECT DISTINCT representative_id FROM tb_preregister_application a WHERE expo_id = ? AND participant_id = ? " +
                "AND status = 'CONFIRMED' AND NOT EXISTS(" +
                "SELECT 1 FROM tb_owner_cancellation_delivery d WHERE d.expo_id = a.expo_id " +
                "AND d.application_type = 'PREREGISTER' AND d.application_id = a.id::text AND d.action <> 'ABORT')",
            { rs, _ -> rs.getLong(1) },
            expoId,
            participantId,
        )

    // 확정 사전등록이나 오늘 유효한 현장 방문(tb_field_visit_registration)이 있으면 연다. 입장 가능 여부는 Attendance가 다시 판정한다.
    fun qrAvailable(
        expoId: UUID,
        participantId: Long,
        representativeId: Long,
    ): Boolean =
        requireNotNull(
            jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM tb_preregister_application a WHERE expo_id = ? AND participant_id = ? " +
                    "AND representative_id = ? AND status = 'CONFIRMED' AND NOT EXISTS(" +
                    "SELECT 1 FROM tb_owner_cancellation_delivery d WHERE d.expo_id = a.expo_id " +
                    "AND d.application_type = 'PREREGISTER' AND d.application_id = a.id::text AND d.action <> 'ABORT')) " +
                    "OR EXISTS(SELECT 1 FROM tb_field_visit_registration " +
                    "WHERE expo_id=? AND participant_id=? AND visit_date=(CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')::date " +
                    "AND status='ACTIVE' AND NOT cancellation_pending AND NOT delivery_pending)",
                Boolean::class.java,
                expoId,
                participantId,
                representativeId,
                expoId,
                participantId,
            ),
        )

    // #297: 사전등록 취소가 확정되는 트랜잭션에서 남긴다. fieldRegistered가 아닌 참가자에게는 판정에 쓰이지 않는다.
    fun revokeFieldQr(
        expoId: UUID,
        participantId: Long,
    ) {
        jdbc.update(
            "INSERT INTO tb_field_qr_revoked (expo_id, participant_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
            expoId,
            participantId,
        )
    }

    // #297: 현장 재등록 요청이 처리된 참가자의 취소 표시를 지운다.
    fun restoreFieldQr(
        expoId: UUID,
        participantIds: List<Long>,
    ) {
        participantIds.forEach {
            jdbc.update("DELETE FROM tb_field_qr_revoked WHERE expo_id = ? AND participant_id = ?", expoId, it)
        }
    }
}
