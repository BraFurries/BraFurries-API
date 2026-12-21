package com.Brafurries.API.user.recruitment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;

public final class RecruitmentPublicationDtos {
    private RecruitmentPublicationDtos() {}

    /**
     * Eligibility policy. Membership ACTIVE is non-negotiable and enforced
     * separately with CommunityMembershipStatusResolver at application time.
     */
    // VIP/partner and excluded roles were test-only conditions. Ignore those legacy properties on read.
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties({"requireVip", "requirePartner", "excludedRoleIds"})
    public record EligibilityRules(
        @Min(0) @Max(3650) int minMembershipDays,
        String requiredRoleMode,
        List<Integer> requiredRoleIds,
        boolean noActivePunishments,
        @Min(0) @Max(120) int punishmentFreeMonths,
        List<NetworkRequirement> networkRequirements
    ) {
        public EligibilityRules {
            requiredRoleMode = requiredRoleMode == null ? "ANY" : requiredRoleMode;
            requiredRoleIds = requiredRoleIds == null ? List.of() : new java.util.ArrayList<>(requiredRoleIds);
            networkRequirements = networkRequirements == null ? List.of() : new java.util.ArrayList<>(networkRequirements);
        }
        // Source compatibility for old internal test fixtures, not an eligibility rule.
        public EligibilityRules(int days, boolean ignoredVip, boolean ignoredPartner) {
            this(days, "ANY", List.of(), false, 0, List.of());
        }
    }

    public record NetworkRequirement(String networkType, Integer networkId, int minDays) {}
    public record EligibilityRoleOption(Integer id, String name, boolean active) {}
    public record EligibilityNetworkOption(String networkType, Integer id, String name, boolean verifiable) {}
    public record EligibilityOptions(List<EligibilityRoleOption> roles, List<EligibilityNetworkOption> networks) {}

    public record UpdateEligibilityRequest(
        @NotNull @PositiveOrZero Long expectedRevision,
        @NotNull @Valid EligibilityRules eligibility
    ) {}

    public record TermsText(String text) {}

    public record UpdateTermsRequest(
        @NotNull @PositiveOrZero Long expectedRevision,
        @NotNull String termsText
    ) {}

    public record PublishRequest(@NotNull @PositiveOrZero Long expectedRevision) {}

    public record PublicationCheck(
        Long processId,
        Long processVersionId,
        Long draftRevision,
        boolean ready,
        int stageCount,
        List<String> blockers,
        EligibilityRules configuredEligibility,
        String configuredTermsText
    ) {}

    /** Frozen configuration only. No question, answer-key or staff-form fields. */
    public record PublishedConfiguration(
        Long processVersionId, int versionNumber, EligibilityRules configuredEligibility,
        String configuredTermsText, java.time.Instant enrollmentStartsAt, java.time.Instant enrollmentEndsAt,
        Integer reapplyCooldownDays
    ) {}

    /** days = null removes the automatic re-application window. */
    public record ReapplyCooldownRequest(Integer days) {}

    /** Admin-only: does not imply intake is open or candidates can see the process. */
    public record PublicationResult(
        Long processId,
        Long versionId,
        Long draftRevision,
        String processStatus,
        String versionStatus,
        String enrollmentStatus,
        String visibility
    ) {}
}
