package com.Brafurries.API.user.recruitment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Best-effort system consolidation after an exam submission has committed.
 * Deliberately not transactional: the finalization runs in its own transaction,
 * so anything it refuses or breaks never undoes the candidate's submission.
 * Cases it leaves behind stay in the pending-decisions queue.
 */
@Component
public class RecruitmentObjectiveAutoProgression {
    private static final Logger log=LoggerFactory.getLogger(RecruitmentObjectiveAutoProgression.class);
    private final RecruitmentObjectiveStageFinalizationService finalizer;
    private final boolean enabled;

    RecruitmentObjectiveAutoProgression(
        RecruitmentObjectiveStageFinalizationService finalizer,boolean enabled
    ) {
        this(finalizer,enabled,false);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RecruitmentObjectiveAutoProgression(
        RecruitmentObjectiveStageFinalizationService finalizer,
        @Value("${app.recruitment.objective-auto.enabled:false}") boolean enabled,
        @Value("${app.recruitment.auto-decision.enabled:false}") boolean autoDecision
    ) {
        this.finalizer=finalizer;this.enabled=enabled || autoDecision;
    }

    public void afterSubmission(Integer communityId,Long applicationId,Long stageId) {
        if (!enabled) return;
        try {
            finalizer.finalizeSystemStage(communityId,applicationId,stageId);
        } catch (ResponseStatusException expected) {
            // Attempts remain, intermediate band or integrity block: a person decides.
            log.debug("Objective stage left for review: {}",expected.getReason());
        } catch (RuntimeException failure) {
            log.warn("Automatic objective consolidation failed for application {} stage {}",
                applicationId,stageId,failure);
        }
    }
}
