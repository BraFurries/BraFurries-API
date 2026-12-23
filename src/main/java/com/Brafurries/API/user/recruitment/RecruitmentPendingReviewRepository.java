package com.Brafurries.API.user.recruitment;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read model of human stages where the reviewer still owes an assessment or a ballot. */
@Repository
public class RecruitmentPendingReviewRepository {
    private final JdbcTemplate jdbc;
    public RecruitmentPendingReviewRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public record Row(
        long applicationId,long processId,String processTitle,int candidateUserId,
        long stageId,String stageName,String stageStatus,Instant submittedAt,
        String policyJson,boolean assessed,String candidateName
    ) {
        public Row(long applicationId,long processId,String processTitle,int candidateUserId,
            long stageId,String stageName,String stageStatus,Instant submittedAt,
            String policyJson,boolean assessed) {
            this(applicationId,processId,processTitle,candidateUserId,stageId,stageName,stageStatus,
                submittedAt,policyJson,assessed,null);
        }
    }

    public List<Row> page(
        Integer communityId,int reviewerId,boolean frozenElectorate,Long beforeId,int limit
    ) {
        String own=" WHERE r.community_id=ras.community_id AND r.application_id=ras.application_id "
            + "AND r.stage_id=ras.stage_id AND ";
        String assessed="EXISTS (SELECT 1 FROM recruitment_stage_assessments r"
            + own + "r.evaluator_user_id=?)";
        var sql=new StringBuilder(
            "SELECT a.id,a.process_id,p.title,a.candidate_user_id,s.id,s.public_name,"
                + "ras.status,a.submitted_at,s.evaluation_config_json," + assessed + ","
                + com.Brafurries.API.user.CommunityMemberIdentityResolver.displayNameSql("a.candidate_user_id", "a.community_id") + " "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_processes p ON p.community_id=a.community_id AND p.id=a.process_id "
                + "JOIN recruitment_application_stages ras ON ras.community_id=a.community_id "
                + "AND ras.application_id=a.id AND ras.status IN ('AWAITING_REVIEW','IN_PROGRESS') "
                + "JOIN recruitment_stages s ON s.community_id=ras.community_id "
                + "AND s.id=ras.stage_id AND s.process_version_id=ras.process_version_id "
                + "AND s.stage_type<>'AUTO_EVALUATION' "
                + "WHERE a.community_id=? AND a.status='IN_PROGRESS' AND a.candidate_user_id<>? "
                + "AND EXISTS (SELECT 1 FROM recruitment_stage_reviewers sr "
                + "WHERE sr.community_id=ras.community_id AND sr.stage_id=ras.stage_id "
                + "AND sr.process_version_id=ras.process_version_id AND (sr.user_id=? OR EXISTS ("
                + "SELECT 1 FROM community_team_role_assignments x JOIN community_team_roles t "
                + "ON t.id=x.role_id AND t.community_id=x.community_id AND t.active=1 "
                + "WHERE x.community_id=sr.community_id AND x.role_id=sr.role_id AND x.user_id=?))) "
                + "AND NOT (" + assessed + " AND EXISTS (SELECT 1 FROM recruitment_stage_votes r"
                + own + "r.voter_user_id=?)) ");
        var args=new ArrayList<Object>(List.of(
            reviewerId,communityId,reviewerId,reviewerId,reviewerId,reviewerId,reviewerId));
        if (frozenElectorate) {
            // Legacy stages have no snapshot and stay open to every designated reviewer.
            sql.append("AND NOT EXISTS (SELECT 1 FROM recruitment_vote_electorates e")
                .append(own.replace("r.","e.")).append("NOT EXISTS (")
                .append("SELECT 1 FROM recruitment_vote_electorate_members m ")
                .append("WHERE m.community_id=e.community_id AND m.application_id=e.application_id ")
                .append("AND m.stage_id=e.stage_id AND m.voter_user_id=?)) ");
            args.add(reviewerId);
        }
        if (beforeId!=null) { sql.append("AND a.id<? ");args.add(beforeId); }
        sql.append("ORDER BY a.id DESC LIMIT ?");args.add(limit);
        return jdbc.query(sql.toString(),(rs,n)->new Row(
            rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getInt(4),rs.getLong(5),
            rs.getString(6),rs.getString(7),
            rs.getObject(8,LocalDateTime.class).toInstant(ZoneOffset.UTC),
            rs.getString(9),rs.getBoolean(10),rs.getString(11)),args.toArray());
    }
}
