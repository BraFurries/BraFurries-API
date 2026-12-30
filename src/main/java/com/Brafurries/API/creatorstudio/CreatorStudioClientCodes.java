package com.Brafurries.API.creatorstudio;

import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The code an artist sends so a client can follow every order from their own
 * account. It works once, for whoever uses it first. With 31^10 possibilities
 * it cannot be found by trying. Callers hold the client's orders locked.
 */
final class CreatorStudioClientCodes {
    /** No 0/O or 1/I/L: people type it from a phone. Same set as the database check. */
    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final int LENGTH = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private CreatorStudioClientCodes() {}

    /** Keeps the code that already exists, and makes none for a client who is already linked. */
    static void ensure(JdbcTemplate jdbc, int ownerId, long orderId) {
        jdbc.update("""
            INSERT INTO creator_studio_client_codes(owner_user_id,client_name,code,created_at)
            SELECT c.owner_user_id,c.client_name,?,UTC_TIMESTAMP(6)
              FROM creator_studio_commissions c
             WHERE c.owner_user_id=? AND c.id=?
               AND NOT EXISTS (SELECT 1 FROM creator_studio_client_accounts a
                    WHERE a.owner_user_id=c.owner_user_id AND a.linked_client_name=c.client_name)
               AND NOT EXISTS (SELECT 1 FROM creator_studio_client_codes k
                    WHERE k.owner_user_id=c.owner_user_id AND k.client_name=c.client_name)
            """, generate(), ownerId, orderId);
    }

    static void drop(JdbcTemplate jdbc, int ownerId, long orderId) {
        jdbc.update("""
            DELETE FROM creator_studio_client_codes
             WHERE owner_user_id=? AND client_name=(SELECT client_name FROM creator_studio_commissions
                    WHERE owner_user_id=? AND id=?)
            """, ownerId, ownerId, orderId);
    }

    static String find(JdbcTemplate jdbc, int ownerId, long orderId) {
        List<String> codes = jdbc.query("""
            SELECT k.code FROM creator_studio_client_codes k
              JOIN creator_studio_commissions c ON c.owner_user_id=k.owner_user_id AND c.client_name=k.client_name
             WHERE c.owner_user_id=? AND c.id=?
            """, (rs, n) -> rs.getString("code"), ownerId, orderId);
        return codes.isEmpty() ? null : codes.get(0).substring(0, 5) + "-" + codes.get(0).substring(5);
    }

    /** Accepts it with or without the hyphen, spaces and capitals; null when it cannot be a code. */
    static String normalize(String typed) {
        if (typed == null || typed.length() > 40) return null;
        String code = typed.toUpperCase(Locale.ROOT).replaceAll("[\\s-]", "");
        return code.length() == LENGTH && code.chars().allMatch(c -> ALPHABET.indexOf(c) >= 0) ? code : null;
    }

    private static String generate() {
        StringBuilder code = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return code.toString();
    }
}
