package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentVoteClosure.State.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecruitmentVoteClosureTest {
    private static final RecruitmentDecisionPolicy POLICY=new RecruitmentDecisionPolicy(
        RecruitmentDecisionPolicy.ReviewMode.COLLECTIVE,
        RecruitmentDecisionPolicy.DecisionMode.AUTOMATIC_VOTE,2,2,
        RecruitmentDecisionPolicy.TiePolicy.MANAGER_OVERRIDE);
    private static final Set<Integer> FIVE=Set.of(1,2,3,4,5);

    @Test void quorumAloneDoesNotCloseAnOverturnableMajority() {
        assertEquals(WAITING_BALLOTS,RecruitmentVoteClosure.evaluate(
            POLICY,99,FIVE,FIVE,Map.of(1,"APPROVE",2,"APPROVE")));
    }

    @Test void strictMajorityCanCloseBeforeAllVotes() {
        assertEquals(APPROVED,RecruitmentVoteClosure.evaluate(
            POLICY,99,FIVE,FIVE,Map.of(1,"APPROVE",2,"APPROVE",3,"APPROVE")));
        assertEquals(REJECTED,RecruitmentVoteClosure.evaluate(
            POLICY,99,FIVE,FIVE,Map.of(1,"REJECT",2,"REJECT",3,"REJECT")));
    }

    @Test void noClosureWithoutPersistedElectorateOrValidIdentities() {
        assertEquals(WAITING_ELECTORATE,RecruitmentVoteClosure.evaluate(
            POLICY,99,null,FIVE,Map.of()));
        assertEquals(INVALID_CONTEXT,RecruitmentVoteClosure.evaluate(
            POLICY,1,FIVE,FIVE,Map.of()));
        assertEquals(INVALID_CONTEXT,RecruitmentVoteClosure.evaluate(
            POLICY,99,FIVE,Set.of(1,2,6),Map.of(6,"APPROVE")));
        assertEquals(INVALID_CONTEXT,RecruitmentVoteClosure.evaluate(
            POLICY,99,FIVE,Set.of(1,2),Map.of(3,"APPROVE")));
        assertEquals(INVALID_CONTEXT,RecruitmentVoteClosure.evaluate(
            POLICY,99,FIVE,FIVE,Map.of(1,"UNKNOWN")));
        assertEquals(INVALID_CONTEXT,RecruitmentVoteClosure.evaluate(
            POLICY,99,Set.of(1),Set.of(1),Map.of()));
    }

    @Test void thresholdsAreIndependentAndMandatory() {
        assertEquals(WAITING_ASSESSMENTS,RecruitmentVoteClosure.evaluate(
            POLICY,99,FIVE,Set.of(1),Map.of(1,"APPROVE")));
        assertEquals(WAITING_QUORUM,RecruitmentVoteClosure.evaluate(
            POLICY,99,FIVE,FIVE,Map.of(1,"APPROVE")));
    }

    @Test void tieRequiresAllBallotsAndRespectsPolicy() {
        var four=Set.of(1,2,3,4);
        var tied=Map.of(1,"APPROVE",2,"REJECT",3,"APPROVE",4,"REJECT");
        assertEquals(MANAGER_REQUIRED,RecruitmentVoteClosure.evaluate(POLICY,99,four,four,tied));
        assertEquals(WAITING_BALLOTS,RecruitmentVoteClosure.evaluate(POLICY,99,FIVE,FIVE,tied));
        var reject=new RecruitmentDecisionPolicy(POLICY.reviewMode(),POLICY.decisionMode(),
            2,2,RecruitmentDecisionPolicy.TiePolicy.REJECT_ON_TIE);
        assertEquals(TIE_REJECTED,RecruitmentVoteClosure.evaluate(reject,99,four,four,tied));
        assertEquals(WAITING_BALLOTS,RecruitmentVoteClosure.evaluate(reject,99,four,four,
            Map.of(1,"REJECT",2,"REJECT")));
    }

    @Test void everyEarlyDecisionSurvivesEveryPossibleCompletion() {
        for (int total=2;total<=20;total++) {
            Set<Integer> eligible=new HashSet<>();
            for (int i=1;i<=total;i++) eligible.add(i);
            for (int yes=0;yes<=total;yes++) {
                for (int no=0;no<=total-yes;no++) {
                    Map<Integer,String> votes=new HashMap<>();
                    for (int i=1;i<=yes;i++) votes.put(i,"APPROVE");
                    for (int i=yes+1;i<=yes+no;i++) votes.put(i,"REJECT");
                    var result=RecruitmentVoteClosure.evaluate(POLICY,99,eligible,eligible,votes);
                    int remaining=total-yes-no;
                    if (yes+no<2) {
                        assertEquals(WAITING_QUORUM,result);
                        continue;
                    }
                    if (result==APPROVED || result==REJECTED) {
                        for (int futureYes=0;futureYes<=remaining;futureYes++) {
                            int margin=yes+futureYes-(no+remaining-futureYes);
                            assertTrue(result==APPROVED?margin>0:margin<0);
                        }
                    } else if (remaining>0) {
                        assertEquals(WAITING_BALLOTS,result);
                        assertTrue(yes-no<=remaining && no-yes<=remaining);
                    } else {
                        assertEquals(0,yes-no);
                        assertEquals(MANAGER_REQUIRED,result);
                    }
                }
            }
        }
    }
}
