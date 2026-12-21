package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Irreversible administrative deletion of a process and all its applications. Reserved for the
 * Community owner/admin, confirmed with the actor's own password and the typed process title.
 * Archiving remains the normal way to retire a process.
 */
@Service
public class RecruitmentProcessPurgeService {
    private static final Logger LOG = LoggerFactory.getLogger(RecruitmentProcessPurgeService.class);

    public record PurgeRequest(String password, String confirmTitle) {}
    public record PurgeResult(long processId, int applicationsRemoved) {}

    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentProcessPurgeRepository repository;
    private final CommunityAuditLogRepository audits;
    private final PasswordEncoder passwords;

    public RecruitmentProcessPurgeService(
        RecruitmentFeatureGate gate, CommunityAuthorizationService authorization,
        RecruitmentProcessPurgeRepository repository, CommunityAuditLogRepository audits,
        PasswordEncoder passwords
    ) {
        this.gate = gate; this.authorization = authorization; this.repository = repository;
        this.audits = audits; this.passwords = passwords;
    }

    @Transactional
    public PurgeResult purge(Authentication auth, Integer communityId, Long processId, PurgeRequest request) {
        gate.requireEnabledFor(communityId);
        var actor = authorization.requireCapability(auth, communityId,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        if (!actor.activeMember() || !(actor.owner() || actor.communityAdmin())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Somente o dono ou um administrador da comunidade pode excluir um processo");
        }
        if (processId == null || processId <= 0 || request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pedido inválido");
        }
        String hash = actor.user().getPasswordHash();
        if (hash == null || hash.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Defina uma senha na sua conta para confirmar esta ação");
        }
        // 403, not 401: a wrong password must not look like an expired session to the client.
        if (request.password() == null || !passwords.matches(request.password(), hash)) {
            LOG.warn("Recruitment purge refused: wrong password community={} process={} actor={}",
                communityId, processId, actor.user().getId());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Senha incorreta");
        }
        String title = repository.lockedTitle(communityId, processId);
        if (title == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Processo indisponível");
        }
        if (request.confirmTitle() == null || !title.equals(request.confirmTitle().trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Digite o título exato do processo para confirmar");
        }
        Map<String, Integer> removed;
        try {
            removed = repository.purge(communityId, processId);
        } catch (DataIntegrityViolationException exception) {
            // Rolls the whole transaction back: nothing is half deleted.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "O processo possui dados vinculados inesperados e não foi excluído", exception);
        }
        if (removed.getOrDefault("process", 0) != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "O processo mudou. Recarregue e tente de novo");
        }
        var record = new CommunityAuditLog();
        record.setCommunity(actor.community());
        record.setActorUser(actor.user());
        record.setAction("RECRUITMENT_PROCESS_PURGED");
        record.setTargetType("RECRUITMENT");
        record.setTargetId(String.valueOf(processId));
        audits.save(record);
        LOG.info("Recruitment process purged community={} process={} actor={} removed={}",
            communityId, processId, actor.user().getId(), removed);
        return new PurgeResult(processId, removed.getOrDefault("applications", 0));
    }
}
