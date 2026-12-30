package com.Brafurries.API.creatorstudio;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Keeps each client note tied to the orders it is about, and drops what would
 * outlive them, linked accounts included. A client is only the name the artist
 * typed, compared with the column's collation. Callers run these inside the
 * transaction that changed the orders.
 */
final class CreatorStudioClientNotes {
    static final int MAX_LENGTH = 2000;

    private CreatorStudioClientNotes() {}

    /** After an order got another client name: the note follows a renamed client. */
    static void follow(JdbcTemplate jdbc, int ownerId, String before, String after) {
        // Joined, not replaced, when the new name already had a note of its own.
        jdbc.update("""
            INSERT INTO creator_studio_client_notes(owner_user_id,client_name,notes,created_at,updated_at)
            SELECT n.owner_user_id,?,n.notes,n.created_at,UTC_TIMESTAMP(6)
              FROM creator_studio_client_notes n
             WHERE n.owner_user_id=? AND n.client_name=?
               AND NOT EXISTS (SELECT 1 FROM creator_studio_commissions c
                    WHERE c.owner_user_id=n.owner_user_id AND c.client_name=n.client_name)
            ON DUPLICATE KEY UPDATE
                notes=LEFT(CONCAT(creator_studio_client_notes.notes,'\n',VALUES(notes)),2000),
                updated_at=UTC_TIMESTAMP(6)
            """, after, ownerId, before);
        // The unused code may have been sent to whoever this order really belongs to.
        jdbc.update("DELETE FROM creator_studio_client_codes WHERE owner_user_id=? AND client_name=? AND client_name<>?",
            ownerId, before, after);
        dropOrphans(jdbc, ownerId);
    }

    /**
     * Nothing outlives the last order of its client. A linked account does not
     * follow a rename like the note does: the new name may be someone else.
     */
    static void dropOrphans(JdbcTemplate jdbc, int ownerId) {
        jdbc.update("""
            DELETE n FROM creator_studio_client_notes n
             WHERE n.owner_user_id=?
               AND NOT EXISTS (SELECT 1 FROM creator_studio_commissions c
                    WHERE c.owner_user_id=n.owner_user_id AND c.client_name=n.client_name)
            """, ownerId);
        jdbc.update("""
            DELETE a FROM creator_studio_client_accounts a
             WHERE a.owner_user_id=?
               AND NOT EXISTS (SELECT 1 FROM creator_studio_commissions c
                    WHERE c.owner_user_id=a.owner_user_id AND c.client_name=a.client_name)
            """, ownerId);
        jdbc.update("""
            DELETE k FROM creator_studio_client_codes k
             WHERE k.owner_user_id=?
               AND NOT EXISTS (SELECT 1 FROM creator_studio_commissions c
                    WHERE c.owner_user_id=k.owner_user_id AND c.client_name=k.client_name)
            """, ownerId);
    }
}
