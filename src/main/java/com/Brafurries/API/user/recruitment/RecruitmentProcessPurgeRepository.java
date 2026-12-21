package com.Brafurries.API.user.recruitment;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Hard delete of one process and everything hanging from it. The schema keeps RESTRICT foreign
 * keys on purpose, so rows are removed leaf-first inside the caller's transaction. Every statement
 * is scoped by Community; nothing here is reachable without the service's authorization.
 */
@Repository
class RecruitmentProcessPurgeRepository {
    private static final String APPLICATIONS =
        "(SELECT id FROM recruitment_applications WHERE community_id=? AND process_id=?)";
    private static final String ATTEMPTS =
        "(SELECT id FROM recruitment_candidate_attempts WHERE community_id=? AND application_id IN "
            + APPLICATIONS + ")";
    private static final String VERSIONS =
        "(SELECT id FROM recruitment_process_versions WHERE community_id=? AND process_id=?)";

    private final JdbcTemplate jdbc;

    RecruitmentProcessPurgeRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Locks the process row so a concurrent purge or publication cannot interleave. */
    String lockedTitle(Integer communityId, Long processId) {
        var rows = jdbc.queryForList(
            "SELECT title FROM recruitment_processes WHERE community_id=? AND id=? FOR UPDATE",
            String.class, communityId, processId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Returns how many rows were removed per table, for the audit trail. */
    Map<String, Integer> purge(Integer communityId, Long processId) {
        var removed = new LinkedHashMap<String, Integer>();
        // Candidate side, leaf first.
        removed.put("exam_notice_reads", jdbc.update(
            "DELETE FROM recruitment_exam_notice_reads WHERE community_id=? AND notice_id IN "
                + "(SELECT id FROM recruitment_exam_incident_notices WHERE community_id=? "
                + "AND application_id IN " + APPLICATIONS + ")",
            communityId, communityId, communityId, processId));
        removed.put("exam_incident_notices", byApplication("recruitment_exam_incident_notices", communityId, processId));
        removed.put("exam_block_appeals", byApplication("recruitment_exam_block_appeals", communityId, processId));
        removed.put("exam_reinstatements", byApplication("recruitment_exam_reinstatements", communityId, processId));
        removed.put("exam_integrity_events", byAttempt("recruitment_exam_integrity_events", communityId, processId));
        removed.put("attempt_grades", byAttempt("recruitment_candidate_attempt_grades", communityId, processId));
        // Decisions point at attempts and application stages; votes point at assessments.
        removed.put("stage_decisions", byApplication("recruitment_stage_decisions", communityId, processId));
        removed.put("stage_votes", byApplication("recruitment_stage_votes", communityId, processId));
        removed.put("vote_electorate_members", byApplication("recruitment_vote_electorate_members", communityId, processId));
        removed.put("vote_electorates", byApplication("recruitment_vote_electorates", communityId, processId));
        removed.put("stage_assessments", byApplication("recruitment_stage_assessments", communityId, processId));
        removed.put("candidate_attempts", byApplication("recruitment_candidate_attempts", communityId, processId));
        removed.put("application_answers", byApplication("recruitment_application_answers", communityId, processId));
        removed.put("application_stages", byApplication("recruitment_application_stages", communityId, processId));
        removed.put("applications", jdbc.update(
            "DELETE FROM recruitment_applications WHERE community_id=? AND process_id=?",
            communityId, processId));
        // Process definition.
        for (String table : new String[] {"recruitment_stage_deciders", "recruitment_stage_reviewers",
            "recruitment_stage_attempt_policies"}) {
            removed.put(table.substring("recruitment_".length()), jdbc.update(
                "DELETE FROM " + table + " WHERE community_id=? AND process_version_id IN " + VERSIONS,
                communityId, communityId, processId));
        }
        removed.put("stages", jdbc.update(
            "DELETE FROM recruitment_stages WHERE community_id=? AND process_version_id IN " + VERSIONS,
            communityId, communityId, processId));
        removed.put("versions", jdbc.update(
            "DELETE FROM recruitment_process_versions WHERE community_id=? AND process_id=?",
            communityId, processId));
        removed.put("process", jdbc.update(
            "DELETE FROM recruitment_processes WHERE community_id=? AND id=?", communityId, processId));
        return removed;
    }

    private int byApplication(String table, Integer communityId, Long processId) {
        return jdbc.update("DELETE FROM " + table + " WHERE community_id=? AND application_id IN "
            + APPLICATIONS, communityId, communityId, processId);
    }

    private int byAttempt(String table, Integer communityId, Long processId) {
        return jdbc.update("DELETE FROM " + table + " WHERE community_id=? AND attempt_id IN "
            + ATTEMPTS, communityId, communityId, communityId, processId);
    }
}
