package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentImportDtos.*;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.Brafurries.API.user.recruitment.RecruitmentConfigurationService.ProcessConfiguration;
import com.Brafurries.API.user.recruitment.RecruitmentConfigurationService.StageConfiguration;
import com.Brafurries.API.user.recruitment.RecruitmentDraftDtos.CreateProcessRequest;
import com.Brafurries.API.user.recruitment.RecruitmentDraftDtos.CreateStageRequest;
import com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.EligibilityNetworkOption;
import com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.EligibilityOptions;
import com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.EligibilityRoleOption;
import com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.EligibilityRules;
import com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.NetworkRequirement;
import com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.PublicationCheck;
import com.Brafurries.API.user.recruitment.RecruitmentStageEditorDtos.SaveStageRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Creates a DRAFT from a portable document by composing the same services the editor
 * uses, so every rule (form validation, policies, revisions, authorization, audit) is
 * the editor's rule. All-or-nothing: any failure rolls the whole import back.
 */
@Service
public class RecruitmentImportService {
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentDraftService drafts;
    private final RecruitmentConfigurationService configuration;
    private final RecruitmentEligibilityService eligibility;
    private final CommunityAuditLogRepository audits;

    public RecruitmentImportService(
        RecruitmentFeatureGate gate, CommunityAuthorizationService authorization,
        RecruitmentDraftService drafts, RecruitmentConfigurationService configuration,
        RecruitmentEligibilityService eligibility, CommunityAuditLogRepository audits
    ) {
        this.gate = gate;
        this.authorization = authorization;
        this.drafts = drafts;
        this.configuration = configuration;
        this.eligibility = eligibility;
        this.audits = audits;
    }

    @Transactional
    public ImportResult importProcess(Authentication auth, Integer communityId, ProcessDocument document) {
        gate.requireEnabledFor(communityId);
        var actor = authorization.requireCapability(auth, communityId,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        validate(document);
        EligibilityRules rules = resolveEligibility(communityId, document.eligibility());

        var process = drafts.create(auth, communityId,
            new CreateProcessRequest(document.process().title(), document.process().description()));
        long processId = process.id();
        long revision = process.draftRevision();

        int number = 0;
        for (StageDocument stage : document.stages()) {
            number++;
            try {
                var created = drafts.appendStage(auth, communityId, processId,
                    new CreateStageRequest(stage.internalName(), stage.publicName(), stage.stageType(), revision));
                revision = drafts.detail(auth, communityId, processId).process().draftRevision();
                if (hasContent(stage)) {
                    revision = configuration.saveStage(auth, communityId, processId, created.id(),
                        stageConfiguration(stage, revision)).draftRevision();
                }
            } catch (ResponseStatusException failure) {
                throw new ResponseStatusException(failure.getStatusCode(),
                    "Etapa " + number + " (" + stage.internalName() + "): " + failure.getReason(), failure);
            }
        }

        PublicationCheck check;
        if (rules != null || document.termsText() != null) {
            try {
                check = configuration.saveProcess(auth, communityId, processId,
                    new ProcessConfiguration(revision, rules, document.termsText()));
            } catch (ResponseStatusException failure) {
                throw new ResponseStatusException(failure.getStatusCode(),
                    "Elegibilidade ou termos: " + failure.getReason(), failure);
            }
        } else {
            check = null;
        }
        var finalProcess = drafts.detail(auth, communityId, processId).process();
        audit(actor, processId);
        List<String> blockers = check == null ? List.of() : check.blockers();
        return new ImportResult(finalProcess, document.stages().size(),
            check != null && check.ready(), blockers);
    }

    /** The model file shipped with the API, so the format is never documented twice. */
    public com.fasterxml.jackson.databind.JsonNode template(Authentication auth, Integer communityId) {
        gate.requireEnabledFor(communityId);
        authorization.requireCapability(auth, communityId, CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        try (var stream = getClass().getResourceAsStream("/recruitment/process-template.json")) {
            if (stream == null) throw new IllegalStateException("Modelo de importação ausente");
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(stream);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Modelo de importação ilegível", failure);
        }
    }

    /** Markdown guide that ships with the template. */
    public String guide(Authentication auth, Integer communityId) {
        gate.requireEnabledFor(communityId);
        authorization.requireCapability(auth, communityId, CommunityCapability.RECRUITMENT_MANAGE_PROCESSES);
        try (var stream = getClass().getResourceAsStream("/recruitment/process-import-guide.md")) {
            if (stream == null) throw new IllegalStateException("Guia de importação ausente");
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Guia de importação ilegível", failure);
        }
    }

    private void validate(ProcessDocument document) {
        if (document == null || !SCHEMA.equals(document.schema())) {
            throw invalid("Arquivo não é um processo seletivo da BraFurries (schema inválido)");
        }
        if (document.version() == null || document.version() != VERSION) {
            throw invalid("Versão do arquivo não suportada: " + document.version());
        }
        if (document.stages() == null || document.stages().isEmpty()) {
            throw invalid("O arquivo precisa ter ao menos uma etapa");
        }
        int number = 0;
        for (StageDocument stage : document.stages()) {
            number++;
            boolean automatic = stage.stageType() == RecruitmentDraftDtos.StageType.AUTO_EVALUATION;
            if (automatic && stage.decisionPolicy() != null) {
                throw invalid("Etapa " + number + ": prova automática não usa política de decisão");
            }
            if (!automatic && (stage.attemptPolicy() != null || stage.gradePolicy() != null)) {
                throw invalid("Etapa " + number + ": só a prova automática tem tentativas e nota de corte");
            }
        }
    }

    private boolean hasContent(StageDocument stage) {
        return stage.candidateForm() != null || stage.staffForm() != null
            || stage.decisionPolicy() != null || stage.attemptPolicy() != null
            || stage.gradePolicy() != null;
    }

    private StageConfiguration stageConfiguration(StageDocument stage, long revision) {
        var attempt = stage.attemptPolicy();
        var grade = stage.gradePolicy();
        return new StageConfiguration(
            new SaveStageRequest(stage.internalName(), stage.publicName(), stage.stageType(),
                stage.candidateForm(), stage.staffForm(), revision),
            stage.decisionPolicy(),
            attempt == null ? null : new RecruitmentCandidateAttemptService.ConfigureRequest(
                revision, attempt.maxAttempts(), attempt.timeLimitSeconds(), attempt.deadlineAt(),
                attempt.hardDeadline(), attempt.maxFocusLosses(), attempt.blockCopy()),
            grade == null ? null : new RecruitmentObjectiveGradeService.ConfigureRequest(
                revision, grade.passingPercentage(), grade.resultStrategy(),
                grade.scoreVisibility() == null ? "PRIVATE" : grade.scoreVisibility(),
                grade.scoreReleaseAt(), grade.autoApprovePercentage()));
    }

    /** Names become ids of THIS community; anything that does not resolve aborts the import. */
    private EligibilityRules resolveEligibility(Integer communityId, EligibilityDocument source) {
        if (source == null) return null;
        EligibilityOptions options = eligibility.options(communityId);
        List<String> missing = new ArrayList<>();
        List<Integer> roleIds = new ArrayList<>();
        for (String name : source.requiredRoles() == null ? List.<String>of() : source.requiredRoles()) {
            var matches = options.roles().stream()
                .filter(EligibilityRoleOption::active)
                .filter(role -> same(role.name(), name)).toList();
            if (matches.size() == 1) roleIds.add(matches.get(0).id());
            else missing.add("cargo \"" + name + "\"" + (matches.size() > 1 ? " (ambíguo)" : ""));
        }
        List<NetworkRequirement> networks = new ArrayList<>();
        for (NetworkDocument network : source.networkRequirements() == null
            ? List.<NetworkDocument>of() : source.networkRequirements()) {
            var matches = options.networks().stream()
                .filter(option -> option.networkType() != null
                    && option.networkType().equalsIgnoreCase(String.valueOf(network.networkType())))
                .filter(option -> same(option.name(), network.networkName())).toList();
            if (matches.size() == 1) {
                networks.add(new NetworkRequirement(matches.get(0).networkType(), matches.get(0).id(),
                    network.minDays() == null ? 0 : network.minDays()));
            } else {
                missing.add("rede \"" + network.networkName() + "\" (" + network.networkType() + ")"
                    + (matches.size() > 1 ? " (ambígua)" : ""));
            }
        }
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Não encontrado nesta Community: " + String.join(", ", missing));
        }
        return new EligibilityRules(
            source.minMembershipDays() == null ? 0 : source.minMembershipDays(),
            source.requiredRoleMode(), roleIds,
            Boolean.TRUE.equals(source.noActivePunishments()),
            source.punishmentFreeMonths() == null ? 0 : source.punishmentFreeMonths(), networks);
    }

    private static boolean same(String left, String right) {
        return left != null && right != null
            && left.trim().toLowerCase(Locale.ROOT).equals(right.trim().toLowerCase(Locale.ROOT));
    }

    private ResponseStatusException invalid(String text) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, text);
    }

    private void audit(CommunityAuthorizationService.CommunityAccessContext actor, long processId) {
        CommunityAuditLog record = new CommunityAuditLog();
        record.setCommunity(actor.community());
        record.setActorUser(actor.user());
        record.setAction("RECRUITMENT_PROCESS_IMPORTED");
        record.setTargetType("RECRUITMENT");
        record.setTargetId(String.valueOf(processId));
        audits.save(record);
    }
}
