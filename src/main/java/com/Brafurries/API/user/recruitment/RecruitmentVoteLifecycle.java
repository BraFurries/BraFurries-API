package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Frozen electorate and automatic vote closure. Every method joins the caller's
 * transaction; callers hold the application lock before any write path.
 *
 * Both flags default to false because the electorate tables and the SYSTEM actor
 * columns come from additive Database migrations that must be applied first.
 * A stage without a snapshot (legacy, flag off, or too few eligible reviewers)
 * keeps the manual flow and is never closed automatically.
 */
@Service
@Transactional(propagation=Propagation.MANDATORY)
public class RecruitmentVoteLifecycle {
    private final RecruitmentVoteElectorateResolver resolver;
    private final RecruitmentVoteElectorateRepository electorates;
    private final RecruitmentStageDecisionRepository decisions;
    private final RecruitmentStageVoteRepository votes;
    private final CommunityAuditLogRepository audits;
    private final ObjectMapper json;
    private final boolean electorateEnabled;
    private final boolean closureEnabled;

    public RecruitmentVoteLifecycle(
        RecruitmentVoteElectorateResolver resolver,
        RecruitmentVoteElectorateRepository electorates,
        RecruitmentStageDecisionRepository decisions,
        RecruitmentStageVoteRepository votes,
        CommunityAuditLogRepository audits,
        ObjectMapper json,
        @Value("${app.recruitment.vote-electorate.enabled:false}") boolean electorateEnabled,
        @Value("${app.recruitment.vote-closure.enabled:false}") boolean closureEnabled
    ) {
        this.resolver=resolver;this.electorates=electorates;this.decisions=decisions;
        this.votes=votes;this.audits=audits;this.json=json;
        this.electorateEnabled=electorateEnabled;this.closureEnabled=closureEnabled;
    }

    /** Call exactly once, when a stage has just entered AWAITING_REVIEW. */
    public void stageOpened(Integer communityId,long applicationId,long stageId,long versionId) {
        if (!electorateEnabled) return;
        var policy=policy(communityId,stageId,versionId);
        if (!votable(policy)) return;
        var voters=resolver.resolve(communityId,applicationId,stageId);
        // An immutable roster that can never reach quorum would strand the stage.
        if (voters.size()<Math.max(policy.minimumAssessments(),policy.minimumVotes())) return;
        electorates.create(communityId,applicationId,stageId,voters);
    }

    /** True only when a snapshot exists and the user is not in it. Current read. */
    public boolean excluded(Integer communityId,long applicationId,long stageId,int userId) {
        if (!electorateEnabled) return false;
        return electorates.loadLocked(communityId,applicationId,stageId)
            .map(snapshot->!snapshot.voters().contains(userId)).orElse(false);
    }

    /** Non-locking variant for UI discovery in read-only transactions. */
    public boolean hidden(Integer communityId,long applicationId,long stageId,int userId) {
        return electorateEnabled && electorates.excludes(communityId,applicationId,stageId,userId);
    }

    /**
     * Closes the stage only when no allocation of the uncast ballots could change
     * the outcome. MANAGER_REQUIRED and every waiting state leave it untouched.
     */
    public void closeIfDefinitive(Integer communityId,long applicationId,long stageId) {
        if (!electorateEnabled || !closureEnabled) return;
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
        var policy=policy(communityId,stageId,application.versionId());
        if (!votable(policy)) return;
        var snapshot=electorates.loadLocked(communityId,applicationId,stageId);
        if (snapshot.isEmpty()) return;
        var ballots=votes.lockedBallots(communityId,applicationId,stageId);
        var state=RecruitmentVoteClosure.evaluate(policy,application.candidateId(),
            snapshot.get().voters(),
            votes.lockedAssessors(communityId,applicationId,stageId),ballots);

        String outcome;
        String source="VOTE_MAJORITY";
        switch (state) {
            case APPROVED -> outcome="APPROVE";
            case REJECTED -> outcome="REJECT";
            case TIE_REJECTED -> { outcome="REJECT";source="VOTE_TIE_REJECT"; }
            default -> { return; }
        }
        long approves=ballots.values().stream().filter("APPROVE"::equals).count();
        String reason="Consolidação automática: "+approves+" aprovações e "
            +(ballots.size()-approves)+" reprovações em "
            +snapshot.get().voters().size()+" eleitores";
        decisions.insertSystemVoteDecision(communityId,applicationId,stageId,outcome,reason,source);
        if (!decisions.complete(communityId,applicationId,stageId))
            throw new IllegalStateException("Etapa modificada concorrentemente");
        var transition=RecruitmentStageProgression.afterDecision(
            decisions,communityId,applicationId,stages,current,outcome);
        if (audits.insertSystemEvent(communityId,"RECRUITMENT_VOTE_DECISION_FINALIZED",
            "RECRUITMENT_APPLICATION_STAGE",applicationId+":"+stageId)!=1)
            throw new IllegalStateException("Auditoria automática não registrada");
        if ("AWAITING_REVIEW".equals(transition.nextStageStatus()))
            stageOpened(communityId,applicationId,transition.nextStageId(),application.versionId());
    }

    private RecruitmentDecisionPolicy policy(Integer communityId,long stageId,long versionId) {
        return RecruitmentDecisionPolicy.parse(json,
            decisions.policyJson(communityId,stageId,versionId));
    }

    /** Legacy vote drafts without quorum or tie rule are never executable. */
    private static boolean votable(RecruitmentDecisionPolicy policy) {
        return policy.decisionMode()==RecruitmentDecisionPolicy.DecisionMode.AUTOMATIC_VOTE
            && policy.minimumVotes()!=null && policy.tiePolicy()!=null;
    }
}
