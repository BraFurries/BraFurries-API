package com.Brafurries.API.user.recruitment;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Manager-only read model. Every lookup uses Community and process identity.
 * No form definitions, gabaritos or unrelated candidate records are projected.
 */
@Repository
public class RecruitmentDecisionDeskRepository {
    private final JdbcTemplate jdbc;
    public RecruitmentDecisionDeskRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static Instant utc(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    public record QueueItem(
        long id,long processId,long processVersionId,int candidateUserId,
        String processTitle,String internalStatus,Instant submittedAt,String candidateName
    ) {
        public QueueItem(long id,long processId,long processVersionId,int candidateUserId,String processTitle,String internalStatus,Instant submittedAt) {
            this(id,processId,processVersionId,candidateUserId,processTitle,internalStatus,submittedAt,null);
        }
    }

    // People shown by their name in this Community (Discord identity), not platform names.
    private static final String CANDIDATE_NAME =
        com.Brafurries.API.user.CommunityMemberIdentityResolver.displayNameSql("a.candidate_user_id", "a.community_id");
    private static final String EVALUATOR_NAME =
        com.Brafurries.API.user.CommunityMemberIdentityResolver.displayNameSql(
            "assessment.evaluator_user_id", "assessment.community_id");

    public List<QueueItem> queue(
        Integer communityId,Long processId,Integer managerId,Long beforeId
    ) {
        return jdbc.query(
            "SELECT a.id,a.process_id,a.process_version_id,a.candidate_user_id,"
                + "p.title,a.status,a.submitted_at," + CANDIDATE_NAME + " "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_processes p "
                + "ON p.community_id=a.community_id AND p.id=a.process_id "
                + "LEFT JOIN users u ON u.id=a.candidate_user_id "
                + "WHERE a.community_id=? AND a.process_id=? "
                + "AND a.candidate_user_id<>? AND a.status<>'ARCHIVED' AND (? IS NULL OR a.id<?) "
                + "ORDER BY a.id DESC LIMIT 100",
            (rs,n)->new QueueItem(rs.getLong(1),rs.getLong(2),rs.getLong(3),
                rs.getInt(4),rs.getString(5),rs.getString(6),
                utc(rs.getObject(7,LocalDateTime.class)),rs.getString(8)),
            communityId,processId,managerId,beforeId,beforeId
        );
    }

    public QueueItem application(Integer communityId,Long processId,Long applicationId) {
        var items=jdbc.query(
            "SELECT a.id,a.process_id,a.process_version_id,a.candidate_user_id,"
                + "p.title,a.status,a.submitted_at," + CANDIDATE_NAME + " "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_processes p "
                + "ON p.community_id=a.community_id AND p.id=a.process_id "
                + "LEFT JOIN users u ON u.id=a.candidate_user_id "
                + "WHERE a.community_id=? AND a.process_id=? AND a.id=?",
            (rs,n)->new QueueItem(rs.getLong(1),rs.getLong(2),rs.getLong(3),
                rs.getInt(4),rs.getString(5),rs.getString(6),
                utc(rs.getObject(7,LocalDateTime.class)),rs.getString(8)),
            communityId,processId,applicationId
        );
        return items.isEmpty()?null:items.get(0);
    }

    public record StageRecord(
        long stageId,int position,String publicName,String stageType,
        String internalStatus,String policyJson,int assessmentCount,
        String decisionOutcome,String decisionReason,Integer decidedByUserId,
        Instant decidedAt,String decisionSource,String decisionActorType,String decidedByName
    ) {
        public StageRecord(long stageId,int position,String publicName,String stageType,
            String internalStatus,String policyJson,int assessmentCount,
            String decisionOutcome,String decisionReason,Integer decidedByUserId,
            Instant decidedAt,String decisionSource,String decisionActorType) {
            this(stageId,position,publicName,stageType,internalStatus,policyJson,assessmentCount,decisionOutcome,
                decisionReason,decidedByUserId,decidedAt,decisionSource,decisionActorType,null);
        }
    }

    /** All stage statuses are useful to manager; only current/completed stage evidence is available. */
    public List<StageRecord> stages(Integer communityId,long applicationId,long versionId) {
        return jdbc.query(
            "SELECT s.id,s.position,s.public_name,s.stage_type,ras.status,"
                + "s.evaluation_config_json,"
                + "(SELECT COUNT(*) FROM recruitment_stage_assessments r "
                + "WHERE r.community_id=ras.community_id "
                + "AND r.application_id=ras.application_id AND r.stage_id=ras.stage_id),"
                + "d.outcome,d.reason,d.decided_by_user_id,d.decided_at,d.decision_source,"
                + "CASE WHEN d.id IS NULL THEN NULL WHEN d.decided_by_user_id IS NULL "
                + "THEN 'SYSTEM' ELSE 'HUMAN' END," // Compatible with the legacy schema
                + com.Brafurries.API.user.CommunityMemberIdentityResolver.displayNameSql("d.decided_by_user_id", "d.community_id") + " "
                + "FROM recruitment_application_stages ras "
                + "JOIN recruitment_stages s ON s.community_id=ras.community_id "
                + "AND s.id=ras.stage_id AND s.process_version_id=ras.process_version_id "
                + "LEFT JOIN recruitment_stage_decisions d "
                + "ON d.community_id=ras.community_id AND d.application_id=ras.application_id "
                + "AND d.stage_id=ras.stage_id "
                + "WHERE ras.community_id=? AND ras.application_id=? "
                + "AND ras.process_version_id=? ORDER BY s.position,s.id",
            (rs,n)->new StageRecord(rs.getLong(1),rs.getInt(2),rs.getString(3),
                rs.getString(4),rs.getString(5),rs.getString(6),rs.getInt(7),
                rs.getString(8),rs.getString(9),rs.getObject(10,Integer.class),
                utc(rs.getObject(11,LocalDateTime.class)),rs.getString(12),rs.getString(13),rs.getString(14)),
            communityId,applicationId,versionId
        );
    }

    /** First-stage submitted candidate form only; no staff forms or answer keys. */
    public String applicationAnswers(Integer communityId,long applicationId,long versionId) {
        return applicationAnswerData(communityId,applicationId,versionId,false);
    }

    public String applicationQuestionDefinition(Integer communityId,long applicationId,long versionId) {
        return applicationAnswerData(communityId,applicationId,versionId,true);
    }

    private String applicationAnswerData(Integer communityId,long applicationId,long versionId,boolean definition) {
        var rows=jdbc.query(
            "SELECT " + (definition ? "s.candidate_form_json" : "raa.answers_json")
                + " FROM recruitment_application_answers raa "
                + "JOIN recruitment_application_stages ras "
                + "ON ras.community_id=raa.community_id AND ras.application_id=raa.application_id "
                + "AND ras.stage_id=raa.stage_id AND ras.process_version_id=? "
                + "JOIN recruitment_stages s "
                + "ON s.community_id=ras.community_id AND s.id=ras.stage_id "
                + "AND s.process_version_id=ras.process_version_id "
                + "AND s.position=1 AND s.stage_type='APPLICATION' "
                + "WHERE raa.community_id=? AND raa.application_id=? "
                + "AND ras.status IN ('IN_PROGRESS','AWAITING_REVIEW',"
                + "'AWAITING_PUBLICATION','COMPLETED')",
            (rs,n)->rs.getString(1),versionId,communityId,applicationId
        );
        return rows.isEmpty()?null:rows.get(0);
    }

    public record AssessmentRow(
        long id,int evaluatorUserId,BigDecimal score,String opinion,
        String staffAnswersJson,Instant submittedAt,String evaluatorName
    ) {
        public AssessmentRow(long id,int evaluatorUserId,BigDecimal score,String opinion,String staffAnswersJson,Instant submittedAt) {
            this(id,evaluatorUserId,score,opinion,staffAnswersJson,submittedAt,null);
        }
    }

    /** Staff question labels are only read for the same accessible application stage. */
    public String staffQuestionDefinition(Integer communityId,long applicationId,long versionId,long stageId) {
        var rows=jdbc.query(
            "SELECT s.staff_form_json FROM recruitment_application_stages ras "
                + "JOIN recruitment_stages s ON s.community_id=ras.community_id "
                + "AND s.process_version_id=ras.process_version_id AND s.id=ras.stage_id "
                + "WHERE ras.community_id=? AND ras.application_id=? AND ras.process_version_id=? "
                + "AND ras.stage_id=? AND ras.status IN ('IN_PROGRESS','AWAITING_REVIEW','AWAITING_PUBLICATION','COMPLETED')",
            (rs,n)->rs.getString(1),communityId,applicationId,versionId,stageId);
        return rows.isEmpty()?null:rows.get(0);
    }

    /** No evidence is reachable for a pending or blocked stage. */
    public List<AssessmentRow> evidence(
        Integer communityId,long applicationId,long versionId,long stageId
    ) {
        return jdbc.query(
            "SELECT assessment.id,assessment.evaluator_user_id,assessment.score,"
                + "assessment.opinion,assessment.staff_answers_json,assessment.submitted_at," + EVALUATOR_NAME + " "
                + "FROM recruitment_stage_assessments assessment "
                + "JOIN recruitment_application_stages ras "
                + "ON ras.community_id=assessment.community_id "
                + "AND ras.application_id=assessment.application_id "
                + "AND ras.stage_id=assessment.stage_id "
                + "AND ras.process_version_id=? "
                + "LEFT JOIN users u ON u.id=assessment.evaluator_user_id "
                + "WHERE assessment.community_id=? AND assessment.application_id=? "
                + "AND assessment.stage_id=? "
                + "AND ras.status IN ('IN_PROGRESS','AWAITING_REVIEW',"
                + "'AWAITING_PUBLICATION','COMPLETED') "
                + "ORDER BY assessment.submitted_at,assessment.id LIMIT 20",
            (rs,n)->new AssessmentRow(rs.getLong(1),rs.getInt(2),
                rs.getBigDecimal(3),rs.getString(4),rs.getString(5),
                utc(rs.getObject(6,LocalDateTime.class)),rs.getString(7)),
            versionId,communityId,applicationId,stageId
        );
    }

    /** Row lock: serializes two managers publishing the same application. */
    public String lockedStatus(Integer communityId,Long processId,Long applicationId) {
        var rows=jdbc.queryForList(
            "SELECT status FROM recruitment_applications "
                + "WHERE community_id=? AND process_id=? AND id=? FOR UPDATE",
            String.class,communityId,processId,applicationId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public record BlockedExam(long stageId,boolean appealPending) {}

    /**
     * An exam ended by the focus-loss block closes the application without any decision.
     * Stages merely blocked after a rejection never have a completion date.
     */
    public BlockedExam undecidedBlockedExam(Integer communityId,Long applicationId) {
        var rows=jdbc.query(
            "SELECT ras.stage_id,EXISTS (SELECT 1 FROM recruitment_exam_block_appeals ap "
                + "WHERE ap.community_id=ras.community_id AND ap.application_id=ras.application_id "
                + "AND ap.stage_id=ras.stage_id AND ap.status='PENDING') "
                + "FROM recruitment_application_stages ras "
                + "WHERE ras.community_id=? AND ras.application_id=? "
                + "AND ras.status='BLOCKED' AND ras.completed_at IS NOT NULL "
                + "AND NOT EXISTS (SELECT 1 FROM recruitment_stage_decisions d "
                + "WHERE d.community_id=ras.community_id AND d.application_id=ras.application_id "
                + "AND d.stage_id=ras.stage_id) LIMIT 1",
            (rs,n)->new BlockedExam(rs.getLong(1),rs.getBoolean(2)),communityId,applicationId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Caller holds the application lock. Accountable to the manager who publishes. */
    public void rejectBlockedExam(Integer communityId,Long applicationId,long stageId,int managerId) {
        jdbc.update(
            "INSERT INTO recruitment_stage_decisions "
                + "(community_id,application_id,stage_id,decided_by_user_id,outcome,reason,decision_source) "
                + "VALUES (?,?,?,?,'REJECT',"
                + "'Prova bloqueada após alcançar limite configurado de saídas da tela','OBJECTIVE_GRADE')",
            communityId,applicationId,stageId,managerId);
    }

    /** The decision that closed the application: the latest one recorded for it. */
    public String closingOutcome(Integer communityId,Long applicationId) {
        var rows=jdbc.queryForList(
            "SELECT outcome FROM recruitment_stage_decisions "
                + "WHERE community_id=? AND application_id=? "
                + "ORDER BY decided_at DESC,id DESC LIMIT 1",
            String.class,communityId,applicationId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public boolean publishResult(Integer communityId,Long applicationId,String status) {
        return jdbc.update(
            "UPDATE recruitment_applications SET status=?,resolved_at=UTC_TIMESTAMP(6) "
                + "WHERE community_id=? AND id=? AND status='AWAITING_PUBLICATION'",
            status,communityId,applicationId)==1;
    }

    public record WaitlistEntry(long applicationId,int candidateUserId,String candidateName,
        int position,Instant waitingSince) {}

    /** Serializes waiting-list writes of the same process. */
    public void lockProcess(Integer communityId,Long processId) {
        jdbc.queryForList("SELECT id FROM recruitment_processes WHERE community_id=? AND id=? FOR UPDATE",
            Long.class,communityId,processId);
    }

    public int nextWaitlistPosition(Integer communityId,Long processId) {
        Integer max=jdbc.queryForObject(
            "SELECT COALESCE(MAX(waitlist_position),0) FROM recruitment_applications "
                + "WHERE community_id=? AND process_id=? AND status='WAITLISTED'",
            Integer.class,communityId,processId);
        return (max==null ? 0 : max)+1;
    }

    public boolean publishWaitlisted(Integer communityId,Long applicationId,int position) {
        return jdbc.update(
            "UPDATE recruitment_applications SET status='WAITLISTED',waitlist_position=?,"
                + "resolved_at=UTC_TIMESTAMP(6) WHERE community_id=? AND id=? "
                + "AND status='AWAITING_PUBLICATION'",
            position,communityId,applicationId)==1;
    }

    public List<WaitlistEntry> waitlist(Integer communityId,Long processId) {
        return jdbc.query(
            "SELECT a.id,a.candidate_user_id," + CANDIDATE_NAME + ",a.waitlist_position,a.resolved_at "
                + "FROM recruitment_applications a LEFT JOIN users u ON u.id=a.candidate_user_id "
                + "WHERE a.community_id=? AND a.process_id=? AND a.status='WAITLISTED' "
                + "ORDER BY a.waitlist_position,a.id",
            (rs,n)->new WaitlistEntry(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getInt(4),
                utc(rs.getObject(5,LocalDateTime.class))),
            communityId,processId);
    }

    public boolean promoteWaitlisted(Integer communityId,Long processId,Long applicationId) {
        return jdbc.update(
            "UPDATE recruitment_applications SET status='APPROVED',waitlist_position=NULL,"
                + "resolved_at=UTC_TIMESTAMP(6) WHERE community_id=? AND process_id=? AND id=? "
                + "AND status='WAITLISTED'",
            communityId,processId,applicationId)==1;
    }

    public void setWaitlistPosition(Integer communityId,Long applicationId,int position) {
        jdbc.update("UPDATE recruitment_applications SET waitlist_position=? "
            + "WHERE community_id=? AND id=? AND status='WAITLISTED'",position,communityId,applicationId);
    }

    /** Only a rejected application can be archived; it frees the candidate for a new attempt. */
    public boolean archiveRejected(Integer communityId,Long processId,Long applicationId) {
        return jdbc.update(
            "UPDATE recruitment_applications SET status='ARCHIVED',archived_at=UTC_TIMESTAMP(6) "
                + "WHERE community_id=? AND process_id=? AND id=? AND status='REJECTED'",
            communityId,processId,applicationId)==1;
    }
}
