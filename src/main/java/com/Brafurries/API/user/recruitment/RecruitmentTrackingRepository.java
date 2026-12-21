package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentTrackingDtos.*;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Read-only, tenant-scoped projections. No schema changes and no exposure of
 * staff_form_json, evaluation_config_json or objective answer keys.
 */
@Repository
public class RecruitmentTrackingRepository {
    private final JdbcTemplate jdbc;

    public RecruitmentTrackingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant utc(LocalDateTime date) {
        return date == null ? null : date.toInstant(ZoneOffset.UTC);
    }

    public List<OwnApplication> own(Integer communityId, Integer userId, Long beforeId) {
        return jdbc.query(
            "SELECT a.id,a.process_id,p.title,a.submitted_at,"
                + "CASE WHEN a.status IN ('APPROVED','WAITLISTED','REJECTED') THEN a.status ELSE 'RECEIVED' END,"
                + "CASE WHEN a.status='REJECTED' AND p.reapply_cooldown_days IS NOT NULL "
                + "AND a.resolved_at IS NOT NULL "
                + "THEN DATE_ADD(a.resolved_at,INTERVAL p.reapply_cooldown_days DAY) END "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_processes p ON p.community_id=a.community_id AND p.id=a.process_id "
                + "WHERE a.community_id=? AND a.candidate_user_id=? AND a.status<>'ARCHIVED' "
                + "AND (? IS NULL OR a.id<?) "
                + "ORDER BY a.id DESC LIMIT 100",
            (rs, row) -> new OwnApplication(
                rs.getLong(1), rs.getLong(2), rs.getString(3),
                utc(rs.getObject(4, LocalDateTime.class)), rs.getString(5),
                utc(rs.getObject(6, LocalDateTime.class))
            ), communityId, userId, beforeId, beforeId
        );
    }

    public OwnApplication ownById(Integer communityId, Integer userId, Long applicationId) {
        List<OwnApplication> rows = jdbc.query(
            "SELECT a.id,a.process_id,p.title,a.submitted_at,"
                + "CASE WHEN a.status IN ('APPROVED','WAITLISTED','REJECTED') THEN a.status ELSE 'RECEIVED' END,"
                + "CASE WHEN a.status='REJECTED' AND p.reapply_cooldown_days IS NOT NULL "
                + "AND a.resolved_at IS NOT NULL "
                + "THEN DATE_ADD(a.resolved_at,INTERVAL p.reapply_cooldown_days DAY) END "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_processes p ON p.community_id=a.community_id AND p.id=a.process_id "
                + "WHERE a.community_id=? AND a.candidate_user_id=? AND a.id=?",
            (rs, row) -> new OwnApplication(
                rs.getLong(1), rs.getLong(2), rs.getString(3),
                utc(rs.getObject(4, LocalDateTime.class)), rs.getString(5),
                utc(rs.getObject(6, LocalDateTime.class))
            ), communityId, userId, applicationId
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    // A global capability is necessary but NEVER sufficient: the actor must be
    // personally assigned or hold an ACTIVE internal Team role assigned to the stage.
    // Match the frozen process version to avoid grants spilling into new versions.
    private static final String ASSIGNED_APPLICATION =
        "EXISTS (SELECT 1 FROM recruitment_application_stages access_stage "
        + "JOIN recruitment_stage_reviewers grant_row ON "
        + "grant_row.community_id=access_stage.community_id "
        + "AND grant_row.process_version_id=access_stage.process_version_id "
        + "AND grant_row.stage_id=access_stage.stage_id "
        + "WHERE access_stage.community_id=a.community_id "
        + "AND access_stage.application_id=a.id "
        + "AND access_stage.status IN ('IN_PROGRESS','AWAITING_REVIEW',"
        + "'COMPLETED','AWAITING_PUBLICATION') "
        + "AND (grant_row.user_id=? OR EXISTS "
        + "(SELECT 1 FROM community_team_role_assignments assignment "
        + "JOIN community_team_roles team_role ON team_role.id=assignment.role_id "
        + "AND team_role.community_id=assignment.community_id AND team_role.active=1 "
        + "WHERE assignment.community_id=grant_row.community_id "
        + "AND assignment.role_id=grant_row.role_id AND assignment.user_id=?)))";

    private static final String ASSIGNED_STAGE =
        "EXISTS (SELECT 1 FROM recruitment_stage_reviewers grant_row "
        + "WHERE grant_row.community_id=ras.community_id "
        + "AND grant_row.process_version_id=ras.process_version_id "
        + "AND grant_row.stage_id=ras.stage_id "
        + "AND ras.status IN ('IN_PROGRESS','AWAITING_REVIEW',"
        + "'COMPLETED','AWAITING_PUBLICATION') "
        + "AND (grant_row.user_id=? OR EXISTS "
        + "(SELECT 1 FROM community_team_role_assignments assignment "
        + "JOIN community_team_roles team_role ON team_role.id=assignment.role_id "
        + "AND team_role.community_id=assignment.community_id AND team_role.active=1 "
        + "WHERE assignment.community_id=grant_row.community_id "
        + "AND assignment.role_id=grant_row.role_id AND assignment.user_id=?)))";

    public List<ReviewProcess> reviewProcesses(Integer communityId, Integer reviewerId) {
        return jdbc.query(
            "SELECT DISTINCT p.id,p.title FROM recruitment_processes p "
                + "JOIN recruitment_applications a "
                + "ON a.community_id=p.community_id AND a.process_id=p.id "
                + "WHERE p.community_id=? AND a.candidate_user_id<>? AND "
                + ASSIGNED_APPLICATION + " ORDER BY p.id DESC LIMIT 100",
            (rs, row) -> new ReviewProcess(rs.getLong(1), rs.getString(2)),
            communityId, reviewerId, reviewerId, reviewerId
        );
    }

    public List<ReviewQueueItem> queue(Integer communityId, Long processId, Integer reviewerId, Long beforeId) {
        return jdbc.query(
            "SELECT a.id,a.process_id,a.process_version_id,a.candidate_user_id,"
                + "p.title,a.status,a.submitted_at "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_processes p ON p.community_id=a.community_id AND p.id=a.process_id "
                + "WHERE a.community_id=? AND a.process_id=? AND a.candidate_user_id<>? "
                + "AND (? IS NULL OR a.id<?) AND " + ASSIGNED_APPLICATION
                + " ORDER BY a.id DESC LIMIT 100",
            (rs, row) -> new ReviewQueueItem(
                rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getInt(4),
                rs.getString(5), rs.getString(6),
                utc(rs.getObject(7, LocalDateTime.class))
            ), communityId, processId, reviewerId, beforeId, beforeId, reviewerId, reviewerId
        );
    }

    public boolean canReview(Integer communityId, Long applicationId, Integer reviewerId) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM recruitment_applications a "
                + "WHERE a.community_id=? AND a.id=? AND a.candidate_user_id<>? "
                + "AND " + ASSIGNED_APPLICATION,
            Integer.class, communityId, applicationId, reviewerId, reviewerId, reviewerId
        );
        return count != null && count > 0;
    }

    public ReviewQueueItem reviewById(Integer communityId, Long applicationId) {
        List<ReviewQueueItem> rows = jdbc.query(
            "SELECT a.id,a.process_id,a.process_version_id,a.candidate_user_id,"
                + "p.title,a.status,a.submitted_at "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_processes p ON p.community_id=a.community_id AND p.id=a.process_id "
                + "WHERE a.community_id=? AND a.id=?",
            (rs, row) -> new ReviewQueueItem(
                rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getInt(4),
                rs.getString(5), rs.getString(6),
                utc(rs.getObject(7, LocalDateTime.class))
            ), communityId, applicationId
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<ReviewStage> reviewStages(Integer communityId, Long applicationId, Integer reviewerId) {
        return jdbc.query(
            "SELECT s.id,s.position,s.public_name,s.stage_type,ras.status,"
                + "ras.entered_at,ras.completed_at "
                + "FROM recruitment_application_stages ras "
                + "JOIN recruitment_applications a "
                + "ON a.community_id=ras.community_id "
                + "AND a.id=ras.application_id "
                + "AND a.process_version_id=ras.process_version_id "
                + "JOIN recruitment_stages s "
                + "ON s.community_id=ras.community_id "
                + "AND s.process_version_id=ras.process_version_id "
                + "AND s.id=ras.stage_id "
                + "WHERE ras.community_id=? AND ras.application_id=? AND " + ASSIGNED_STAGE
                + " ORDER BY s.position,s.id",
            (rs, row) -> new ReviewStage(
                rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                rs.getString(5), utc(rs.getObject(6, LocalDateTime.class)),
                utc(rs.getObject(7, LocalDateTime.class))
            ), communityId, applicationId, reviewerId, reviewerId
        );
    }

    /** Only metadata of the exact application version, gated by existing application access. */
    public List<StageProgress> stageProgress(Integer communityId, Long applicationId, Integer reviewerId) {
        return jdbc.query(
            "SELECT s.id,s.position,s.public_name,ras.status "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_stages s ON s.community_id=a.community_id "
                + "AND s.process_id=a.process_id AND s.process_version_id=a.process_version_id "
                + "LEFT JOIN recruitment_application_stages ras ON ras.community_id=a.community_id "
                + "AND ras.application_id=a.id AND ras.process_version_id=a.process_version_id "
                + "AND ras.stage_id=s.id "
                + "WHERE a.community_id=? AND a.id=? AND a.candidate_user_id<>? AND "
                + ASSIGNED_APPLICATION + " ORDER BY s.position,s.id",
            (rs,row) -> new StageProgress(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getString(4)),
            communityId, applicationId, reviewerId, reviewerId, reviewerId
        );
    }

    public record SubmittedAnswers(Long stageId, String json, String candidateFormJson) {
        public SubmittedAnswers(Long stageId, String json) { this(stageId, json, null); }
    }

    public SubmittedAnswers candidateAnswers(Integer communityId, Long applicationId, Integer reviewerId) {
        List<SubmittedAnswers> rows = jdbc.query(
            "SELECT raa.stage_id,raa.answers_json,s.candidate_form_json "
                + "FROM recruitment_application_answers raa "
                + "JOIN recruitment_applications a ON a.community_id=raa.community_id "
                + "AND a.id=raa.application_id "
                + "JOIN recruitment_application_stages ras "
                + "ON ras.community_id=raa.community_id "
                + "AND ras.application_id=raa.application_id "
                + "AND ras.stage_id=raa.stage_id "
                + "AND ras.process_version_id=a.process_version_id "
                + "JOIN recruitment_stages s "
                + "ON s.community_id=ras.community_id "
                + "AND s.process_version_id=ras.process_version_id "
                + "AND s.id=ras.stage_id AND s.position=1 AND s.stage_type='APPLICATION' "
                + "WHERE raa.community_id=? AND raa.application_id=? AND " + ASSIGNED_STAGE,
            (rs, row) -> new SubmittedAnswers(rs.getLong(1), rs.getString(2), rs.getString(3)),
            communityId, applicationId, reviewerId, reviewerId
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    public record HistoryStageRow(long stageId, int position, String publicName, String stageType,
        String status, String staffFormJson, boolean ownPending) {}

    /** Same access guard as the stage progress; ownPending = assigned to the stage with no own assessment yet. */
    public List<HistoryStageRow> historyStages(Integer communityId, Long applicationId, Integer reviewerId) {
        return jdbc.query(
            "SELECT s.id,s.position,s.public_name,s.stage_type,ras.status,s.staff_form_json,"
                + "(EXISTS (SELECT 1 FROM recruitment_stage_reviewers sr "
                + "WHERE sr.community_id=a.community_id AND sr.process_version_id=a.process_version_id "
                + "AND sr.stage_id=s.id AND (sr.user_id=? OR EXISTS "
                + "(SELECT 1 FROM community_team_role_assignments x "
                + "JOIN community_team_roles r ON r.id=x.role_id "
                + "AND r.community_id=x.community_id AND r.active=1 "
                + "WHERE x.community_id=sr.community_id AND x.role_id=sr.role_id AND x.user_id=?))) "
                + "AND NOT EXISTS (SELECT 1 FROM recruitment_stage_assessments own "
                + "WHERE own.community_id=a.community_id AND own.application_id=a.id "
                + "AND own.stage_id=s.id AND own.evaluator_user_id=?)) "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_stages s ON s.community_id=a.community_id "
                + "AND s.process_id=a.process_id AND s.process_version_id=a.process_version_id "
                + "LEFT JOIN recruitment_application_stages ras ON ras.community_id=a.community_id "
                + "AND ras.application_id=a.id AND ras.process_version_id=a.process_version_id "
                + "AND ras.stage_id=s.id "
                + "WHERE a.community_id=? AND a.id=? AND a.candidate_user_id<>? AND "
                + ASSIGNED_APPLICATION + " ORDER BY s.position,s.id",
            (rs,row) -> new HistoryStageRow(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getString(6),rs.getBoolean(7)),
            reviewerId, reviewerId, reviewerId, communityId, applicationId, reviewerId, reviewerId, reviewerId
        );
    }

    public record HistoryAssessmentRow(java.math.BigDecimal score, String opinion,
        String staffAnswersJson, Instant submittedAt, String verdict) {
        public HistoryAssessmentRow(java.math.BigDecimal score, String opinion,
            String staffAnswersJson, Instant submittedAt) {
            this(score, opinion, staffAnswersJson, submittedAt, null);
        }
    }

    /** Closed stages only; the evaluator identity is deliberately not selected. */
    public List<HistoryAssessmentRow> closedAssessments(
        Integer communityId, Long applicationId, long versionId, long stageId
    ) {
        return jdbc.query(
            "SELECT x.score,x.opinion,x.staff_answers_json,x.submitted_at,x.verdict "
                + "FROM recruitment_stage_assessments x "
                + "JOIN recruitment_application_stages ras ON ras.community_id=x.community_id "
                + "AND ras.application_id=x.application_id AND ras.stage_id=x.stage_id "
                + "AND ras.process_version_id=? AND ras.status IN ('COMPLETED','AWAITING_PUBLICATION') "
                + "WHERE x.community_id=? AND x.application_id=? AND x.stage_id=? "
                + "ORDER BY x.submitted_at,x.id LIMIT 20",
            (rs,row) -> new HistoryAssessmentRow(rs.getBigDecimal(1),rs.getString(2),rs.getString(3),
                utc(rs.getObject(4, LocalDateTime.class)),rs.getString(5)),
            versionId, communityId, applicationId, stageId
        );
    }
}
