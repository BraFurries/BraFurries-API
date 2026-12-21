package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentDraftDtos.*;
import static com.Brafurries.API.user.recruitment.RecruitmentImportDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.Brafurries.API.user.recruitment.RecruitmentConfigurationService.ProcessConfiguration;
import com.Brafurries.API.user.recruitment.RecruitmentConfigurationService.StageConfiguration;
import com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.*;
import com.Brafurries.API.user.recruitment.RecruitmentStageEditorDtos.StageDefinitionResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class RecruitmentImportServiceTest {
    private static final int COMMUNITY = 11;

    @Mock CommunityAuthorizationService authorization;
    @Mock RecruitmentDraftService drafts;
    @Mock RecruitmentConfigurationService configuration;
    @Mock RecruitmentEligibilityService eligibility;
    @Mock CommunityAuditLogRepository audits;
    @Mock Authentication auth;

    private RecruitmentImportService service;

    @BeforeEach
    void setUp() {
        service = new RecruitmentImportService(new RecruitmentFeatureGate(true, COMMUNITY),
            authorization, drafts, configuration, eligibility, audits);
    }

    private void authorized() {
        var community = new Community();
        community.setId(COMMUNITY);
        var user = new User();
        user.setId(99);
        var actor = new CommunityAuthorizationService.CommunityAccessContext(
            community, user, false, false, true,
            Set.of(CommunityCapability.RECRUITMENT_MANAGE_PROCESSES), List.of(), Map.of(), Set.of());
        when(authorization.requireCapability(auth, COMMUNITY,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES)).thenReturn(actor);
    }

    private static ProcessResponse process(long revision) {
        return new ProcessResponse(7L, COMMUNITY, "Seleção", null, "DRAFT", "PRIVATE", "CLOSED", 1, revision);
    }

    private static StageDocument stage(String name, StageType type) {
        return new StageDocument(name, name, type, null, null, null, null, null);
    }

    private static ProcessDocument document(EligibilityDocument eligibility, String terms, StageDocument... stages) {
        return new ProcessDocument(SCHEMA, VERSION, new ProcessInfo("Seleção", null), eligibility, terms,
            List.of(stages));
    }

    @Test
    void createsTheDraftStageByStageChainingRevisionsAndConfiguringOnlyStagesWithContent() {
        authorized();
        when(eligibility.options(COMMUNITY)).thenReturn(new EligibilityOptions(
            List.of(new EligibilityRoleOption(5, "Staff", true), new EligibilityRoleOption(6, "Antigo", false)),
            List.of(new EligibilityNetworkOption("DISCORD", 8, "Servidor oficial", true))));
        when(drafts.create(eq(auth), eq(COMMUNITY), any())).thenReturn(process(0));
        when(drafts.appendStage(eq(auth), eq(COMMUNITY), eq(7L), any())).thenReturn(
            new StageResponse(100L, 7L, 30L, 1, "Inscrição", "Inscrição", StageType.APPLICATION),
            new StageResponse(101L, 7L, 30L, 2, "Prova", "Prova", StageType.AUTO_EVALUATION));
        when(drafts.detail(auth, COMMUNITY, 7L)).thenReturn(
            new ProcessDraftResponse(process(1), List.of()),
            new ProcessDraftResponse(process(3), List.of()),
            new ProcessDraftResponse(process(4), List.of()));
        var form = new RecruitmentFormDefinition(List.of());
        var exam = new StageDocument("Prova", "Prova", StageType.AUTO_EVALUATION, null, form, null,
            new AttemptDocument(1, 600, null, true, 3, true),
            new GradeDocument(new java.math.BigDecimal("60"), "BEST", null, null));
        when(configuration.saveStage(eq(auth), eq(COMMUNITY), eq(7L), eq(101L), any()))
            .thenReturn(new StageDefinitionResponse(101L, 7L, 30L, 2, "Prova", "Prova",
                StageType.AUTO_EVALUATION, null, form, 3L));
        when(configuration.saveProcess(eq(auth), eq(COMMUNITY), eq(7L), any())).thenReturn(
            new PublicationCheck(7L, 30L, 4L, true, 2, List.of(), null, null));

        var result = service.importProcess(auth, COMMUNITY, document(
            new EligibilityDocument(30, "ANY", List.of(" staff "), true, 2,
                List.of(new NetworkDocument("discord", "Servidor Oficial", 10))),
            "Termos de participação do processo.",
            stage("Inscrição", StageType.APPLICATION), exam));

        assertEquals(2, result.stageCount());
        assertTrue(result.readyToPublish());
        var appended = ArgumentCaptor.forClass(CreateStageRequest.class);
        verify(drafts, times(2)).appendStage(eq(auth), eq(COMMUNITY), eq(7L), appended.capture());
        assertEquals(0L, appended.getAllValues().get(0).expectedRevision());
        assertEquals(1L, appended.getAllValues().get(1).expectedRevision());
        var saved = ArgumentCaptor.forClass(StageConfiguration.class);
        verify(configuration, times(1)).saveStage(eq(auth), eq(COMMUNITY), eq(7L), anyLong(), saved.capture());
        assertEquals(3L, saved.getValue().definition().expectedRevision());
        assertEquals(3L, saved.getValue().attemptPolicy().expectedRevision());
        assertEquals("PRIVATE", saved.getValue().gradePolicy().scoreVisibility());
        var config = ArgumentCaptor.forClass(ProcessConfiguration.class);
        verify(configuration).saveProcess(eq(auth), eq(COMMUNITY), eq(7L), config.capture());
        assertEquals(3L, config.getValue().expectedRevision());
        assertEquals(List.of(5), config.getValue().eligibility().requiredRoleIds());
        assertEquals(8, config.getValue().eligibility().networkRequirements().get(0).networkId());
        var audit = ArgumentCaptor.forClass(CommunityAuditLog.class);
        verify(audits).save(audit.capture());
        assertEquals("RECRUITMENT_PROCESS_IMPORTED", audit.getValue().getAction());
    }

    @Test
    void unknownRolesAbortBeforeAnythingIsCreated() {
        authorized();
        when(eligibility.options(COMMUNITY)).thenReturn(new EligibilityOptions(
            List.of(new EligibilityRoleOption(5, "Staff", true)), List.of()));
        var ex = assertThrows(ResponseStatusException.class, () -> service.importProcess(auth, COMMUNITY,
            document(new EligibilityDocument(0, "ANY", List.of("Staff", "Cargo inexistente"), false, 0, null),
                null, stage("Inscrição", StageType.APPLICATION))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
        assertTrue(ex.getReason().contains("Cargo inexistente"));
        verifyNoInteractions(drafts, configuration);
        verifyNoInteractions(audits);
    }

    @Test
    void invalidDocumentsAreRejectedBeforeAnyWrite() {
        authorized();
        var wrongSchema = new ProcessDocument("outro", VERSION, new ProcessInfo("X", null), null, null,
            List.of(stage("A", StageType.APPLICATION)));
        var wrongVersion = new ProcessDocument(SCHEMA, 99, new ProcessInfo("X", null), null, null,
            List.of(stage("A", StageType.APPLICATION)));
        var examWithDecision = document(null, null, new StageDocument("P", "P", StageType.AUTO_EVALUATION,
            null, null, RecruitmentDecisionPolicy.legacyDefault(), null, null));
        var humanWithAttempts = document(null, null, new StageDocument("H", "H", StageType.HUMAN_EVALUATION,
            null, null, null, new AttemptDocument(1, 60, null, null, null, null), null));
        for (var bad : List.of(wrongSchema, wrongVersion, examWithDecision, humanWithAttempts)) {
            assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.importProcess(auth, COMMUNITY, bad)).getStatusCode());
        }
        verifyNoInteractions(drafts, configuration, audits);
    }

    @Test
    void stageFailuresNameTheStageSoTheFileCanBeFixed() {
        authorized();
        when(drafts.create(eq(auth), eq(COMMUNITY), any())).thenReturn(process(0));
        when(drafts.appendStage(eq(auth), eq(COMMUNITY), eq(7L), any())).thenReturn(
            new StageResponse(100L, 7L, 30L, 1, "Inscrição", "Inscrição", StageType.APPLICATION));
        when(drafts.detail(auth, COMMUNITY, 7L)).thenReturn(new ProcessDraftResponse(process(1), List.of()));
        when(configuration.saveStage(eq(auth), eq(COMMUNITY), eq(7L), eq(100L), any()))
            .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pergunta sem rótulo"));
        var withForm = new StageDocument("Inscrição", "Inscrição", StageType.APPLICATION,
            new RecruitmentFormDefinition(List.of()), null, null, null, null);
        var ex = assertThrows(ResponseStatusException.class,
            () -> service.importProcess(auth, COMMUNITY, document(null, null, withForm)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("Etapa 1 (Inscrição): Pergunta sem rótulo", ex.getReason());
        verifyNoInteractions(audits);
    }

    @Test
    void manageCapabilityIsRequired() {
        when(authorization.requireCapability(auth, COMMUNITY,
            CommunityCapability.RECRUITMENT_MANAGE_PROCESSES))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () ->
            service.importProcess(auth, COMMUNITY, document(null, null, stage("A", StageType.APPLICATION))))
            .getStatusCode());
        verifyNoInteractions(drafts, configuration, eligibility, audits);
    }
}
