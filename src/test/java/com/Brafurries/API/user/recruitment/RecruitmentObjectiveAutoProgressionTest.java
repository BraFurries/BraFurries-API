package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class RecruitmentObjectiveAutoProgressionTest {
    private final RecruitmentObjectiveStageFinalizationService finalizer=
        mock(RecruitmentObjectiveStageFinalizationService.class);

    @Test void disabledNeverConsolidates() {
        new RecruitmentObjectiveAutoProgression(finalizer,false).afterSubmission(11,100L,501L);
        verifyNoInteractions(finalizer);
    }

    @Test void refusalsAndFailuresNeverReachTheCandidate() {
        var progression=new RecruitmentObjectiveAutoProgression(finalizer,true);
        when(finalizer.finalizeSystemStage(11,100L,501L))
            .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT,"analise"))
            .thenThrow(new IllegalStateException("audit"));
        assertDoesNotThrow(()->progression.afterSubmission(11,100L,501L));
        assertDoesNotThrow(()->progression.afterSubmission(11,100L,501L));
        verify(finalizer,times(2)).finalizeSystemStage(11,100L,501L);
    }
}
