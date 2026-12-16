package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.recruitment.RecruitmentHumanReviewRepository.StageIdentity;
import java.sql.Statement;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** Final decider designations; schema is owned by Database, every access repeats community_id. */
@Repository
public class RecruitmentStageDeciderRepository {
    private final JdbcTemplate jdbc;
    public RecruitmentStageDeciderRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public record Decider(long id,long stageId,Integer userId,Integer roleId) {}

    public List<Decider> list(Integer communityId,long stageId) {
        return jdbc.query(
            "SELECT id,stage_id,user_id,role_id FROM recruitment_stage_deciders "
                + "WHERE community_id=? AND stage_id=? ORDER BY id",
            (rs,row)->new Decider(rs.getLong(1),rs.getLong(2),
                (Integer)rs.getObject(3),(Integer)rs.getObject(4)),
            communityId,stageId);
    }

    public boolean configured(Integer communityId,long stageId) {
        Integer count=jdbc.queryForObject(
            "SELECT COUNT(*) FROM recruitment_stage_deciders WHERE community_id=? AND stage_id=?",
            Integer.class,communityId,stageId);
        return count!=null && count>0;
    }

    /** Direct designation, or an active Community role currently held by the user. */
    public boolean designated(Integer communityId,long stageId,int userId) {
        Integer count=jdbc.queryForObject(
            "SELECT COUNT(*) FROM recruitment_stage_deciders d "
                + "WHERE d.community_id=? AND d.stage_id=? AND (d.user_id=? OR EXISTS ("
                + "SELECT 1 FROM community_team_role_assignments x "
                + "JOIN community_team_roles r ON r.id=x.role_id "
                + "AND r.community_id=x.community_id AND r.active=1 "
                + "WHERE x.community_id=d.community_id AND x.role_id=d.role_id AND x.user_id=?))",
            Integer.class,communityId,stageId,userId,userId);
        return count!=null && count>0;
    }

    /** Stages of this application that are waiting and designate the user, directly or by role. */
    public java.util.Set<Long> pendingStages(Integer communityId,long applicationId,int userId) {
        return java.util.Set.copyOf(jdbc.query(
            "SELECT ras.stage_id FROM recruitment_application_stages ras "
                + "JOIN recruitment_applications a ON a.community_id=ras.community_id "
                + "AND a.id=ras.application_id AND a.status='IN_PROGRESS' "
                + "WHERE ras.community_id=? AND ras.application_id=? "
                + "AND (ras.status='AWAITING_REVIEW' OR (ras.status='AWAITING_CANDIDATE' "
                + "AND EXISTS (SELECT 1 FROM recruitment_stages s "
                + "WHERE s.community_id=ras.community_id AND s.id=ras.stage_id "
                + "AND s.stage_type='AUTO_EVALUATION'))) AND EXISTS ("
                + "SELECT 1 FROM recruitment_stage_deciders d "
                + "WHERE d.community_id=ras.community_id AND d.stage_id=ras.stage_id "
                + "AND (d.user_id=? OR EXISTS (SELECT 1 FROM community_team_role_assignments x "
                + "JOIN community_team_roles r ON r.id=x.role_id "
                + "AND r.community_id=x.community_id AND r.active=1 "
                + "WHERE x.community_id=d.community_id AND x.role_id=d.role_id "
                + "AND x.user_id=?)))",
            (rs,row)->rs.getLong(1),communityId,applicationId,userId,userId));
    }

    public long assign(Integer communityId,StageIdentity stage,
        Integer userId,Integer roleId,int creatorId) {
        var key=new GeneratedKeyHolder();
        jdbc.update(conn->{
            var s=conn.prepareStatement(
                "INSERT INTO recruitment_stage_deciders "
                    + "(community_id,process_version_id,stage_id,user_id,role_id,created_by_user_id) "
                    + "VALUES (?,?,?,?,?,?)",Statement.RETURN_GENERATED_KEYS);
            s.setInt(1,communityId);s.setLong(2,stage.processVersionId());
            s.setLong(3,stage.stageId());
            s.setObject(4,userId,java.sql.Types.INTEGER);
            s.setObject(5,roleId,java.sql.Types.INTEGER);
            s.setInt(6,creatorId);
            return s;
        },key);
        if (key.getKey()==null) throw new IllegalStateException("Designação sem ID");
        return key.getKey().longValue();
    }

    public boolean remove(Integer communityId,long stageId,long id) {
        return jdbc.update(
            "DELETE FROM recruitment_stage_deciders WHERE community_id=? AND stage_id=? AND id=?",
            communityId,stageId,id)==1;
    }
}
