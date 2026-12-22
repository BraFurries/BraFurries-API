package com.Brafurries.API.user;

import com.Brafurries.API.internal.NeverAccessedUserNameSyncTestAccess;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CommunityMemberIdentityTest {
    @Test
    void searchIgnoresLeadingAtSigns() {
        assertEquals("mauserzito_", CommunityTeamAssignmentService.normalizeSearch(" @mauserzito_ "));
        assertEquals("fox", CommunityTeamAssignmentService.normalizeSearch("@@ fox"));
        assertNull(CommunityTeamAssignmentService.normalizeSearch(" @ "));
        assertNull(CommunityTeamAssignmentService.normalizeSearch(null));
    }

    @Test
    void firstNonBlankTextWins() {
        assertEquals("Moxzer", CommunityMemberIdentityResolver.firstText(null, " ", " Moxzer ", "Takeda"));
        assertNull(CommunityMemberIdentityResolver.firstText(null, ""));
    }

    @Test
    void sqlExpressionsPreferCommunityThenNetworkThenPlatform() {
        String display = CommunityMemberIdentityResolver.displayNameSql("a.id", ":community");
        int community = display.indexOf("user_community_status");
        int discord = display.indexOf("user_discord");
        int telegram = display.indexOf("user_telegram");
        int platform = display.indexOf("FROM users");
        assertTrue(community > 0 && community < discord && discord < telegram && telegram < platform);
        assertTrue(display.contains("m.community_id=:community"));
        String username = CommunityMemberIdentityResolver.usernameSql("a.id");
        assertTrue(username.indexOf("user_discord") < username.indexOf("FROM users"));
    }

    @Test
    void platformNamesAreClippedToTheColumnWidth() {
        assertEquals("mauserzito_", NeverAccessedUserNameSyncTestAccess.clip(" mauserzito_ "));
        assertNull(NeverAccessedUserNameSyncTestAccess.clip("  "));
        assertEquals(32, NeverAccessedUserNameSyncTestAccess.clip("x".repeat(40)).length());
        // Never splits a surrogate pair.
        String emoji = "❖".repeat(40);
        assertEquals(32, NeverAccessedUserNameSyncTestAccess.clip(emoji).codePointCount(0, 32));
    }
}
