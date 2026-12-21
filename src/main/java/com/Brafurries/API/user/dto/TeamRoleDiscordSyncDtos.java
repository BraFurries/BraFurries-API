package com.Brafurries.API.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.time.LocalDateTime;
import java.util.List;

public final class TeamRoleDiscordSyncDtos {
    private TeamRoleDiscordSyncDtos() { }

    /** {@code confirmSensitive} must be true to link a Discord role with administrative permissions. */
    public record LinkRequest(@NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String discordRoleId,
                              Boolean confirmSensitive) { }

    public record SyncCounts(long applied, long pending, long failed) { }

    public record LinkedDiscordRole(String guildId, String discordRoleId, boolean sensitive, SyncCounts counts) { }

    /**
     * {@code ambiguousMembers}: assignees with more than one Discord account on the same user;
     * they receive no Discord role until that is resolved.
     */
    public record RoleLinks(Integer roleId, List<LinkedDiscordRole> discordRoles, long ambiguousMembers) { }

    public record MemberSyncItem(
        String guildId,
        String discordUserId,
        String discordRoleId,
        boolean desired,
        String syncStatus,
        String lastErrorCode,
        LocalDateTime appliedAt,
        LocalDateTime updatedAt
    ) { }

    /** Members holding the Discord role without any internal role linked to it. Report only. */
    public record Divergence(String discordUserId, Integer userId, String displayName) { }

    public record DivergenceReport(String guildId, String discordRoleId, List<Divergence> items) { }
}
