package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentDraftDtos.*;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * SQL access for the draft-only recruitment foundation.
 * Always filters by community_id. No schema mutation is performed in the API.
 *
 * Requires Database V20261021_001; controllers are disabled until explicitly
 * enabled for the approved Community after the DB migration is applied.
 */
@Repository
public class RecruitmentDraftRepository {
    private final JdbcTemplate jdbc;

    private static final RowMapper<ProcessResponse> PROCESS_MAPPER = (rs, row) ->
        new ProcessResponse(
            rs.getLong("id"),
            rs.getInt("community_id"),
            rs.getString("title"),
            rs.getString("description"),
            rs.getString("status"),
            rs.getString("visibility"),
            rs.getString("enrollment_status"),
            rs.getInt("draft_version"),
            rs.getLong("draft_revision")
        );

    private static final RowMapper<StageResponse> STAGE_MAPPER = (rs, row) ->
        new StageResponse(
            rs.getLong("id"),
            rs.getLong("process_id"),
            rs.getLong("process_version_id"),
            rs.getInt("position"),
            rs.getString("internal_name"),
            rs.getString("public_name"),
            StageType.valueOf(rs.getString("stage_type"))
        );

    public RecruitmentDraftRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ProcessResponse> list(Integer communityId) {
        return jdbc.query(
            "SELECT p.id,p.community_id,p.title,p.description,p.status,p.visibility,"
                + "p.enrollment_status,p.draft_revision,COALESCE(MAX(v.version_number),0) AS draft_version "
                + "FROM recruitment_processes p "
                + "LEFT JOIN recruitment_process_versions v "
                + "ON v.community_id=p.community_id AND v.process_id=p.id "
                + "AND v.status='DRAFT' "
                + "WHERE p.community_id=? "
                + "GROUP BY p.id,p.community_id,p.title,p.description,p.status,"
                + "p.visibility,p.enrollment_status,p.draft_revision "
                + "ORDER BY p.id DESC",
            PROCESS_MAPPER,
            communityId
        );
    }

    public ProcessResponse find(Integer communityId, Long processId) {
        List<ProcessResponse> values = jdbc.query(
            "SELECT p.id,p.community_id,p.title,p.description,p.status,p.visibility,"
                + "p.enrollment_status,p.draft_revision,COALESCE(MAX(v.version_number),0) AS draft_version "
                + "FROM recruitment_processes p "
                + "LEFT JOIN recruitment_process_versions v "
                + "ON v.community_id=p.community_id AND v.process_id=p.id "
                + "AND v.status='DRAFT' "
                + "WHERE p.community_id=? AND p.id=? "
                + "GROUP BY p.id,p.community_id,p.title,p.description,p.status,"
                + "p.visibility,p.enrollment_status,p.draft_revision",
            PROCESS_MAPPER, communityId, processId
        );
        return values.isEmpty() ? null : values.get(0);
    }

    public Long create(Integer communityId, Integer creatorId, String title, String description) {
        Long processId = insert(
            "INSERT INTO recruitment_processes "
                + "(community_id,title,description,created_by_user_id) VALUES (?,?,?,?)",
            communityId, title, description, creatorId
        );
        insert(
            "INSERT INTO recruitment_process_versions "
                + "(community_id,process_id,version_number,created_by_user_id) "
                + "VALUES (?,?,1,?)",
            communityId, processId, creatorId
        );
        return processId;
    }

    /** Returns false when the process does not exist or is no longer a draft. */
    public boolean updateDraft(Integer communityId, Long processId, String title, String description, Long expectedRevision) {
        return jdbc.update(
            "UPDATE recruitment_processes SET title=?,description=?,"
                + "draft_revision=draft_revision+1 "
                + "WHERE community_id=? AND id=? AND status='DRAFT' AND draft_revision=?",
            title, description, communityId, processId, expectedRevision
        ) == 1;
    }

    /** Name and description only: they never feed candidacies, so no revision bump. */
    public boolean updateMetadata(Integer communityId, Long processId, String title, String description) {
        return jdbc.update(
            "UPDATE recruitment_processes SET title=?,description=? "
                + "WHERE community_id=? AND id=? AND status NOT IN ('DRAFT','ARCHIVED')",
            title, description, communityId, processId
        ) == 1;
    }

    /** Stops intake for good; running candidacies are left untouched. */
    public boolean cancel(Integer communityId, Long processId) {
        return jdbc.update(
            "UPDATE recruitment_processes SET status='CANCELLED',enrollment_status='CLOSED',visibility='PRIVATE',"
                + "draft_revision=draft_revision+1 "
                + "WHERE community_id=? AND id=? AND status IN ('ACTIVE','PAUSED','SCHEDULED')",
            communityId, processId
        ) == 1;
    }

    /** True while intake is really running: flagged OPEN and the deadline has not passed. */
    public boolean enrollmentRunning(Integer communityId, Long processId) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM recruitment_processes WHERE community_id=? AND id=? "
                + "AND enrollment_status='OPEN' "
                + "AND (enrollment_ends_at IS NULL OR enrollment_ends_at>UTC_TIMESTAMP(6))",
            Integer.class, communityId, processId
        );
        return count != null && count > 0;
    }

    /** Candidacies still waiting for a decision or publication. */
    public int pendingApplications(Integer communityId, Long processId) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM recruitment_applications WHERE community_id=? AND process_id=? "
                + "AND status IN ('IN_PROGRESS','ON_HOLD','AWAITING_PUBLICATION')",
            Integer.class, communityId, processId
        );
        return count == null ? 0 : count;
    }

    /** The guard repeats the preconditions so a concurrent change cannot slip past the service. */
    public boolean archive(Integer communityId, Long processId) {
        return jdbc.update(
            "UPDATE recruitment_processes p SET p.status='ARCHIVED',p.enrollment_status='CLOSED',p.visibility='PRIVATE',"
                + "p.draft_revision=p.draft_revision+1 "
                + "WHERE p.community_id=? AND p.id=? AND p.status<>'ARCHIVED' "
                + "AND NOT (p.enrollment_status='OPEN' "
                + "AND (p.enrollment_ends_at IS NULL OR p.enrollment_ends_at>UTC_TIMESTAMP(6))) "
                + "AND NOT EXISTS (SELECT 1 FROM recruitment_applications a "
                + "WHERE a.community_id=p.community_id AND a.process_id=p.id "
                + "AND a.status IN ('IN_PROGRESS','ON_HOLD','AWAITING_PUBLICATION'))",
            communityId, processId
        ) == 1;
    }

    /**
     * Hard delete, only for a draft that was never published and has no candidacy.
     * Locks the process row first so a concurrent publish cannot race the cleanup.
     */
    public boolean deleteNeverPublished(Integer communityId, Long processId) {
        List<String> locked = jdbc.queryForList(
            "SELECT status FROM recruitment_processes WHERE community_id=? AND id=? FOR UPDATE",
            String.class, communityId, processId
        );
        if (locked.isEmpty() || !"DRAFT".equals(locked.get(0))) return false;
        Integer blockers = jdbc.queryForObject(
            "SELECT (SELECT COUNT(*) FROM recruitment_process_versions "
                + "WHERE community_id=? AND process_id=? AND status<>'DRAFT') "
                + "+ (SELECT COUNT(*) FROM recruitment_applications "
                + "WHERE community_id=? AND process_id=?)",
            Integer.class, communityId, processId, communityId, processId
        );
        if (blockers == null || blockers > 0) return false;
        String versions = "(SELECT id FROM recruitment_process_versions WHERE community_id=? AND process_id=?)";
        for (String table : List.of("recruitment_stage_deciders", "recruitment_stage_reviewers",
            "recruitment_stage_attempt_policies")) {
            jdbc.update("DELETE FROM " + table + " WHERE community_id=? AND process_version_id IN " + versions,
                communityId, communityId, processId);
        }
        jdbc.update("DELETE FROM recruitment_stages WHERE community_id=? AND process_id=?",
            communityId, processId);
        jdbc.update("DELETE FROM recruitment_process_versions WHERE community_id=? AND process_id=?",
            communityId, processId);
        return jdbc.update("DELETE FROM recruitment_processes WHERE community_id=? AND id=?",
            communityId, processId) == 1;
    }

    public List<StageResponse> stages(Integer communityId, Long processId) {
        return jdbc.query(
            "SELECT s.id,s.process_id,s.process_version_id,s.position,"
                + "s.internal_name,s.public_name,s.stage_type "
                + "FROM recruitment_stages s "
                + "JOIN recruitment_process_versions v "
                + "ON v.community_id=s.community_id AND v.process_id=s.process_id "
                + "AND v.id=s.process_version_id "
                + "WHERE s.community_id=? AND s.process_id=? AND v.status='DRAFT' "
                + "ORDER BY s.position,s.id",
            STAGE_MAPPER, communityId, processId
        );
    }

    /** Published metadata only, matching the latest published version used by intake. */
    public List<StageResponse> publishedStages(Integer communityId, Long processId) {
        return jdbc.query(
            "SELECT s.id,s.process_id,s.process_version_id,s.position,"
                + "s.internal_name,s.public_name,s.stage_type FROM recruitment_stages s "
                + "JOIN recruitment_process_versions v ON v.community_id=s.community_id "
                + "AND v.process_id=s.process_id AND v.id=s.process_version_id "
                + "JOIN recruitment_processes p ON p.community_id=v.community_id AND p.id=v.process_id "
                + "WHERE s.community_id=? AND s.process_id=? AND p.status<>'DRAFT' "
                + "AND v.status='PUBLISHED' AND v.id=(SELECT latest.id "
                + "FROM recruitment_process_versions latest WHERE latest.community_id=s.community_id "
                + "AND latest.process_id=s.process_id AND latest.status='PUBLISHED' "
                + "ORDER BY latest.version_number DESC LIMIT 1) ORDER BY s.position,s.id",
            STAGE_MAPPER, communityId, processId
        );
    }

    /**
     * Locks the draft process row to serialize position allocation. Published
     * or missing processes are not eligible for stage changes.
     */
    public StageResponse appendDraftStage(
        Integer communityId, Long processId, String internalName,
        String publicName, StageType stageType, Long expectedRevision
    ) {
        List<Long> locked = jdbc.query(
            "SELECT id FROM recruitment_processes "
                + "WHERE community_id=? AND id=? AND status='DRAFT' FOR UPDATE",
            (rs, row) -> rs.getLong(1), communityId, processId
        );
        if (locked.isEmpty()) {
            return null;
        }
        // While holding the process lock, only the editor with the currently
        // observed revision may change this draft. A failed write rolls back.
        if (jdbc.update(
            "UPDATE recruitment_processes SET draft_revision=draft_revision+1 "
                + "WHERE community_id=? AND id=? AND status='DRAFT' AND draft_revision=?",
            communityId, processId, expectedRevision
        ) != 1) {
            throw new org.springframework.dao.OptimisticLockingFailureException(
                "O rascunho foi alterado por outro gestor"
            );
        }
        List<Long> drafts = jdbc.query(
            "SELECT id FROM recruitment_process_versions "
                + "WHERE community_id=? AND process_id=? AND status='DRAFT' "
                + "ORDER BY version_number DESC LIMIT 1",
            (rs, row) -> rs.getLong(1), communityId, processId
        );
        if (drafts.isEmpty()) {
            return null;
        }
        long versionId = drafts.get(0);
        Integer position = jdbc.queryForObject(
            "SELECT COALESCE(MAX(position),0)+1 FROM recruitment_stages "
                + "WHERE community_id=? AND process_version_id=?",
            Integer.class, communityId, versionId
        );
        if (position == null || position < 1) {
            throw new DataIntegrityViolationException("Invalid next stage position");
        }
        Long id = insert(
            "INSERT INTO recruitment_stages "
                + "(community_id,process_id,process_version_id,position,"
                + "internal_name,public_name,stage_type) VALUES (?,?,?,?,?,?,?)",
            communityId, processId, versionId, position,
            internalName, publicName, stageType.name()
        );
        return new StageResponse(id, processId, versionId, position,
            internalName, publicName, stageType);
    }

    private Long insert(String sql, Object... parameters) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                sql, Statement.RETURN_GENERATED_KEYS
            );
            for (int i = 0; i < parameters.length; i++) {
                Object value = parameters[i];
                if (value == null) {
                    statement.setNull(i + 1, Types.VARCHAR);
                } else {
                    statement.setObject(i + 1, value);
                }
            }
            return statement;
        }, key);
        Number id = key.getKey();
        if (id == null) {
            throw new DataIntegrityViolationException("No generated recruitment ID");
        }
        return id.longValue();
    }
}
