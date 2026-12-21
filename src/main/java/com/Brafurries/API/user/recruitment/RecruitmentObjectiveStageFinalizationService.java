package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.Brafurries.API.user.recruitment.RecruitmentCandidateAttemptRepository.*;
import com.Brafurries.API.user.recruitment.RecruitmentObjectiveGradeRepository.*;
import com.Brafurries.API.user.recruitment.RecruitmentStageDecisionRepository.*;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Explicit manager-triggered finalization; the server grade determines the
 * outcome. The candidate never sees it before separate manual publication.
 */
@Service
public class RecruitmentObjectiveStageFinalizationService {
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentStageDecisionRepository decisions;
    private final RecruitmentCandidateAttemptRepository attempts;
    private final RecruitmentObjectiveGradeRepository grades;
    private final CommunityAuditLogRepository audits;
    private final RecruitmentVoteLifecycle lifecycle;
    private final RecruitmentDecisionAuthority authority;

    public RecruitmentObjectiveStageFinalizationService(
        RecruitmentFeatureGate gate,CommunityAuthorizationService authorization,
        RecruitmentStageDecisionRepository decisions,
        RecruitmentCandidateAttemptRepository attempts,
        RecruitmentObjectiveGradeRepository grades,
        CommunityAuditLogRepository audits,
        RecruitmentVoteLifecycle lifecycle,
        RecruitmentDecisionAuthority authority
    ) {
        this.authority=authority;
        this.gate=gate;this.authorization=authorization;
        this.decisions=decisions;this.attempts=attempts;this.grades=grades;
        this.audits=audits;this.lifecycle=lifecycle;
    }

    public record Finalization(
        Decision decision,long applicationId,long stageId,
        Long selectedAttemptId,boolean passed,BigDecimal selectedPercentage,
        String applicationStatus,Long nextStageId,String nextStageStatus
    ) {}

    /** Only for a score in the intermediate band: the decider's own call. */
    public record Choice(String outcome,String reason) {}

    @Transactional
    public Finalization finalizeStage(Authentication auth,Integer communityId,
        Long applicationId,Long stageId) {
        return finalizeStage(auth,communityId,applicationId,stageId,null);
    }

    @Transactional
    public Finalization finalizeStage(Authentication auth,Integer communityId,
        Long applicationId,Long stageId,Choice choice) {
        var actor=authority.require(auth,communityId,stageId);
        return consolidate(actor,communityId,applicationId,stageId,choice);
    }

    /** Internal entry point only. No scheduler or HTTP caller is enabled here. */
    @Transactional
    public Finalization finalizeSystemStage(Integer communityId,Long applicationId,Long stageId) {
        gate.requireEnabledFor(communityId);
        return consolidate(null,communityId,applicationId,stageId,null);
    }

    private Finalization consolidate(CommunityAuthorizationService.CommunityAccessContext actor,
        Integer communityId,Long applicationId,Long stageId,Choice choice) {
        boolean system=actor==null;
        if(applicationId==null || applicationId<=0 || stageId==null || stageId<=0)
            throw bad("Candidatura e etapa obrigatórias");

        // Same serialization lock as start/submit and human/vote decisions.
        var application=decisions.lockApplication(communityId,applicationId);
        if(application==null) throw missing();
        if(!system && application.candidateId()==actor.user().getId())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Não pode decidir sua própria candidatura");
        if(!"IN_PROGRESS".equals(application.status()))
            throw conflict("Candidatura não está mais em avaliação");
        var stages=decisions.stagesLocked(communityId,applicationId,application.versionId());
        int currentIndex=-1;
        for(int i=0;i<stages.size();i++)
            if(stages.get(i).id()==stageId) { currentIndex=i;break; }
        if(currentIndex<0) throw missing();
        var current=stages.get(currentIndex);
        if(!"AUTO_EVALUATION".equals(current.type()) ||
            !"AWAITING_CANDIDATE".equals(current.status()))
            throw conflict("Etapa não aceita consolidação objetiva");
        for(int i=0;i<stages.size();i++) {
            if(i<currentIndex && !"COMPLETED".equals(stages.get(i).status()))
                throw conflict("Existem etapas anteriores não concluídas");
            if(i>currentIndex && !"PENDING".equals(stages.get(i).status()))
                throw conflict("Existe etapa posterior já iniciada");
        }
        if(decisions.decision(communityId,applicationId,stageId)!=null)
            throw conflict("Etapa já foi consolidada");

        var attemptPolicy=attempts.policy(communityId,application.versionId(),stageId);
        var scoringPolicy=grades.policy(communityId,application.versionId(),stageId);
        if(attemptPolicy==null || scoringPolicy==null)
            throw conflict("Política congelada incompleta");
        var now=attempts.dbNow();
        if(now==null) throw new IllegalStateException("Relógio do banco indisponível");
        var history=attempts.attemptsLocked(communityId,applicationId,stageId);
        int submitted=0;
        for(var attempt:history) {
            if("SUBMITTED".equals(attempt.status())) submitted++;
            else if("STARTED".equals(attempt.status())) {
                // Force a current transition before closing; never steal a live attempt.
                if(now.isBefore(attempt.expiresAt()))
                    throw conflict("Há tentativa em andamento dentro do prazo");
                if(!attempts.expire(communityId,attempt.id()))
                    throw conflict("Tentativa alterada concorrentemente");
            } else if(!"EXPIRED".equals(attempt.status()) && !"BLOCKED".equals(attempt.status()))
                throw conflict("Tentativa em estado desconhecido");
        }
        var window=RecruitmentExamWindow.inspect(attemptPolicy,history,now);
        if(window.closure(submitted)!=RecruitmentExamWindow.Closure.READY)
            throw conflict("Ainda é possível iniciar novas tentativas");
        boolean integrityBlocked=window.integrityBlocked();

        if(system && integrityBlocked)
            throw conflict("Bloqueio de integridade exige análise humana");
        // Automatic rejection and last-stage conclusion are allowed: the candidate
        // only sees any result after the separate, manual publication.

        List<Grade> scores=grades.gradesLocked(communityId,applicationId,stageId);
        // Submitted-but-ungraded rows are a data consistency blocker, never a zero.
        if(scores.size()!=submitted)
            throw conflict("Há tentativas enviadas sem correção concluída");
        // Integrity block ends the exam even if earlier attempts had passing
        // grades. The manager explicitly finalizes; result is never published here.
        var selected=integrityBlocked ? null : RecruitmentObjectiveGradeSelector.select(
            scores,scoringPolicy.resultStrategy());
        Long selectedId=selected==null?null:selected.attemptId();
        BigDecimal selectedPercentage=selected==null?null:
            BigDecimal.valueOf(selected.earnedPoints()).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(selected.possiblePoints()),4,
                    java.math.RoundingMode.HALF_UP);
        String outcome;
        String reason;
        if(integrityBlocked || selected==null) {
            if(system) throw conflict("Prova sem nota válida exige análise humana");
            outcome="REJECT";
            reason=integrityBlocked
                ? "Prova bloqueada após alcançar limite configurado de saídas da tela"
                : "Prova objetiva sem tentativa enviada válida após encerramento das oportunidades";
        } else {
            String detail="; tentativa "+selectedId+": "+selected.earnedPoints()
                +"/"+selected.possiblePoints()+" pontos; política "
                +scoringPolicy.resultStrategy();
            var band=RecruitmentAutomaticDecision.evaluateExam(selected.earnedPoints(),
                selected.possiblePoints(),scoringPolicy.passingPercentage(),
                scoringPolicy.autoApprovePercentage());
            if(band!=null) {
                if(choice!=null && choice.outcome()!=null && !band.outcome().equals(choice.outcome()))
                    throw conflict("A nota já determina o resultado desta etapa");
                outcome=band.outcome();
                reason=band.reason()+detail;
            } else {
                // Intermediate band: only a person may decide, approving or rejecting.
                if(system) throw conflict("Nota na faixa intermediária exige decisão de um decisor");
                if(choice==null || !List.of("APPROVE","REJECT").contains(choice.outcome()))
                    throw conflict("Nota na faixa intermediária: informe aprovar ou reprovar");
                String why=choice.reason()==null ? null : choice.reason().strip();
                if("REJECT".equals(choice.outcome()) && (why==null || why.length()<10))
                    throw bad("Reprovação exige justificativa de pelo menos 10 caracteres");
                if(why!=null && why.length()>1500) throw bad("Justificativa muito longa");
                outcome=choice.outcome();
                reason="Faixa intermediária decidida por pessoa"+detail
                    +(why==null ? "" : ". "+why);
            }
        }
        try {
            if(system)
                decisions.insertSystemObjectiveDecision(communityId,applicationId,stageId,
                    outcome,reason,selectedId);
            else
                decisions.insertObjectiveDecision(communityId,applicationId,stageId,
                    actor.user().getId(),outcome,reason,selectedId);
        } catch(DataIntegrityViolationException duplicate) {
            throw conflict("Decisão objetiva já registrada ou referência inválida");
        }
        if(!decisions.completeObjective(communityId,applicationId,stageId))
            throw conflict("Etapa modificada concorrentemente");

        var transition=RecruitmentStageProgression.afterDecision(
            decisions,communityId,applicationId,stages,currentIndex,outcome);

        if(system) {
            if(audits.insertSystemEvent(communityId,"RECRUITMENT_OBJECTIVE_STAGE_FINALIZED",
                "RECRUITMENT_APPLICATION_STAGE",applicationId+":"+stageId)!=1)
                throw new IllegalStateException("Auditoria automática não registrada");
        } else {
        var event=new CommunityAuditLog();
        event.setCommunity(actor.community());event.setActorUser(actor.user());
        event.setAction("RECRUITMENT_OBJECTIVE_STAGE_FINALIZED");
        event.setTargetType("RECRUITMENT_APPLICATION_STAGE");
        event.setTargetId(applicationId+":"+stageId);audits.save(event);
        }

        if("AWAITING_REVIEW".equals(transition.nextStageStatus()))
            lifecycle.stageOpened(communityId,applicationId,transition.nextStageId(),
                application.versionId());

        return new Finalization(
            decisions.decision(communityId,applicationId,stageId),
            applicationId,stageId,selectedId,"APPROVE".equals(outcome),
            selectedPercentage,transition.applicationStatus(),transition.nextStageId(),transition.nextStageStatus()
        );
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT,message);
    }
    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Etapa indisponível");
    }
    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);
    }
}
