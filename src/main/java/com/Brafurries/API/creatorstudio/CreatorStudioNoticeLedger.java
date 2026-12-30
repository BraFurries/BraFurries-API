package com.Brafurries.API.creatorstudio;

import org.springframework.jdbc.core.JdbcTemplate;

/** Remembers how an order was before it changed, so the notice can wait and compare. */
final class CreatorStudioNoticeLedger {
    /** Counted from the last change, so steps finished in a row become one notice. */
    static final int WAIT_MINUTES = 5;

    private CreatorStudioNoticeLedger() {}

    /** Call inside the change's own transaction, right before the first write to the order. */
    static void beforeChange(JdbcTemplate jdbc, int ownerId, long orderId) {
        if (jdbc.query("SELECT owner_user_id FROM creator_studio_discord_notices WHERE owner_user_id=? AND enabled=1",
                (rs, n) -> rs.getInt("owner_user_id"), ownerId).isEmpty()) return;
        jdbc.query("SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND id=? FOR UPDATE",
            (rs, n) -> rs.getLong("id"), ownerId, orderId);
        jdbc.update("""
            INSERT INTO creator_studio_pending_notices(commission_id,owner_user_id,before_status,before_done,due_at)
            SELECT c.id,c.owner_user_id,c.status,
                   COALESCE((SELECT GROUP_CONCAT(x.id ORDER BY x.id) FROM creator_studio_commission_steps x
                              WHERE x.commission_id=c.id AND x.status='DONE'),''),
                   UTC_TIMESTAMP(6)+INTERVAL ? MINUTE
              FROM creator_studio_commissions c
              LEFT JOIN creator_studio_order_sharing s ON s.commission_id=c.id AND s.owner_user_id=c.owner_user_id
             WHERE c.owner_user_id=? AND c.id=? AND COALESCE(s.public_mode,'NAME')<>'HIDDEN'
            ON DUPLICATE KEY UPDATE due_at=VALUES(due_at)
            """, WAIT_MINUTES, ownerId, orderId);
    }
}
