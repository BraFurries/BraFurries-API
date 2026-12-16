package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Exceptions only: stages that are ready and depend on a person. Objective
 * stages awaiting manual consolidation are not listed here yet.
 */
@Service
public class RecruitmentPendingDecisionService {
    static final int PAGE=100;
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentPendingDecisionRepository repository;
    private final CommunityAuditLogRepository audits;
    private final ObjectMapper json;
    private final boolean designations;
    private final boolean closure;

    public RecruitmentPendingDecisionService(
        RecruitmentFeatureGate gate,CommunityAuthorizationService authorization,
        RecruitmentPendingDecisionRepository repository,CommunityAuditLogRepository audits,
        ObjectMapper json,
        @Value("${app.recruitment.final-deciders.enabled:false}") boolean designations,
        @Value("${app.recruitment.vote-electorate.enabled:false}") boolean electorate,
        @Value("${app.recruitment.vote-closure.enabled:false}") boolean closure
    ) {
        this.gate=gate;this.authorization=authorization;this.repository=repository;
        this.audits=audits;this.json=json;this.designations=designations;
        this.closure=electorate && closure;
    }

    public record Pending(
        long applicationId,long processId,String processTitle,int candidateUserId,
        String candidateName,long stageId,String stageName,Instant submittedAt
    ) {}
    /** A page may hold fewer items than scanned; follow nextBeforeId until it is null. */
    public record Page(List<Pending> items,Long nextBeforeId) {}

    @Transactional
    public Page pending(Authentication auth,Integer communityId,Long beforeId) {
        gate.requireEnabledFor(communityId);
        if (beforeId!=null && beforeId<=0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Cursor inválido");
        var actor=authorization.resolve(auth,communityId);
        boolean manager=actor.capabilities().contains(
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        boolean decider=designations && actor.capabilities().contains(
            CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS);
        if (!actor.activeMember() || (!manager && !decider))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Sem permissão para decidir candidaturas");
        var rows=repository.page(communityId,actor.user().getId(),manager,
            designations,closure,beforeId,PAGE);
        var items=rows.stream().filter(this::ready).map(r->new Pending(
            r.applicationId(),r.processId(),r.processTitle(),r.candidateUserId(),
            r.candidateName(),r.stageId(),r.stageName(),r.submittedAt())).toList();
        var event=new CommunityAuditLog();
        event.setCommunity(actor.community());event.setActorUser(actor.user());
        event.setAction("RECRUITMENT_PENDING_DECISIONS_VIEWED");
        event.setTargetType("RECRUITMENT");event.setTargetId(communityId.toString());
        audits.save(event);
        return new Page(items,
            rows.size()<PAGE ? null : rows.get(rows.size()-1).applicationId());
    }

    private boolean ready(RecruitmentPendingDecisionRepository.Row row) {
        var policy=RecruitmentDecisionPolicy.parse(json,row.policyJson());
        if (row.assessments()<policy.minimumAssessments()) return false;
        if (policy.decisionMode()!=RecruitmentDecisionPolicy.DecisionMode.AUTOMATIC_VOTE)
            return true;
        return policy.minimumVotes()!=null && row.votes()>=policy.minimumVotes()
            && !row.ballotsStillOpen();
    }
}
