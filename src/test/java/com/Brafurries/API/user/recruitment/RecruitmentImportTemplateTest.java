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
            if (stage.attemptPolicy() != null) {
                assertTrue(stage.attemptPolicy().maxAttempts() >= 1 && stage.attemptPolicy().maxAttempts() <= 5);
                assertTrue(stage.attemptPolicy().timeLimitSeconds() >= 60);
                assertNotNull(stage.attemptPolicy().hardDeadline());
            }
        }
    }
}
