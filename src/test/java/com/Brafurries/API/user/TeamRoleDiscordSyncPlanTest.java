package com.Brafurries.API.user;

import com.Brafurries.API.user.TeamRoleDiscordSyncService.ExistingRow;
import com.Brafurries.API.user.TeamRoleDiscordSyncService.Plan;
import com.Brafurries.API.user.TeamRoleDiscordSyncService.Released;
import com.Brafurries.API.user.TeamRoleDiscordSyncService.Target;
import com.Brafurries.API.entity.user.UserCommunityStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeamRoleDiscordSyncPlanTest {
    private static final long GUILD = 111L;
    private static final long STAFF = 900L;
    private static final long MOD = 901L;

    private static long[] link(int user, long role) {
        return new long[]{user, GUILD, role};
    }

    @Test
    void insertsOneRowPerLinkedDiscordRoleForTheMembersOwnAccount() {
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7),
            List.of(link(7, STAFF), link(7, MOD), link(7, STAFF)),
            Map.of(5001L, 7),
            Map.of(5001L, 7),
            List.of(),
            null);

        assertEquals(Set.of(new Target(GUILD, 5001L, STAFF), new Target(GUILD, 5001L, MOD)),
            plan.inserts().keySet());
        assertTrue(plan.inserts().values().stream().allMatch(user -> user == 7));
        assertTrue(plan.deactivate().isEmpty());
    }

    @Test
    void severalDiscordAccountsOnOneUserGrantNothingAndRevokeWhatExisted() {
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7),
            List.of(link(7, STAFF)),
            Map.of(5001L, 7, 5002L, 7),
            Map.of(5001L, 7, 5002L, 7),
            List.of(new ExistingRow(1, new Target(GUILD, 5001L, STAFF), 7, true)),
            null);

        assertTrue(plan.inserts().isEmpty());
        assertEquals(Set.of(1L), plan.deactivate());
    }

    @Test
    void unchangedStateWritesNothing() {
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7),
            List.of(link(7, STAFF)),
            Map.of(5001L, 7),
            Map.of(5001L, 7),
            List.of(new ExistingRow(1, new Target(GUILD, 5001L, STAFF), 7, true)),
            null);

        assertTrue(plan.isEmpty());
    }

    @Test
    void lostInternalRoleSchedulesRemovalAndRegainedRoleReactivates() {
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7),
            List.of(link(7, MOD)),
            Map.of(5001L, 7),
            Map.of(5001L, 7),
            List.of(
                new ExistingRow(1, new Target(GUILD, 5001L, STAFF), 7, true),
                new ExistingRow(2, new Target(GUILD, 5001L, MOD), 7, false)),
            null);

        assertEquals(Set.of(1L), plan.deactivate());
        assertEquals(Map.of(2L, 7), plan.activate());
        assertTrue(plan.inserts().isEmpty());
        assertTrue(plan.release().isEmpty());
    }

    @Test
    void alreadyRemovedRowIsLeftAlone() {
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7), List.of(), Map.of(5001L, 7), Map.of(5001L, 7),
            List.of(new ExistingRow(1, new Target(GUILD, 5001L, STAFF), 7, false)),
            null);

        assertTrue(plan.isEmpty());
    }

    @Test
    void unlinkedAccountLosesRole() {
        // Account 5002 was unlinked from user 7: no owner any more.
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7),
            List.of(link(7, STAFF)),
            Map.of(5001L, 7),
            Map.of(5001L, 7),
            List.of(new ExistingRow(1, new Target(GUILD, 5002L, STAFF), 7, true)),
            null);

        assertEquals(Set.of(1L), plan.deactivate());
        assertEquals(Set.of(new Target(GUILD, 5001L, STAFF)), plan.inserts().keySet());
    }

    @Test
    void accountMovedToAnotherUserIsNeverStrippedOnTheirBehalf() {
        // Identity merge moved account 5002 to user 8, who is not being recomputed.
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7),
            List.of(),
            Map.of(),
            Map.of(5002L, 8),
            List.of(new ExistingRow(1, new Target(GUILD, 5002L, STAFF), 7, true)),
            null);

        assertTrue(plan.isEmpty());
    }

    @Test
    void ownerIsRewrittenWhenAccountChangedHands() {
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(8),
            List.of(link(8, STAFF)),
            Map.of(5002L, 8),
            Map.of(5002L, 8),
            List.of(new ExistingRow(1, new Target(GUILD, 5002L, STAFF), null, true)),
            null);

        assertEquals(Map.of(1L, 8), plan.owner());
        assertTrue(plan.inserts().isEmpty());
    }

    @Test
    void removedLinkReleasesOnlyThatDiscordRole() {
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7),
            List.of(),
            Map.of(5001L, 7),
            Map.of(5001L, 7),
            List.of(
                new ExistingRow(1, new Target(GUILD, 5001L, STAFF), 7, true),
                new ExistingRow(2, new Target(GUILD, 5001L, MOD), 7, true)),
            new Released(GUILD, STAFF));

        assertEquals(Set.of(1L), plan.release());
        assertEquals(Set.of(2L), plan.deactivate());
    }

    @Test
    void discordRoleStillRequiredByAnotherInternalRoleIsKept() {
        // Two internal roles link STAFF; one link removed, the other still requires it.
        Plan plan = TeamRoleDiscordSyncService.plan(
            Set.of(7),
            List.of(link(7, STAFF)),
            Map.of(5001L, 7),
            Map.of(5001L, 7),
            List.of(new ExistingRow(1, new Target(GUILD, 5001L, STAFF), 7, true)),
            new Released(GUILD, STAFF));

        assertTrue(plan.isEmpty());
    }

    private static UserCommunityStatus membership(Boolean present, Boolean banned, Boolean approvalRequired, Boolean approved) {
        UserCommunityStatus status = new UserCommunityStatus();
        status.setIsPresent(present);
        status.setBanned(banned);
        status.setApprovalRequired(approvalRequired);
        status.setApproved(approved);
        return status;
    }

    @Test
    void platformRuleAcceptsLegacyApprovedMembersWithUnknownApplicability() {
        assertTrue(TeamRoleDiscordSyncService.platformActive(membership(true, false, null, true)));
        assertTrue(TeamRoleDiscordSyncService.platformActive(membership(true, false, false, false)));
        assertTrue(TeamRoleDiscordSyncService.platformActive(membership(true, null, true, true)));
        assertFalse(TeamRoleDiscordSyncService.platformActive(membership(true, false, null, false)));
        assertFalse(TeamRoleDiscordSyncService.platformActive(membership(true, false, true, false)));
        assertFalse(TeamRoleDiscordSyncService.platformActive(membership(true, true, false, true)));
        assertFalse(TeamRoleDiscordSyncService.platformActive(membership(false, false, false, true)));
        assertFalse(TeamRoleDiscordSyncService.platformActive(membership(null, false, false, true)));
    }
}
