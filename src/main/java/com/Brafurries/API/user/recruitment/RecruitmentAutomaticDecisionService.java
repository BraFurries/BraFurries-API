package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Closes a human stage from the reviewers' own input (mean score against cut-offs, or
 * APPROVE/REJECT quorum). Joins the caller's transaction, which already holds the
 * application lock. Anything the rule cannot settle stays AWAITING_REVIEW for a decider,
 * and nothing here publishes a result to the candidate.
 *
 * Off by default: the verdict column and the SYSTEM sources come from Database
 * migration V20261221_001, which must be applied before enabling.
 */
@Service
@Transactional(propagation=Propagation.MANDATORY)
public class RecruitmentAutomaticDecisionService {
    private final RecruitmentStageDecisionRepository decisions;
    private final CommunityAuditLogRepository audits;
    private final RecruitmentVoteLifecycle lifecycle;
    private final ObjectMapper json;
    private final boolean enabled;

    public RecruitmentAutomaticDecisionService(
        RecruitmentStageDecisionRepository decisions,CommunityAuditLogRepository audits,
        RecruitmentVoteLifecycle lifecycle,ObjectMapper json,
        @Value("${app.recruitment.auto-decision.enabled:false}") boolean enabled
    ) {
        this.decisions=decisions;this.audits=audits;this.lifecycle=lifecycle;
        this.json=json;this.enabled=enabled;
    }

    /** What each reviewer must give for the stage rule: SCORE, VERDICT, or NONE (a decider decides). */
    public String decisionInput(Integer communityId,long stageId,long versionId) {
        if (!enabled) return "NONE";
        var policy=RecruitmentDecisionPolicy.parse(json,
            decisions.policyJson(communityId,stageId,versionId));
        if (!policy.runsAutomatically()) return "NONE";
        return policy.scoreBased() ? "SCORE" : "VERDICT";
    }

    /** Message when the stage's automatic rule needs input the reviewer left out; null otherwise. */
    public String missingInput(Integer communityId,long stageId,long versionId,
        BigDecimal score,String verdict) {
        return switch (decisionInput(communityId,stageId,versionId)) {
            case "SCORE" -> score==null ? "Esta etapa decide pela nota: informe a nota" : null;
            case "VERDICT" -> verdict==null
                ? "Esta etapa decide por aprovação: informe aprovar ou reprovar" : null;
            default -> null;
        };
    }

    /** Call after an assessment is stored, with the application already locked. */
    public void afterAssessment(Integer communityId,long applicationId,long stageId) {
        if (!enabled) return;
        var application=decisions.lockApplication(communityId,applicationId);
        if (application==null || !"IN_PROGRESS".equals(application.status())) return;
        var stages=decisions.stagesLocked(communityId,applicationId,application.versionId());
        int current=-1;
        for (int i=0;i<stages.size();i++) if (stages.get(i).id()==stageId) current=i;
        if (current<0 || "AUTO_EVALUATION".equals(stages.get(current).type())) return;
        for (int i=0;i<stages.size();i++) {
            var status=stages.get(i).status();
            if (i<current && !"COMPLETED".equals(status)) return;
            if (i==current && !"AWAITING_REVIEW".equals(status)) return;
            if (i>current && !"PENDING".equals(status)) return;
        }
        if (decisions.decision(communityId,applicationId,stageId)!=null) return;
        var policy=RecruitmentDecisionPolicy.parse(json,
            decisions.policyJson(communityId,stageId,application.versionId()));
        var result=RecruitmentAutomaticDecision.evaluate(policy,
            decisions.assessmentSignals(communityId,applicationId,stageId));
        if (result==null) return;

        decisions.insertSystemReviewDecision(communityId,applicationId,stageId,
            result.outcome(),result.reason(),result.source());
        if (!decisions.complete(communityId,applicationId,stageId))
            throw new IllegalStateException("Etapa modificada concorrentemente");
        var transition=RecruitmentStageProgression.afterDecision(
            decisions,communityId,applicationId,stages,current,result.outcome());
        if (audits.insertSystemEvent(communityId,"RECRUITMENT_STAGE_AUTO_DECIDED",
            "RECRUITMENT_APPLICATION_STAGE",applicationId+":"+stageId)!=1)
            throw new IllegalStateException("Auditoria automática não registrada");
        if ("AWAITING_REVIEW".equals(transition.nextStageStatus()))
            lifecycle.stageOpened(communityId,applicationId,transition.nextStageId(),
                application.versionId());
    }
}
