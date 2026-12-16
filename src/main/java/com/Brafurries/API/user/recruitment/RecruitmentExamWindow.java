package com.Brafurries.API.user.recruitment;

import com.Brafurries.API.user.recruitment.RecruitmentCandidateAttemptRepository.Attempt;
import com.Brafurries.API.user.recruitment.RecruitmentCandidateAttemptRepository.Policy;
import java.time.Instant;
import java.util.List;

/** Server-clock preview of the same opportunity rules used for objective closure. */
final class RecruitmentExamWindow {
    private RecruitmentExamWindow() {}

    enum Availability { AVAILABLE, RESUMABLE, EXHAUSTED, DEADLINE_PASSED, BLOCKED, UNAVAILABLE }
    enum Closure { READY, OPEN, LIVE_ATTEMPT, GRADING_PENDING, UNAVAILABLE, FINALIZED }

    record State(Availability availability,int attemptsUsed,Integer maxAttempts,
                 boolean liveAttempt,boolean integrityBlocked,int submittedCount) {
        Closure closure(int gradedCount) {
            if(availability==Availability.UNAVAILABLE) return Closure.UNAVAILABLE;
            if(liveAttempt) return Closure.LIVE_ATTEMPT;
            if(availability==Availability.AVAILABLE || availability==Availability.RESUMABLE)
                return Closure.OPEN;
            return gradedCount==submittedCount ? Closure.READY : Closure.GRADING_PENDING;
        }
    }

    static State inspect(Policy policy,List<Attempt> history,Instant now) {
        boolean blocked=false,live=false,unknown=false;
        int submitted=0;
        for(var attempt:history) {
            switch(attempt.status()) {
                case "BLOCKED" -> blocked=true;
                case "SUBMITTED" -> submitted++;
                case "STARTED" -> {
                    if(now==null || attempt.expiresAt()==null) unknown=true;
                    else if(now.isBefore(attempt.expiresAt())) live=true;
                }
                case "EXPIRED" -> { }
                default -> unknown=true;
            }
        }
        Integer maximum=policy==null?null:policy.maxAttempts();
        Availability availability;
        if(unknown || policy==null || now==null) availability=Availability.UNAVAILABLE;
        else if(blocked) availability=Availability.BLOCKED;
        else if(live) availability=Availability.RESUMABLE;
        else if(policy.deadlineAt()!=null && !now.isBefore(policy.deadlineAt()))
            availability=Availability.DEADLINE_PASSED;
        else if(history.size()>=policy.maxAttempts()) availability=Availability.EXHAUSTED;
        else availability=Availability.AVAILABLE;
        return new State(availability,history.size(),maximum,live,blocked,submitted);
    }
}
