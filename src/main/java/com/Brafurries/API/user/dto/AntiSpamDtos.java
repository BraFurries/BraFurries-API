package com.Brafurries.API.user.dto;

import java.time.Instant;
import java.util.List;

public final class AntiSpamDtos {
    private AntiSpamDtos() {}

    public enum AntiSpamKind { FLOOD, REPEAT, MENTIONS, INVITE }

    /** Everything the site edits. Without a stored row the module is off and these are the defaults. */
    public record AntiSpamSettings(
        boolean enabled,
        boolean floodEnabled, int floodMessages, int floodSeconds,
        boolean repeatEnabled, int repeatMessages, int repeatSeconds,
        boolean mentionsEnabled, int mentionsMax,
        boolean invitesEnabled,
        int timeoutMinutes, boolean escalate,
        List<String> exemptRoleIds, List<String> exemptChannelIds, List<String> allowedInvites
    ) {}

    public record AntiSpamIncident(
        long id, String userId, String userName, AntiSpamKind kind, String channelId,
        int deletedCount, Integer timeoutMinutes, String error, Instant createdAt
    ) {}

    public record AntiSpam(boolean configured, AntiSpamSettings settings, List<AntiSpamIncident> incidents,
                           Instant updatedAt) {}
}
