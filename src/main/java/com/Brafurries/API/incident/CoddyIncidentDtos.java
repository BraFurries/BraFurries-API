package com.Brafurries.API.incident;

import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.List;

/** Coddy command incidents (BraFurries-API#126). */
public final class CoddyIncidentDtos {

    private CoddyIncidentDtos() {
    }

    public enum IncidentStatus { OPEN, RESOLVED, IGNORED }

    /** One failure "kind": same command, exception class and normalized message. */
    public record IncidentGroup(
        String fingerprint,
        String commandName,
        String errorType,
        String latestSummary,
        IncidentStatus status,
        long occurrences,
        long affectedMembers,
        long communities,
        OffsetDateTime firstAt,
        OffsetDateTime lastAt,
        long openCount,
        long notificationPending,
        long notificationSent,
        long notificationFailed,
        long notifiableMembers
    ) {
    }

    public record IncidentGroupsResponse(List<IncidentGroup> groups) {
    }

    public record Incident(
        long id,
        String reference,
        Integer communityId,
        String communityName,
        String guildId,
        String channelId,
        String discordUserId,
        String memberName,
        String memberUsername,
        String commandName,
        String errorType,
        String summary,
        OffsetDateTime occurredAt,
        IncidentStatus status,
        OffsetDateTime resolvedAt,
        String resolutionNote,
        String notificationStatus,
        OffsetDateTime notifiedAt,
        String notificationError
    ) {
    }

    public record IncidentGroupDetail(IncidentGroup group, List<Incident> incidents) {
    }

    public record StatusRequest(@NotNull IncidentStatus status, String note) {
    }

    public record NotifyRequest(@NotNull String message) {
    }

    public record ActionResult(int incidents, int members) {
    }
}
