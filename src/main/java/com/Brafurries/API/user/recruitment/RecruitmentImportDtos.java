package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.recruitment.RecruitmentDraftDtos.ProcessResponse;
import com.Brafurries.API.user.recruitment.RecruitmentDraftDtos.StageType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Portable, community-independent description of a selection process. Roles and
 * networks are referenced by NAME (ids differ per community); people (reviewers,
 * deciders) and runtime data (applications, grades) are intentionally not part of it.
 */
public final class RecruitmentImportDtos {
    private RecruitmentImportDtos() {}

    public static final String SCHEMA = "brafurries.recruitment.process";
    public static final int VERSION = 1;
    public static final int MAX_STAGES = 30;

    public record ProcessDocument(
        @NotBlank String schema,
        @NotNull Integer version,
        @NotNull @Valid ProcessInfo process,
        @Valid EligibilityDocument eligibility,
        String termsText,
        @NotEmpty @Size(max = MAX_STAGES) List<@NotNull @Valid StageDocument> stages
    ) {}

    public record ProcessInfo(
        @NotBlank @Size(max = 160) String title,
        @Size(max = 10000) String description
    ) {}

    public record EligibilityDocument(
        Integer minMembershipDays,
        String requiredRoleMode,
        List<String> requiredRoles,
        Boolean noActivePunishments,
        Integer punishmentFreeMonths,
        List<NetworkDocument> networkRequirements
    ) {}

    public record NetworkDocument(String networkType, String networkName, Integer minDays) {}

    public record StageDocument(
        @NotBlank @Size(max = 160) String internalName,
        @NotBlank @Size(max = 160) String publicName,
        @NotNull StageType stageType,
        RecruitmentFormDefinition candidateForm,
        RecruitmentFormDefinition staffForm,
        RecruitmentDecisionPolicy decisionPolicy,
        AttemptDocument attemptPolicy,
        GradeDocument gradePolicy
    ) {}

    public record AttemptDocument(
        Integer maxAttempts, Integer timeLimitSeconds, Instant deadlineAt,
        Boolean hardDeadline, Integer maxFocusLosses, Boolean blockCopy
    ) {}

    public record GradeDocument(
        BigDecimal passingPercentage, String resultStrategy, String scoreVisibility,
        Instant scoreReleaseAt, BigDecimal autoApprovePercentage
    ) {
        public GradeDocument(BigDecimal passingPercentage, String resultStrategy,
                             String scoreVisibility, Instant scoreReleaseAt) {
            this(passingPercentage, resultStrategy, scoreVisibility, scoreReleaseAt, null);
        }
    }

    public record ImportResult(
        ProcessResponse process, int stageCount, boolean readyToPublish, List<String> blockers
    ) {}
}
