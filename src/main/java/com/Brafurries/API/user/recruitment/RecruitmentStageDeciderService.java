package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.Brafurries.API.user.recruitment.RecruitmentStageDeciderRepository.Decider;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Process managers configure who takes the final human decision of a stage. */
@Service
public class RecruitmentStageDeciderService {
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentHumanReviewRepository stages;
    private final RecruitmentStageDeciderRepository deciders;
    private final CommunityAuditLogRepository audits;
    private final boolean enabled;

    public RecruitmentStageDeciderService(
        RecruitmentFeatureGate gate,CommunityAuthorizationService authorization,
        RecruitmentHumanReviewRepository stages,RecruitmentStageDeciderRepository deciders,
        CommunityAuditLogRepository audits,
        @Value("${app.recruitment.final-deciders.enabled:false}") boolean enabled
    ) {
        this.gate=gate;this.authorization=authorization;this.stages=stages;
        this.deciders=deciders;this.audits=audits;this.enabled=enabled;
    }

    public record DeciderRequest(Integer userId,Integer roleId) {}

    @Transactional(readOnly=true)
    public List<Decider> list(Authentication auth,Integer communityId,Long stageId) {
        manager(auth,communityId);
        stage(communityId,stageId);
        return deciders.list(communityId,stageId);
    }

    @Transactional
    public Decider assign(
        Authentication auth,Integer communityId,Long stageId,DeciderRequest request
    ) {
        var actor=manager(auth,communityId);
        var stage=stage(communityId,stageId);
        if (request==null || (request.userId()==null)==(request.roleId()==null))
            throw bad("Escolha exatamente uma pessoa ou cargo interno");
        if (request.userId()!=null && (request.userId()<=0 ||
            !stages.eligiblePerson(communityId,request.userId())))
            throw bad("Pessoa não pertence à Community");
        if (request.roleId()!=null && (request.roleId()<=0 ||
            !stages.eligibleRole(communityId,request.roleId())))
            throw bad("Cargo interno inexistente ou inativo");
        final long id;
        try {
            id=deciders.assign(communityId,stage,request.userId(),request.roleId(),
                actor.user().getId());
        } catch (DataIntegrityViolationException collision) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "A designação já existe ou não está mais disponível");
        }
        audit(actor,"RECRUITMENT_DECIDER_ASSIGNED","RECRUITMENT_STAGE",stageId.toString());
        return new Decider(id,stageId,request.userId(),request.roleId());
    }

    @Transactional
    public void revoke(
        Authentication auth,Integer communityId,Long stageId,Long deciderId
    ) {
        var actor=manager(auth,communityId);
        stage(communityId,stageId);
        if (deciderId==null || deciderId<=0 || !deciders.remove(communityId,stageId,deciderId))
            throw missing();
        audit(actor,"RECRUITMENT_DECIDER_REVOKED",
            "RECRUITMENT_STAGE_DECIDER",deciderId.toString());
    }

    private CommunityAuthorizationService.CommunityAccessContext manager(
        Authentication auth,Integer communityId
    ) {
        gate.requireEnabledFor(communityId);
        // The table may not exist yet while the flag is off.
        if (!enabled) throw missing();
        var actor=authorization.requireCapability(auth,communityId,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        if (!actor.activeMember()) throw missing();
        return actor;
    }

    private RecruitmentHumanReviewRepository.StageIdentity stage(Integer communityId,Long stageId) {
        if (stageId==null || stageId<=0) throw bad("Etapa inválida");
        var stage=stages.stage(communityId,stageId);
        if (stage==null) throw missing();
        return stage;
    }

    private void audit(CommunityAuthorizationService.CommunityAccessContext actor,
        String action,String type,String target) {
        var event=new CommunityAuditLog();
        event.setCommunity(actor.community());event.setActorUser(actor.user());
        event.setAction(action);event.setTargetType(type);event.setTargetId(target);
        audits.save(event);
    }

    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);
    }
    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Designação indisponível");
    }
}
