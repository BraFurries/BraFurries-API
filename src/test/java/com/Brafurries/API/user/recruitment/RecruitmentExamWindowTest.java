package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static com.Brafurries.API.user.recruitment.RecruitmentExamWindow.Availability.*;
import static com.Brafurries.API.user.recruitment.RecruitmentExamWindow.Closure.*;
import com.Brafurries.API.user.recruitment.RecruitmentCandidateAttemptRepository.Attempt;
import com.Brafurries.API.user.recruitment.RecruitmentCandidateAttemptRepository.Policy;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecruitmentExamWindowTest {
    static final Instant NOW=Instant.parse("2026-10-23T15:00:00Z");
    Policy policy(int max,Instant deadline) { return new Policy(max,120,deadline,false,null,false); }
    Attempt attempt(String status,Instant expiry) {
        return new Attempt(800,100,501,1,status,NOW.minusSeconds(120),expiry,null);
    }
    @Test void exhaustedSubmissionAndMissingGrade() {
        var state=RecruitmentExamWindow.inspect(policy(1,null),
            List.of(attempt("SUBMITTED",NOW)),NOW);
        assertEquals(EXHAUSTED,state.availability());
        assertEquals(READY,state.closure(1));
        assertEquals(GRADING_PENDING,state.closure(0));
    }
    @Test void flexibleDeadlineDoesNotStealLiveAttempt() {
        var state=RecruitmentExamWindow.inspect(policy(1,NOW.minusSeconds(1)),
            List.of(attempt("STARTED",NOW.plusSeconds(1))),NOW);
        assertEquals(RESUMABLE,state.availability());
        assertEquals(LIVE_ATTEMPT,state.closure(0));
    }
    @Test void expiredAttemptCountsAndRemainingOpportunityStaysAvailable() {
        var history=List.of(attempt("STARTED",NOW));
        assertEquals(EXHAUSTED,RecruitmentExamWindow.inspect(policy(1,null),history,NOW).availability());
        var state=RecruitmentExamWindow.inspect(policy(2,null),history,NOW);
        assertEquals(AVAILABLE,state.availability());
        assertEquals(OPEN,state.closure(0));
    }
    @Test void exactDeadlineAndIntegrityBlockCloseOpportunities() {
        assertEquals(DEADLINE_PASSED,RecruitmentExamWindow.inspect(policy(2,NOW),List.of(),NOW).availability());
        var state=RecruitmentExamWindow.inspect(policy(5,null),
            List.of(attempt("BLOCKED",NOW.plusSeconds(60))),NOW);
        assertEquals(BLOCKED,state.availability());
        assertTrue(state.integrityBlocked());
        assertEquals(READY,state.closure(0));
    }
}
