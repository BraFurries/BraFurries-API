package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** The reviewer's own queue. It never exposes other assessments, ballots or tallies. */
@Service
public class RecruitmentPendingReviewService {
    static final int PAGE=100;
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentPendingReviewRepository repository;
    private final CommunityAuditLogRepository audits;
    private final ObjectMapper json;
    private final boolean electorate;

    public RecruitmentPendingReviewService(
        RecruitmentFeatureGate gate,CommunityAuthorizationService authorization,
        RecruitmentPendingReviewRepository repository,CommunityAuditLogRepository audits,
        ObjectMapper json,
        @Value("${app.recruitment.vote-electorate.enabled:false}") boolean electorate
    ) {
        this.gate=gate;this.authorization=authorization;this.repository=repository;
        this.audits=audits;this.json=json;this.electorate=electorate;
    }

    public enum Action { ASSESS, VOTE }
    public record Pending(
        long applicationId,long processId,String processTitle,int candidateUserId,
        long stageId,String stageName,Instant submittedAt,Action action,String candidateName
    ) {}
    /** A page may hold fewer items than scanned; follow nextBeforeId until it is null. */
    public record Page(List<Pending> items,Long nextBeforeId) {}

    @Transactional
    public Page pending(Authentication auth,Integer communityId,Long beforeId) {
        gate.requireEnabledFor(communityId);
        if (beforeId!=null && beforeId<=0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Cursor inválido");
        var actor=authorization.requireCapability(
            auth,communityId,CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS);
        if (!actor.activeMember())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Sem permissão para avaliar candidaturas");
        var rows=repository.page(communityId,actor.user().getId(),electorate,beforeId,PAGE);
        var items=rows.stream().map(this::pendingItem).filter(Objects::nonNull).toList();
        var event=new CommunityAuditLog();
        event.setCommunity(actor.community());event.setActorUser(actor.user());
        event.setAction("RECRUITMENT_PENDING_REVIEWS_VIEWED");
        event.setTargetType("RECRUITMENT");event.setTargetId(communityId.toString());
        audits.save(event);
        return new Page(items,
            rows.size()<PAGE ? null : rows.get(rows.size()-1).applicationId());
    }

    private Pending pendingItem(RecruitmentPendingReviewRepository.Row row) {
        Action action=Action.ASSESS;
        if (row.assessed()) {
            // Ballots exist only for collective voting on a stage awaiting review.
            var policy=RecruitmentDecisionPolicy.parse(json,row.policyJson());
            if (policy.decisionMode()!=RecruitmentDecisionPolicy.DecisionMode.AUTOMATIC_VOTE
                || !"AWAITING_REVIEW".equals(row.stageStatus())) return null;
            action=Action.VOTE;
        }
        return new Pending(row.applicationId(),row.processId(),row.processTitle(),
            row.candidateUserId(),row.stageId(),row.stageName(),row.submittedAt(),action,row.candidateName());
    }
}
