package com.Brafurries.API.user.recruitment;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Shared stage transition, used only after callers have authorized the operation,
 * locked the application, validated its frozen stage sequence, persisted a
 * decision and completed the current stage, all within the same transaction.
 * No authorization, scoring or result publication happens here.
 */
final class RecruitmentStageProgression {
    private RecruitmentStageProgression() {}

    record Transition(String applicationStatus, Long nextStageId, String nextStageStatus) {}

    static Transition afterDecision(RecruitmentStageDecisionRepository repository,
        Integer communityId, long applicationId,
        List<RecruitmentStageDecisionRepository.Stage> stages, int currentIndex, String outcome) {

        if (currentIndex < 0 || currentIndex >= stages.size() ||
            !List.of("APPROVE", "REJECT").contains(outcome)) {
            throw new IllegalArgumentException("Transição de recrutamento inválida");
        }

        if ("REJECT".equals(outcome) || currentIndex == stages.size() - 1) {
            if ("REJECT".equals(outcome)) {
                repository.blockRemaining(communityId, applicationId);
            }
            if (!repository.setApplicationStatus(communityId, applicationId, "AWAITING_PUBLICATION")) {
                throw conflict("Candidatura modificada concorrentemente");
            }
            return new Transition("AWAITING_PUBLICATION", null, null);
        }

        var next = stages.get(currentIndex + 1);
        // Never bypass candidate work or turn completion into publication.
        String status = "AUTO_EVALUATION".equals(next.type()) ||
            (next.candidateFormJson() != null && !next.candidateFormJson().isBlank())
            ? "AWAITING_CANDIDATE" : "AWAITING_REVIEW";
        if (!repository.advance(communityId, applicationId, next.id(), status)) {
            throw conflict("Próxima etapa modificada concorrentemente");
        }
        return new Transition("IN_PROGRESS", next.id(), status);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
