package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.*;
import static com.Brafurries.API.user.recruitment.RecruitmentStageEditorDtos.*;
import static com.Brafurries.API.user.recruitment.RecruitmentConfigurationService.*;
import java.util.List;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

class RecruitmentConfigurationServiceTest {
    final RecruitmentPublicationService publication=mock(RecruitmentPublicationService.class);
    final RecruitmentStageEditorService stages=mock(RecruitmentStageEditorService.class);
    final RecruitmentDecisionPolicyService decisions=mock(RecruitmentDecisionPolicyService.class);
    final RecruitmentCandidateAttemptService attempts=mock(RecruitmentCandidateAttemptService.class);
    final RecruitmentObjectiveGradeService grades=mock(RecruitmentObjectiveGradeService.class);
    final RecruitmentConfigurationService service=new RecruitmentConfigurationService(publication,stages,decisions,attempts,grades);
    final EligibilityRules rules=new EligibilityRules(30,"ANY",List.of(),false,0,List.of());

    private PublicationCheck check(long revision) {
        return new PublicationCheck(7L,8L,revision,false,1,List.of(),rules,null);
    }

    @Test void processWritesUseRevisionsReturnedByServer() {
        when(publication.configureEligibility(null,11,7L,new UpdateEligibilityRequest(2L,rules))).thenReturn(check(3));
        when(publication.configureTerms(null,11,7L,new UpdateTermsRequest(3L,"Termos completos para inscrição"))).thenReturn(check(4));
        assertEquals(4L,service.saveProcess(null,11,7L,new ProcessConfiguration(2L,rules,"Termos completos para inscrição")).draftRevision());
        var order=inOrder(publication);
        order.verify(publication).configureEligibility(null,11,7L,new UpdateEligibilityRequest(2L,rules));
        order.verify(publication).configureTerms(null,11,7L,new UpdateTermsRequest(3L,"Termos completos para inscrição"));
    }

    @Test void staleFirstWriteStopsAllSubsequentWrites() {
        when(publication.configureEligibility(any(),eq(11),eq(7L),any())).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT));
        assertThrows(ResponseStatusException.class,()->service.saveProcess(null,11,7L,new ProcessConfiguration(2L,rules,"Termos completos")));
        verify(publication,never()).configureTerms(any(),anyInt(),anyLong(),any());
    }

    @Test void automaticStageWritesDefinitionThenAttemptsThenGradesWithFreshRevision() {
        var type=RecruitmentDraftDtos.StageType.AUTO_EVALUATION;
        var definition=new SaveStageRequest("Prova","Prova",type,null,null,2L);
        var attempt=new RecruitmentCandidateAttemptService.ConfigureRequest(null,2,1800,null,true,null,false);
        var grade=new RecruitmentObjectiveGradeService.ConfigureRequest(null,new BigDecimal("70"),"BEST","PRIVATE",null);
        when(stages.update(null,11,7L,9L,definition)).thenReturn(new StageDefinitionResponse(9L,7L,8L,1,"Prova","Prova",type,null,null,3L));
        when(attempts.configure(eq(null),eq(11),eq(7L),eq(9L),any())).thenReturn(new RecruitmentCandidateAttemptService.PolicyResponse(9L,8L,4L,null));
        when(grades.configure(eq(null),eq(11),eq(7L),eq(9L),any())).thenReturn(new RecruitmentObjectiveGradeService.Configured(8L,9L,5L,null));
        assertEquals(5L,service.saveStage(null,11,7L,9L,new StageConfiguration(definition,null,attempt,grade)).draftRevision());
        var order=inOrder(stages,attempts,grades);
        order.verify(stages).update(null,11,7L,9L,definition);
        order.verify(attempts).configure(eq(null),eq(11),eq(7L),eq(9L),argThat(r->r.expectedRevision()==3L));
        order.verify(grades).configure(eq(null),eq(11),eq(7L),eq(9L),argThat(r->r.expectedRevision()==4L));
        verifyNoInteractions(decisions);
    }
}
