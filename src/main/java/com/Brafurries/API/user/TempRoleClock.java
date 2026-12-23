package com.Brafurries.API.user;

/**
 * One clock for user_temp_roles.expiring_date: UTC (Database V20261223_003/004).
 *
 * Rows carry expiry_clock: 'UTC', or NULL = by origin as before the change:
 * LEGACY rows (Coddy assignTempRole) hold America/Sao_Paulo wall time, fixed
 * UTC-3, and MANUAL rows hold UTC. Readers use {@link #expiryUtc(String)} so each
 * row is read with its own clock; once V20261223_004 converts the old rows the
 * expression is a no-op. Mirrors Coddy's core/temp_role_clock.py.
 */
public final class TempRoleClock {
    private TempRoleClock() {
    }

    public static String expiryUtc(String alias) {
        String p = alias == null || alias.isBlank() ? "" : alias + ".";
        return "(CASE WHEN COALESCE(" + p + "expiry_clock, IF(" + p + "grant_source = 'MANUAL', 'UTC', 'LOCAL')) = 'UTC' "
            + "THEN " + p + "expiring_date ELSE " + p + "expiring_date + INTERVAL 3 HOUR END)";
    }
}
