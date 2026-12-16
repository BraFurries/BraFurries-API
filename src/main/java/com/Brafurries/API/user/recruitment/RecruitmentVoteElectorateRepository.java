package com.Brafurries.API.user.recruitment;

import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Immutable snapshot storage only; callers must hold the application lock and
 * resolve eligibility using the canonical Community authorization service.
 * Runtime access goes through {@link RecruitmentVoteLifecycle}.
 */
@Repository
@Transactional(propagation=Propagation.MANDATORY)
public class RecruitmentVoteElectorateRepository {
    private final JdbcTemplate jdbc;

    public RecruitmentVoteElectorateRepository(JdbcTemplate jdbc) {
        this.jdbc=jdbc;
    }

    public record Snapshot(Set<Integer> voters) {
        public Snapshot {
            voters=Set.copyOf(voters);
        }
    }

    /** Current read: no header means a legacy/uninitialized stage, not an empty group. */
    public Optional<Snapshot> loadLocked(Integer communityId,long applicationId,long stageId) {
        var headers=jdbc.query(
            "SELECT member_count FROM recruitment_vote_electorates "
                + "WHERE community_id=? AND application_id=? AND stage_id=? FOR UPDATE",
            (rs,n)->rs.getLong(1),communityId,applicationId,stageId);
        if (headers.isEmpty()) return Optional.empty();
        var members=jdbc.query(
            "SELECT voter_user_id FROM recruitment_vote_electorate_members "
                + "WHERE community_id=? AND application_id=? AND stage_id=? "
                + "ORDER BY voter_user_id FOR UPDATE",
            (rs,n)->rs.getInt(1),communityId,applicationId,stageId);
        if (headers.size()!=1 || headers.get(0)!=members.size())
            throw new IllegalStateException("Eleitorado persistido incompleto");
        return Optional.of(new Snapshot(Set.copyOf(members)));
    }

    /** Plain read: a snapshot exists for this stage and does not list the user. */
    public boolean excludes(Integer communityId,long applicationId,long stageId,int userId) {
        Integer count=jdbc.queryForObject(
            "SELECT COUNT(*) FROM recruitment_vote_electorates e "
                + "WHERE e.community_id=? AND e.application_id=? AND e.stage_id=? "
                + "AND NOT EXISTS (SELECT 1 FROM recruitment_vote_electorate_members m "
                + "WHERE m.community_id=e.community_id AND m.application_id=e.application_id "
                + "AND m.stage_id=e.stage_id AND m.voter_user_id=?)",
            Integer.class,communityId,applicationId,stageId,userId);
        return count!=null && count>0;
    }

    /**
     * Insert exactly once; never overwrite a previous snapshot. Header and
     * members share the caller's transaction; any insert failure must roll back.
     * The caller must not catch a persistence failure and commit partial state.
     */
    public Snapshot create(Integer communityId,long applicationId,long stageId,Set<Integer> voters) {
        if (communityId==null || communityId<=0 || applicationId<=0 || stageId<=0 ||
            voters==null || voters.stream().anyMatch(id->id==null || id<=0))
            throw new IllegalArgumentException("Eleitorado inválido");
        var snapshot=new Snapshot(voters);
        jdbc.update("INSERT INTO recruitment_vote_electorates "
            + "(community_id,application_id,stage_id,member_count) VALUES (?,?,?,?)",
            communityId,applicationId,stageId,snapshot.voters().size());
        if (!snapshot.voters().isEmpty()) {
            var rows=snapshot.voters().stream().sorted()
                .map(id->new Object[]{communityId,applicationId,stageId,id}).toList();
            jdbc.batchUpdate("INSERT INTO recruitment_vote_electorate_members "
                + "(community_id,application_id,stage_id,voter_user_id) VALUES (?,?,?,?)",rows);
        }
        return snapshot;
    }
}
