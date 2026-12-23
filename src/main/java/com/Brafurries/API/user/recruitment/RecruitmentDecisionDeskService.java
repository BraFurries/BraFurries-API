package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.Brafurries.API.user.recruitment.RecruitmentDecisionDeskRepository.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import com.Brafurries.API.user.recruitment.RecruitmentTrackingDtos.AnswerQuestion;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Consolidated, manager-only read model. It never makes decisions or relaxes
 * reviewer-specific grants. The only writes belong to publishing a result.
 */
@Service
public class RecruitmentDecisionDeskService {
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentDecisionDeskRepository repository;
    private final CommunityAuditLogRepository audits;
    private final ObjectMapper json;
    private final RecruitmentDeciderAccess deciderAccess;

    public RecruitmentDecisionDeskService(
        RecruitmentFeatureGate gate,CommunityAuthorizationService authorization,
        RecruitmentDecisionDeskRepository repository,
        CommunityAuditLogRepository audits,ObjectMapper json,
        RecruitmentDeciderAccess deciderAccess
    ) {
        this.gate=gate; this.authorization=authorization; this.repository=repository;
        this.audits=audits; this.json=json; this.deciderAccess=deciderAccess;
    }

    public record StageSummary(
        long stageId,int position,String publicName,String stageType,String internalStatus,
        int assessmentCount,RecruitmentDecisionPolicy policy,
        String decisionOutcome,String decisionReason,Integer decidedByUserId,Instant decidedAt,
        String decisionSource,String decisionActorType,String decidedByName
    ) {}
    public record ApplicationDetail(
        QueueItem application,List<StageSummary> stages,JsonNode candidateAnswers,List<AnswerQuestion> candidateQuestions
    ) {}
    public record AssessmentView(
        long id,int evaluatorUserId,BigDecimal score,String opinion,
        JsonNode staffAnswers,Instant submittedAt,String evaluatorName
    ) {}
    public record StageEvidence(
        StageSummary stage,List<AssessmentView> assessments,boolean truncated,List<AnswerQuestion> staffQuestions
    ) {}

    @Transactional
    public List<QueueItem> queue(
        Authentication auth,Integer communityId,Long processId,Long beforeId
    ) {
        var actor=manager(auth,communityId);
        if (processId==null || processId<=0) throw bad("Processo inválido");
        if (beforeId!=null && beforeId<=0) throw bad("Cursor inválido");
        var items=repository.queue(communityId,processId,actor.user().getId(),beforeId);
        audit(actor,"RECRUITMENT_MANAGER_QUEUE_VIEWED","RECRUITMENT",processId.toString());
        return items;
    }

    @Transactional
    public ApplicationDetail detail(
        Authentication auth,Integer communityId,Long processId,Long applicationId
    ) {
        var access=access(auth,communityId,applicationId);
        var actor=access.actor();
        var application=requireApplication(communityId,processId,applicationId,
            actor.user().getId());
        var stages=repository.stages(communityId,applicationId,application.processVersionId())
            .stream().map(this::summary).map(s->visible(s,access.stageIds())).toList();
        JsonNode answers=parseObject(
            repository.applicationAnswers(communityId,applicationId,application.processVersionId()));
        audit(actor,"RECRUITMENT_MANAGER_APPLICATION_VIEWED","RECRUITMENT_APPLICATION",
            applicationId.toString());
        return new ApplicationDetail(application,stages,answers,answers==null ? List.of() : RecruitmentTrackingService.answerQuestions(json,
            repository.applicationQuestionDefinition(communityId,applicationId,application.processVersionId())));
    }

    @Transactional
    public StageEvidence evidence(
        Authentication auth,Integer communityId,Long processId,
        Long applicationId,Long stageId
    ) {
        var access=access(auth,communityId,applicationId);
        var actor=access.actor();
        var application=requireApplication(communityId,processId,applicationId,
            actor.user().getId());
        if (access.stageIds()!=null && !access.stageIds().contains(stageId)) throw missing();
        if (stageId==null || stageId<=0) throw bad("Etapa inválida");
        var stage=repository.stages(communityId,applicationId,application.processVersionId())
            .stream().filter(s->s.stageId()==stageId).findFirst().orElse(null);
        if (stage==null) throw missing();
        if (!List.of("IN_PROGRESS","AWAITING_REVIEW","COMPLETED",
            "AWAITING_PUBLICATION").contains(stage.internalStatus())) {
            throw missing();
        }
        var rows=repository.evidence(
            communityId,applicationId,application.processVersionId(),stageId);
        var visible=rows.stream()
            .map(row->new AssessmentView(
                row.id(),row.evaluatorUserId(),row.score(),row.opinion(),
                parseObject(row.staffAnswersJson()),row.submittedAt(),row.evaluatorName()))
            .toList();
        audit(actor,"RECRUITMENT_MANAGER_EVIDENCE_VIEWED","RECRUITMENT_APPLICATION_STAGE",
            applicationId+":"+stageId);
        return new StageEvidence(summary(stage),visible,stage.assessmentCount()>visible.size(),visible.isEmpty() ? List.of() :
            RecruitmentTrackingService.answerQuestions(json,repository.staffQuestionDefinition(communityId,applicationId,application.processVersionId(),stageId)));
    }

    public record PublicationResult(long applicationId,String status) {}
    /** outcome is optional: APPROVED (default) or WAITLISTED, only for an application that was approved. */
    public record PublishRequest(String outcome) {}

    /**
     * Makes the decided result visible to the candidate. A rejection is never turned into an
     * approval here; the manager only chooses, for approved candidates, between approving
     * directly and placing them at the end of the process waiting list.
     */
    @Transactional
    public PublicationResult publishResult(
        Authentication auth,Integer communityId,Long processId,Long applicationId,PublishRequest request
    ) {
        var actor=manager(auth,communityId);
        requireApplication(communityId,processId,applicationId,actor.user().getId());
        String chosen=request==null || request.outcome()==null ? "APPROVED" : request.outcome();
        if (!List.of("APPROVED","WAITLISTED").contains(chosen)) throw bad("Resultado inválido");
        repository.lockProcess(communityId,processId);
        String status=repository.lockedStatus(communityId,processId,applicationId);
        if (status==null) throw missing();
        if (!"AWAITING_PUBLICATION".equals(status)) throw new ResponseStatusException(
            HttpStatus.CONFLICT,"A candidatura não está aguardando publicação");
        // Without this, the latest decision would be the approval of an earlier stage.
        var blocked=repository.undecidedBlockedExam(communityId,applicationId);
        if (blocked!=null && blocked.appealPending()) throw new ResponseStatusException(HttpStatus.CONFLICT,
            "Há um pedido de revisão da prova bloqueada; responda antes de publicar o resultado");
        if (blocked!=null) {
            repository.rejectBlockedExam(communityId,applicationId,blocked.stageId(),actor.user().getId());
        }
        String outcome=blocked!=null ? "REJECT" : repository.closingOutcome(communityId,applicationId);
        String calculated="APPROVE".equals(outcome) ? "APPROVED"
            : "REJECT".equals(outcome) ? "REJECTED" : null;
        if (calculated==null) throw new ResponseStatusException(HttpStatus.CONFLICT,
            "Candidatura sem decisão final registrada");
        if ("REJECTED".equals(calculated) && !"APPROVED".equals(chosen)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Candidatura reprovada não pode ser aprovada nem entrar na lista de espera");
        }
        String result="REJECTED".equals(calculated) ? "REJECTED" : chosen;
        boolean saved="WAITLISTED".equals(result)
            ? repository.publishWaitlisted(communityId,applicationId,
                repository.nextWaitlistPosition(communityId,processId))
            : repository.publishResult(communityId,applicationId,result);
        if (!saved) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Candidatura modificada concorrentemente");
        }
        audit(actor,"RECRUITMENT_RESULT_PUBLISHED","RECRUITMENT_APPLICATION",
            applicationId+":"+result);
        return new PublicationResult(applicationId,result);
    }

    @Transactional(readOnly=true)
    public List<WaitlistEntry> waitlist(Authentication auth,Integer communityId,Long processId) {
        manager(auth,communityId);
        if (processId==null || processId<=0) throw bad("Processo inválido");
        return repository.waitlist(communityId,processId);
    }

    /** The manager calls the next candidate: waitlisted becomes approved. */
    @Transactional
    public PublicationResult promote(
        Authentication auth,Integer communityId,Long processId,Long applicationId
    ) {
        var actor=manager(auth,communityId);
        requireApplication(communityId,processId,applicationId,actor.user().getId());
        repository.lockProcess(communityId,processId);
        if (!repository.promoteWaitlisted(communityId,processId,applicationId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"A candidatura não está na lista de espera");
        }
        audit(actor,"RECRUITMENT_WAITLIST_PROMOTED","RECRUITMENT_APPLICATION",applicationId.toString());
        return new PublicationResult(applicationId,"APPROVED");
    }

    @Transactional
    public List<WaitlistEntry> move(
        Authentication auth,Integer communityId,Long processId,Long applicationId,String direction
    ) {
        var actor=manager(auth,communityId);
        if (!List.of("UP","DOWN").contains(direction)) throw bad("Direção inválida");
        requireApplication(communityId,processId,applicationId,actor.user().getId());
        repository.lockProcess(communityId,processId);
        var queue=new java.util.ArrayList<>(repository.waitlist(communityId,processId));
        int index=-1;
        for (int i=0;i<queue.size();i++) if (queue.get(i).applicationId()==applicationId) index=i;
        if (index<0) throw new ResponseStatusException(HttpStatus.CONFLICT,
            "A candidatura não está na lista de espera");
        int other="UP".equals(direction) ? index-1 : index+1;
        if (other>=0 && other<queue.size()) {
            java.util.Collections.swap(queue,index,other);
            // Renumber so the stored order is exactly what the manager sees.
            for (int i=0;i<queue.size();i++) {
                repository.setWaitlistPosition(communityId,queue.get(i).applicationId(),i+1);
            }
            audit(actor,"RECRUITMENT_WAITLIST_REORDERED","RECRUITMENT_APPLICATION",applicationId.toString());
        }
        return repository.waitlist(communityId,processId);
    }

    /** Retires a rejected application so the candidate can apply to the same process again. */
    @Transactional
    public void archive(
        Authentication auth,Integer communityId,Long processId,Long applicationId
    ) {
        var actor=manager(auth,communityId);
        requireApplication(communityId,processId,applicationId,actor.user().getId());
        if (!repository.archiveRejected(communityId,processId,applicationId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Só é possível arquivar uma candidatura reprovada e já publicada");
        }
        audit(actor,"RECRUITMENT_APPLICATION_ARCHIVED","RECRUITMENT_APPLICATION",applicationId.toString());
    }

    /** Null stage ids mean full manager visibility. */
    private RecruitmentDeciderAccess.Access access(
        Authentication auth,Integer communityId,Long applicationId
    ) {
        gate.requireEnabledFor(communityId);
        return deciderAccess.restricted(auth,communityId,applicationId)
            .orElseGet(()->new RecruitmentDeciderAccess.Access(manager(auth,communityId),null));
    }

    /** A decider does not see who decided other stages, or why. */
    private static StageSummary visible(StageSummary s,java.util.Set<Long> allowed) {
        if (allowed==null || allowed.contains(s.stageId())) return s;
        return new StageSummary(s.stageId(),s.position(),s.publicName(),s.stageType(),
            s.internalStatus(),s.assessmentCount(),s.policy(),
            s.decisionOutcome(),null,null,s.decidedAt(),s.decisionSource(),s.decisionActorType(),null);
    }

    private StageSummary summary(StageRecord stage) {
        // No evaluation forms, confidential gabaritos or private candidate answers in stage metadata.
        return new StageSummary(
            stage.stageId(),stage.position(),stage.publicName(),stage.stageType(),
            stage.internalStatus(),stage.assessmentCount(),
            "AUTO_EVALUATION".equals(stage.stageType())
                ? RecruitmentDecisionPolicy.legacyDefault()
                : RecruitmentDecisionPolicy.parse(json,stage.policyJson()),
            stage.decisionOutcome(),stage.decisionReason(),stage.decidedByUserId(),
            stage.decidedAt(),stage.decisionSource(),stage.decisionActorType(),stage.decidedByName()
        );
    }

    private QueueItem requireApplication(
        Integer communityId,Long processId,Long applicationId,Integer actorId
    ) {
        if (processId==null || processId<=0 || applicationId==null || applicationId<=0)
            throw bad("Processo ou candidatura inválidos");
        var application=repository.application(communityId,processId,applicationId);
        if (application==null) throw missing();
        if (application.candidateUserId()==actorId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Não é possível consultar a própria candidatura como gestor");
        }
        return application;
    }

    private JsonNode parseObject(String stored) {
        if (stored==null) return null;
        try {
            var parsed=json.readTree(stored);
            if (parsed==null || !parsed.isObject()) throw new IllegalStateException(
                "Respostas persistidas fora do formato de objeto");
            return parsed;
        } catch (JsonProcessingException malformed) {
            throw new IllegalStateException("Respostas persistidas inválidas",malformed);
        }
    }

    private CommunityAuthorizationService.CommunityAccessContext manager(
        Authentication auth,Integer communityId
    ) {
        gate.requireEnabledFor(communityId);
        var actor=authorization.requireCapability(auth,communityId,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        if (!actor.activeMember()) throw new ResponseStatusException(
            HttpStatus.FORBIDDEN,"Gestor precisa ter vínculo ativo na Community");
        return actor;
    }

    private void audit(CommunityAuthorizationService.CommunityAccessContext actor,
                       String action,String targetType,String targetId) {
        var record=new CommunityAuditLog();
        record.setCommunity(actor.community());
        record.setActorUser(actor.user());
        record.setAction(action);
        record.setTargetType(targetType);
        record.setTargetId(targetId);
        audits.save(record);
    }
    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,
            "Candidatura ou etapa indisponível");
    }
    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);
    }
}
