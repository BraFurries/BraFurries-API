package com.Brafurries.API.user.recruitment;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

/**
 * Separate projections intentionally: a submitted application is not a published
 * decision. Own applications report RECEIVED until a manager publishes the result
 * (APPROVED, WAITLISTED or REJECTED); internal states and decisions are never exposed.
 */
public final class RecruitmentTrackingDtos {
    private RecruitmentTrackingDtos() {}

    public record OwnApplication(
        Long id,
        Long processId,
        String processTitle,
        Instant submittedAt,
        String publicStatus,
        Instant reapplyAvailableAt
    ) {
        public OwnApplication(Long id,Long processId,String processTitle,Instant submittedAt,String publicStatus) {
            this(id,processId,processTitle,submittedAt,publicStatus,null);
        }
    }

    public record ReviewProcess(Long id, String title) {}

    public record ReviewQueueItem(
        Long id,
        Long processId,
        Long processVersionId,
        Integer candidateUserId,
        String processTitle,
        String internalStatus,
        Instant submittedAt
    ) {}

    public record ReviewStage(
        Long stageId,
        int position,
        String publicName,
        String stageType,
        String internalStatus,
        Instant enteredAt,
        Instant completedAt
    ) {}

    /** Read-only progress, not a grant to assess a stage. */
    public record StageProgress(Long stageId, int position, String publicName,
        String internalStatus, boolean examClosed) {
        public StageProgress(Long stageId, int position, String publicName, String internalStatus) {
            this(stageId, position, publicName, internalStatus, false);
        }
    }

    /** Explicit allowlist: no answer keys, scoring configuration or staff questions. */
    public record AnswerOption(String id, String label) {}
    public record AnswerQuestion(String id, String label, String type, List<AnswerOption> options) {}

    /** Review-only DTO; never reuse for candidate or public routes. */
    public record ReviewApplication(
        ReviewQueueItem application,
        List<ReviewStage> stages,
        Long submittedStageId,
        JsonNode candidateAnswers,
        List<AnswerQuestion> candidateQuestions,
        List<StageProgress> stageProgress
    ) {}

    /**
     * Internal-only history of closed stages. Evaluators are anonymised and no decision
     * reason, decider, exam answers or answer keys are ever included.
     * content: ASSESSMENTS | WITHHELD_OWN_PENDING | RESTRICTED | NOT_CLOSED.
     */
    public record HistoryAssessment(int number, java.math.BigDecimal score, String opinion,
        JsonNode staffAnswers, Instant submittedAt, String verdict) {
        public HistoryAssessment(int number, java.math.BigDecimal score, String opinion,
            JsonNode staffAnswers, Instant submittedAt) {
            this(number, score, opinion, staffAnswers, submittedAt, null);
        }
    }
    /** Objective result only: never the questions, answers or answer key. */
    public record HistoryExamResult(int earnedPoints, int possiblePoints,
        int correctQuestions, int totalQuestions, boolean passed) {}
    public record HistoryStage(Long stageId, int position, String publicName, String stageType,
        String internalStatus, String content, List<HistoryAssessment> assessments,
        List<AnswerQuestion> staffQuestions, HistoryExamResult examResult) {}
}
