package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentImportDtos.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

/** The shipped model must always be importable: it goes through the editor's real validators. */
class RecruitmentImportTemplateTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final RecruitmentFormValidator forms = new RecruitmentFormValidator();

    @Test
    void shippedTemplateIsAValidDocumentAcceptedByTheEditorValidators() throws Exception {
        ProcessDocument document;
        try (InputStream stream = getClass().getResourceAsStream("/recruitment/process-template.json")) {
            assertNotNull(stream);
            document = mapper.readValue(stream, ProcessDocument.class);
        }
        assertEquals(SCHEMA, document.schema());
        assertEquals(VERSION, document.version());
        assertFalse(document.stages().isEmpty());
        assertTrue(document.stages().size() <= MAX_STAGES);
        for (StageDocument stage : document.stages()) {
            boolean automatic = stage.stageType() == RecruitmentDraftDtos.StageType.AUTO_EVALUATION;
            assertDoesNotThrow(() -> forms.validate(stage.candidateForm(), false, stage.stageType()));
            assertDoesNotThrow(() -> forms.validate(stage.staffForm(), true, stage.stageType()));
            if (automatic) {
                assertNotNull(stage.attemptPolicy());
                assertNotNull(stage.gradePolicy());
                assertNull(stage.decisionPolicy());
            } else {
                assertNull(stage.attemptPolicy());
                assertNull(stage.gradePolicy());
            }
            if (automatic) {
                assertNotNull(stage.gradePolicy().autoApprovePercentage());
            } else if (stage.decisionPolicy() != null) {
                assertTrue(stage.decisionPolicy().runsAutomatically());
                assertDoesNotThrow(() -> RecruitmentDecisionPolicy.validate(stage.decisionPolicy()));
            }
            if (stage.attemptPolicy() != null) {
                assertTrue(stage.attemptPolicy().maxAttempts() >= 1 && stage.attemptPolicy().maxAttempts() <= 5);
                assertTrue(stage.attemptPolicy().timeLimitSeconds() >= 60);
                assertNotNull(stage.attemptPolicy().hardDeadline());
            }
        }
    }

    @Test
    void guideShipsWithTheTemplateAndDocumentsEveryStageTypeAndPolicyField() throws Exception {
        String guide;
        try (InputStream stream = getClass().getResourceAsStream("/recruitment/process-import-guide.md")) {
            assertNotNull(stream);
            guide = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        for (var type : RecruitmentDraftDtos.StageType.values()) {
            assertTrue(guide.contains("`" + type.name() + "`"), "guide misses stage type " + type);
        }
        for (var type : RecruitmentFormDefinition.QuestionType.values()) {
            assertTrue(guide.contains("`" + type.name() + "`"), "guide misses question type " + type);
        }
        for (String field : new String[] {"maxAttempts", "timeLimitSeconds", "hardDeadline", "deadlineAt",
            "maxFocusLosses", "blockCopy", "passingPercentage", "resultStrategy", "scoreVisibility",
            "scoreReleaseAt", "autoApprovePercentage", "automatic", "scoreRejectBelow",
            "scoreApproveFrom", "reviewMode", "decisionMode", "minimumAssessments", "minimumVotes", "tiePolicy",
            "requiredRoleMode", "requiredRoles", "networkRequirements", "termsText"}) {
            assertTrue(guide.contains("`" + field + "`"), "guide misses field " + field);
        }
        for (var mode : RecruitmentDecisionPolicy.TiePolicy.values()) assertTrue(guide.contains(mode.name()));
        assertTrue(guide.contains(SCHEMA));
    }
}
