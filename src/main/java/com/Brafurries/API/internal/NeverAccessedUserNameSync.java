package com.Brafurries.API.internal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Keeps the platform name fields of people who never used the site equal to their Discord
 * identity. "Never accessed" is fail-closed: no password, no e-mail, no social login
 * identity, no session or one-time token and no social login event. Anyone with any of
 * those may have chosen their own names, which are never touched. Only users with exactly
 * one Discord account and not merged into another account are updated.
 */
@Component
public class NeverAccessedUserNameSync {
    static final int MAX_LENGTH = 32;

    private final JdbcTemplate jdbc;

    public NeverAccessedUserNameSync(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @return true when the platform names changed */
    public boolean sync(Integer userId, String discordUsername, String discordDisplayName) {
        if (userId == null) return false;
        String username = clip(discordUsername);
        if (username == null) return false;
        String displayName = clip(discordDisplayName);
        if (displayName == null) displayName = username;
        return jdbc.update("""
                UPDATE users u SET u.username=?, u.display_name=?
                WHERE u.id=?
                  AND (u.username IS NULL OR u.username<>? OR u.display_name IS NULL OR u.display_name<>?)
                  AND u.password_hash IS NULL AND u.email IS NULL AND u.merged_into_user_id IS NULL
                  AND NOT EXISTS (SELECT 1 FROM user_social_identities s WHERE s.user_id=u.id)
                  AND NOT EXISTS (SELECT 1 FROM user_refresh_tokens r WHERE r.user_id=u.id)
                  AND NOT EXISTS (SELECT 1 FROM user_tokens t WHERE t.user_id=u.id)
                  AND NOT EXISTS (SELECT 1 FROM user_social_login_events e WHERE e.user_id=u.id)
                  AND (SELECT COUNT(*) FROM user_discord d WHERE d.user_id=u.id AND d.discord_user_id>0)=1
                """, username, displayName, userId, username, displayName) == 1;
    }

    static String clip(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.codePointCount(0, trimmed.length()) <= MAX_LENGTH
            ? trimmed
            : trimmed.substring(0, trimmed.offsetByCodePoints(0, MAX_LENGTH));
    }
}
