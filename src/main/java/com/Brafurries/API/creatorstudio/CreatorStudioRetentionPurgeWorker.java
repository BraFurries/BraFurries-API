package com.Brafurries.API.creatorstudio;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs only after the retention job's separate feature gates are enabled.
 * Each deletion rechecks status and elapsed calendar year under a row lock.
 * Children and parent are deleted in the SAME transaction; no cascade DDL.
 */
@Service
public class CreatorStudioRetentionPurgeWorker {
    private final JdbcTemplate jdbc;

    public CreatorStudioRetentionPurgeWorker(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public boolean purgeEligibleCommission(long id) {
        // Acquire the parent lock FIRST, before evaluating any notice or hold.
        // The webhook, hold service and commission edits serialize on this row.
        // A predicate evaluated while waiting for the lock could otherwise
        // observe stale delivery evidence and authorize an irreversible purge.
        List<Integer> owners = jdbc.query("""
            SELECT owner_user_id FROM creator_studio_commissions
             WHERE id=? FOR UPDATE
            """, (rs, n) -> rs.getInt("owner_user_id"), id);
        if (owners.isEmpty()) return false;
        int ownerId = owners.get(0);

        // Re-evaluate every precondition AFTER acquiring the parent lock.
        // Use an explicit locking read; no optimistic/snapshot-only shortcut.
        List<Long> eligible = jdbc.query("""
            SELECT id FROM creator_studio_commissions
             WHERE id=? AND owner_user_id=? AND status='COMPLETED'
               AND completed_at IS NOT NULL
               AND completed_at<=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 364 DAY)
               AND DATE_ADD(completed_at,INTERVAL 1 YEAR)<=UTC_TIMESTAMP(6)
               AND NOT EXISTS (
                   SELECT 1 FROM creator_studio_retention_holds h
                    WHERE h.owner_user_id=creator_studio_commissions.owner_user_id
                      AND h.commission_id=creator_studio_commissions.id
                      AND h.active=1
               )
               AND EXISTS (
                   SELECT 1 FROM creator_studio_retention_notices n
                    WHERE n.owner_user_id=creator_studio_commissions.owner_user_id
                      AND n.commission_id=creator_studio_commissions.id
                      AND n.completed_at=creator_studio_commissions.completed_at
                      AND n.notice_kind='D30' AND n.status='SENT' AND n.sent_at IS NOT NULL
                      AND n.delivery_state='SERVER_ACCEPTED'
                      AND n.delivery_evidence_at IS NOT NULL
                      AND n.delivery_provider IS NOT NULL
                      AND n.delivery_event_ref IS NOT NULL
               )
               AND EXISTS (
                   SELECT 1 FROM creator_studio_retention_notices n
                    WHERE n.owner_user_id=creator_studio_commissions.owner_user_id
                      AND n.commission_id=creator_studio_commissions.id
                      AND n.completed_at=creator_studio_commissions.completed_at
                      AND n.notice_kind='D7' AND n.status='SENT' AND n.sent_at IS NOT NULL
                      AND n.delivery_state='SERVER_ACCEPTED'
                      AND n.delivery_evidence_at IS NOT NULL
                      AND n.delivery_provider IS NOT NULL
                      AND n.delivery_event_ref IS NOT NULL
               )
             FOR UPDATE
            """, (rs, n) -> rs.getLong("id"), id, ownerId);
        if (eligible.size()!=1) return false;

        // Exact composite owner+commission conditions are important here:
        // no other artist's data is ever addressed by a child deletion.
        jdbc.update("""
            DELETE FROM creator_studio_activity
             WHERE owner_user_id=? AND commission_id=?
            """, ownerId, id);
        jdbc.update("""
            DELETE FROM creator_studio_reference_links
             WHERE owner_user_id=? AND commission_id=?
            """, ownerId, id);
        jdbc.update("""
            DELETE FROM creator_studio_commission_steps
             WHERE owner_user_id=? AND commission_id=?
            """, ownerId, id);
        jdbc.update("""
            DELETE FROM creator_studio_order_sharing
             WHERE owner_user_id=? AND commission_id=?
            """, ownerId, id);
        jdbc.update("""
            DELETE FROM creator_studio_pending_notices
             WHERE owner_user_id=? AND commission_id=?
            """, ownerId, id);
        // Historical notice rows (including old completion epochs) and
        // released holds must be removed before the parent due to RESTRICT FKs.
        jdbc.update("""
            DELETE FROM creator_studio_retention_notices
             WHERE owner_user_id=? AND commission_id=?
            """, ownerId, id);
        jdbc.update("""
            DELETE FROM creator_studio_retention_holds
             WHERE owner_user_id=? AND commission_id=? AND active=0
            """, ownerId, id);
        int parent = jdbc.update("""
            DELETE FROM creator_studio_commissions
             WHERE owner_user_id=? AND id=? AND status='COMPLETED'
               AND completed_at IS NOT NULL
               AND completed_at<=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 364 DAY)
               AND DATE_ADD(completed_at,INTERVAL 1 YEAR)<=UTC_TIMESTAMP(6)
               AND NOT EXISTS (
                   SELECT 1 FROM creator_studio_retention_holds h
                    WHERE h.owner_user_id=creator_studio_commissions.owner_user_id
                      AND h.commission_id=creator_studio_commissions.id
                      AND h.active=1
               )
            """, ownerId, id);
        if (parent != 1) {
            throw new IllegalStateException("Commission changed during locked retention purge");
        }
        CreatorStudioClientNotes.dropOrphans(jdbc, ownerId);
        return true;
    }
}
