package com.Brafurries.API.user.dto;

import com.Brafurries.API.admin.dto.AdminUserCommunityContextDtos.CommunityContextResponse;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class MemberDirectoryDtos {
    private MemberDirectoryDtos() {}

    /** Moderation counters are null for viewers without MEMBER_DETAILS_VIEW. */
    public record DirectoryMember(
        Integer userId,
        String displayName,
        String localName,
        String globalName,
        String username,
        String discordId,
        String profileImageUrl,
        String status,
        Integer activeWarnings,
        Integer totalWarnings,
        Integer activeBans,
        Integer totalBans
    ) {}

    public record DirectorySummary(long members, Long withActiveWarnings, Long withActiveBans) {}

    public record DirectoryResponse(
        List<DirectoryMember> items,
        DirectorySummary summary,
        int page,
        int pageSize,
        long totalElements,
        int totalPages
    ) {}

    public record Account(String network, String externalId, String username, String displayName) {}

    public record Birthday(Integer day, Integer month, boolean adult) {}

    public record ModerationRecord(
        Integer id,
        String type,
        String status,
        LocalDate date,
        String reason,
        String details,
        String appliedBy,
        Boolean canAppeal,
        LocalDate validUntil,
        LocalDateTime registeredAt,
        LocalDateTime revokedAt,
        String revokedBy,
        String revocationReason
    ) {}

    public record MembershipEvent(String type, String network, String source, LocalDateTime occurredAt) {}

    public record Application(Long id, String processTitle, String status, LocalDateTime submittedAt) {}

    /** Sections the viewer is not allowed to see are null. */
    public record MemberDossier(
        Integer userId,
        String localName,
        String globalName,
        String username,
        List<Account> accounts,
        Birthday birthday,
        List<ModerationRecord> moderation,
        CommunityContextResponse context,
        List<MembershipEvent> events,
        List<String> roles,
        List<Application> applications
    ) {}
}
