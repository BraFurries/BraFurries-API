package com.Brafurries.API.user.recruitment;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read model of stages still undecided, limited to what the actor may decide. */
@Repository
public class RecruitmentPendingDecisionRepository {
    private final JdbcTemplate jdbc;
    public RecruitmentPendingDecisionRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public record Row(
        long applicationId,long processId,String processTitle,int candidateUserId,
        String candidateName,long stageId,String stageName,Instant submittedAt,
        String policyJson,int assessments,int votes,boolean ballotsStillOpen,
        long versionId,boolean objective
    ) {}

    public List<Row> page(
        Integer communityId,int actorId,boolean manager,
        boolean designations,boolean closure,Long beforeId,int limit
    ) {
        var args=new ArrayList<Object>();
        String open="0";
        if (closure) {
            // A frozen roster whose uncast ballots could still change the outcome.
            open="EXISTS (SELECT 1 FROM recruitment_vote_electorates e "
                + "WHERE e.community_id=ras.community_id AND e.application_id=ras.application_id "
                + "AND e.stage_id=ras.stage_id AND e.member_count>("
                + votes("") + ") AND e.member_count-(" + votes("") + ")>=ABS(("
                + votes(" AND v.choice='APPROVE'") + ")-(" + votes(" AND v.choice='REJECT'") + ")))";
        }
        var sql=new StringBuilder(
            "SELECT a.id,a.process_id,p.title,a.candidate_user_id,"
                + com.Brafurries.API.user.CommunityMemberIdentityResolver.displayNameSql(
                    "a.candidate_user_id", "a.community_id") + ","
                + "s.id,s.public_name,a.submitted_at,s.evaluation_config_json,"
                + "(SELECT COUNT(*) FROM recruitment_stage_assessments r "
                + "WHERE r.community_id=ras.community_id AND r.application_id=ras.application_id "
                + "AND r.stage_id=ras.stage_id),(" + votes("") + ")," + open + ","
                + "ras.process_version_id,s.stage_type='AUTO_EVALUATION' "
                + "FROM recruitment_applications a "
                + "JOIN recruitment_processes p ON p.community_id=a.community_id AND p.id=a.process_id "
                + "JOIN recruitment_application_stages ras ON ras.community_id=a.community_id "
                + "AND ras.application_id=a.id "
                + "AND ras.status IN ('AWAITING_REVIEW','AWAITING_CANDIDATE') "
                + "JOIN recruitment_stages s ON s.community_id=ras.community_id "
                + "AND s.id=ras.stage_id AND s.process_version_id=ras.process_version_id "
                + "AND ((ras.status='AWAITING_REVIEW' AND s.stage_type<>'AUTO_EVALUATION') "
                + "OR (ras.status='AWAITING_CANDIDATE' AND s.stage_type='AUTO_EVALUATION')) "
                + "LEFT JOIN users u ON u.id=a.candidate_user_id "
                + "WHERE a.community_id=? AND a.status='IN_PROGRESS' AND a.candidate_user_id<>? ");
        args.add(communityId);args.add(actorId);
        if (designations) {
            String any="SELECT 1 FROM recruitment_stage_deciders d "
                + "WHERE d.community_id=ras.community_id AND d.stage_id=ras.stage_id";
            sql.append("AND (EXISTS (").append(any)
                .append(" AND (d.user_id=? OR EXISTS (SELECT 1 FROM community_team_role_assignments x ")
                .append("JOIN community_team_roles t ON t.id=x.role_id ")
                .append("AND t.community_id=x.community_id AND t.active=1 ")
                .append("WHERE x.community_id=d.community_id AND x.role_id=d.role_id AND x.user_id=?)))");
            args.add(actorId);args.add(actorId);
            if (manager) sql.append(" OR NOT EXISTS (").append(any).append(")");
            sql.append(") ");
        }
        if (beforeId!=null) { sql.append("AND a.id<? ");args.add(beforeId); }
        sql.append("ORDER BY a.id DESC LIMIT ?");args.add(limit);
        return jdbc.query(sql.toString(),(rs,n)->new Row(
            rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getInt(4),rs.getString(5),
            rs.getLong(6),rs.getString(7),
            rs.getObject(8,LocalDateTime.class).toInstant(ZoneOffset.UTC),
            rs.getString(9),rs.getInt(10),rs.getInt(11),rs.getBoolean(12),
            rs.getLong(13),rs.getBoolean(14)),args.toArray());
    }

    private static String votes(String filter) {
        return "SELECT COUNT(*) FROM recruitment_stage_votes v "
            + "WHERE v.community_id=ras.community_id AND v.application_id=ras.application_id "
            + "AND v.stage_id=ras.stage_id" + filter;
    }
}
