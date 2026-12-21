package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.Brafurries.API.user.recruitment.RecruitmentObjectiveGradeRepository.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Private administrative policy and provisional scoring read-model, never candidate-facing. */
@Service
public class RecruitmentObjectiveGradeService {
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authz;
    private final RecruitmentCandidateAttemptRepository attempts;
    private final RecruitmentObjectiveGradeRepository grades;
    private final CommunityAuditLogRepository audits;
    private final RecruitmentDecisionAuthority authority;
    public RecruitmentObjectiveGradeService(RecruitmentFeatureGate gate,
        CommunityAuthorizationService authz,
        RecruitmentCandidateAttemptRepository attempts,
        RecruitmentObjectiveGradeRepository grades,
        CommunityAuditLogRepository audits,
        RecruitmentDecisionAuthority authority) {
        this.authority=authority;
        this.gate=gate;this.authz=authz;this.attempts=attempts;
        this.grades=grades;this.audits=audits;
    }

    public record ConfigureRequest(Long expectedRevision,BigDecimal passingPercentage,
                                    String resultStrategy,String scoreVisibility,
                                    Instant scoreReleaseAt,BigDecimal autoApprovePercentage) {
        public ConfigureRequest(Long revision,BigDecimal percentage,String strategy) {
            this(revision,percentage,strategy,"PRIVATE",null,null);
        }
        public ConfigureRequest(Long revision,BigDecimal percentage,String strategy,
                                String visibility) {
            this(revision,percentage,strategy,visibility,null,null);
        }
        public ConfigureRequest(Long revision,BigDecimal percentage,String strategy,
                                String visibility,Instant releaseAt) {
            this(revision,percentage,strategy,visibility,releaseAt,null);
        }
    }
    public record Configured(long processVersionId,long stageId,long revision,
                             GradePolicy policy) {}
    public record GradeSummary(long applicationId,long stageId,GradePolicy policy,
        List<Grade> attempts,Grade selected,boolean provisional,
        int attemptsUsed,Integer maxAttempts,String finalizationStatus,boolean integrityBlocked) {}

    @Transactional
    public Configured configure(Authentication auth,Integer communityId,
        Long processId,Long stageId,ConfigureRequest request) {
        var actor=manager(auth,communityId);
        if(processId==null||processId<=0||stageId==null||stageId<=0 ||
           request==null || request.expectedRevision()==null ||
           request.expectedRevision()<0 ||
           request.passingPercentage()==null ||
           request.passingPercentage().compareTo(BigDecimal.ONE)<0 ||
           request.passingPercentage().compareTo(new BigDecimal("100"))>0 ||
           request.passingPercentage().scale()>2 ||
           !List.of("BEST","LAST").contains(
               request.resultStrategy()==null?"":request.resultStrategy()) ||
           (request.scoreVisibility()!=null &&
             !List.of("PRIVATE","AFTER_SUBMISSION","AT_TIME").contains(request.scoreVisibility()))) {
            throw bad("Nota de corte (1–100%) e estratégia BEST/LAST obrigatórias");
        }
        var approveFrom=request.autoApprovePercentage();
        if(approveFrom!=null && (approveFrom.scale()>2 ||
            approveFrom.compareTo(request.passingPercentage())<=0 ||
            approveFrom.compareTo(new BigDecimal("100"))>0))
            throw bad("A nota de aprovação automática deve ser maior que a nota de corte e no máximo 100");
        // Validate explicit mode/timestamp pairs before touching draft state.
        if("AT_TIME".equals(request.scoreVisibility()) && request.scoreReleaseAt()==null)
            throw bad("A divulgação agendada exige data e horário");
        if(request.scoreReleaseAt()!=null && !"AT_TIME".equals(request.scoreVisibility()))
            throw bad("Horário de divulgação só pode ser usado com AT_TIME");
        var locked=attempts.lockDraft(communityId,processId,stageId);
        if(locked==null) throw missing();
        if(!"DRAFT".equals(locked.processStatus()) ||
           !"DRAFT".equals(locked.versionStatus()) ||
           !"AUTO_EVALUATION".equals(locked.stageType()) ||
           locked.revision()!=request.expectedRevision())
            throw conflict("Etapa não editável ou revisão desatualizada");
        // Older API clients omit scoreVisibility. Preserve the frozen draft
        // preference rather than silently resetting an existing opt-in.
        var current=grades.policy(communityId,locked.versionId(),stageId);
        String visibility=request.scoreVisibility()!=null ? request.scoreVisibility()
            : current!=null ? current.scoreVisibility() : "PRIVATE";
        Instant releaseAt="AT_TIME".equals(visibility)
            ? request.scoreReleaseAt()!=null ? request.scoreReleaseAt()
                : request.scoreVisibility()==null && current!=null ? current.scoreReleaseAt() : null
            : null;
        if("AT_TIME".equals(visibility) &&
            (releaseAt==null || !releaseAt.isAfter(attempts.dbNow())))
            throw bad("A divulgação agendada exige uma data e horário futuros");
        if(!"AT_TIME".equals(visibility) && request.scoreReleaseAt()!=null)
            throw bad("Horário de divulgação só pode ser usado com AT_TIME");
        var policy=new GradePolicy(request.passingPercentage(),request.resultStrategy(),
            visibility,releaseAt,approveFrom);
        if(!grades.configure(communityId,processId,locked.versionId(),
            stageId,request.expectedRevision(),policy))
            throw conflict("Rascunho alterado");
        audit(actor,"RECRUITMENT_GRADE_POLICY_UPDATED",stageId);
        return new Configured(locked.versionId(),stageId,locked.revision()+1,policy);
    }

    /** Read frozen or draft policy for a manager; no candidate access. */
    @Transactional
    public Configured policy(Authentication auth,Integer communityId,
        Long processId,Long stageId) {
        manager(auth,communityId);
        if(processId==null||processId<=0||stageId==null||stageId<=0)
            throw bad("Processo e etapa obrigatórios");
        var stage=attempts.lockDraft(communityId,processId,stageId);
        if(stage==null || !"AUTO_EVALUATION".equals(stage.stageType())) throw missing();
        var policy=grades.policy(communityId,stage.versionId(),stageId);
        if(policy==null) throw missing();
        return new Configured(stage.versionId(),stageId,stage.revision(),policy);
    }

    /** No results become final or candidate-visible during this delivery. */
    @Transactional
    public GradeSummary managerSummary(Authentication auth,Integer communityId,
        Long applicationId,Long stageId) {
        gate.requireEnabledFor(communityId);
        // A stage with designated deciders is read by whoever may finalize it.
        var actor=stageId!=null && authority.designatedOnly(communityId,stageId)
            ? authority.require(auth,communityId,stageId) : manager(auth,communityId);
        if(applicationId==null||applicationId<=0||stageId==null||stageId<=0)
            throw bad("Candidatura e etapa obrigatórias");
        var stage=grades.stage(communityId,applicationId,stageId);
        if(stage==null || !"AUTO_EVALUATION".equals(stage.type())) throw missing();
        if(stage.candidateId()==actor.user().getId())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Não é permitido consultar notas da própria candidatura");
        var policy=grades.policy(communityId,stage.versionId(),stageId);
        if(policy==null) throw missing();
        var rows=grades.grades(communityId,applicationId,stageId);
        boolean finalized=grades.finalized(communityId,applicationId,stageId);
        var window=RecruitmentExamWindow.inspect(
            attempts.policy(communityId,stage.versionId(),stageId),
            attempts.attempts(communityId,applicationId,stageId),attempts.dbNow());
        var closure=finalized ? RecruitmentExamWindow.Closure.FINALIZED
            : "IN_PROGRESS".equals(stage.applicationStatus())
                && "AWAITING_CANDIDATE".equals(stage.stageStatus())
                ? window.closure(rows.size()):RecruitmentExamWindow.Closure.UNAVAILABLE;
        // A block overrides an earlier passing attempt under the frozen objective policy.
        Grade selected=window.integrityBlocked()?null:
            RecruitmentObjectiveGradeSelector.select(rows,policy.resultStrategy());
        audit(actor,"RECRUITMENT_GRADE_SUMMARY_VIEWED",applicationId);
        return new GradeSummary(applicationId,stageId,policy,List.copyOf(rows),selected,
            !finalized,window.attemptsUsed(),window.maxAttempts(),closure.name(),window.integrityBlocked());
    }

    private CommunityAuthorizationService.CommunityAccessContext manager(
        Authentication auth,Integer communityId) {
        gate.requireEnabledFor(communityId);
        var actor=authz.requireCapability(auth,communityId,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        if(!actor.activeMember()) throw missing();
        return actor;
    }
    private void audit(CommunityAuthorizationService.CommunityAccessContext actor,
        String action,long target) {
        var event=new CommunityAuditLog();
        event.setCommunity(actor.community());event.setActorUser(actor.user());
        event.setAction(action);event.setTargetType("RECRUITMENT_OBJECTIVE_GRADE");
        event.setTargetId(Long.toString(target));audits.save(event);
    }
    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);
    }
    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT,message);
    }
    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Correção indisponível");
    }
}
