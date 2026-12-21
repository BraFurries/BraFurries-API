package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;

import com.Brafurries.API.user.recruitment.RecruitmentAutomaticDecision.Signal;
import com.Brafurries.API.user.recruitment.RecruitmentDecisionPolicy.DecisionMode;
import com.Brafurries.API.user.recruitment.RecruitmentDecisionPolicy.ReviewMode;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecruitmentAutomaticDecisionTest {
    static BigDecimal n(String v) { return new BigDecimal(v); }
    static Signal verdict(String v) { return new Signal(null,v); }
    static Signal score(String v) { return new Signal(n(v),null); }

    static RecruitmentDecisionPolicy verdicts(ReviewMode mode,int assessments) {
        return new RecruitmentDecisionPolicy(mode,DecisionMode.MANUAL,assessments,null,null,
            true,null,null);
    }
    static RecruitmentDecisionPolicy scores(int assessments,String reject,String approve) {
        return new RecruitmentDecisionPolicy(
            assessments==1 ? ReviewMode.INDIVIDUAL : ReviewMode.COLLECTIVE,
            DecisionMode.MANUAL,assessments,null,null,true,n(reject),n(approve));
    }

    @Test void nonAutomaticPolicyNeverDecides() {
        var manual=new RecruitmentDecisionPolicy(ReviewMode.INDIVIDUAL,DecisionMode.MANUAL,1);
        assertNull(RecruitmentAutomaticDecision.evaluate(manual,List.of(verdict("APPROVE"))));
    }

    @Test void singleReviewerVerdictIsFinal() {
        var policy=verdicts(ReviewMode.INDIVIDUAL,1);
        var approve=RecruitmentAutomaticDecision.evaluate(policy,List.of(verdict("APPROVE")));
        assertEquals("APPROVE",approve.outcome());
        assertEquals("REVIEWER_VERDICT",approve.source());
        var reject=RecruitmentAutomaticDecision.evaluate(policy,List.of(verdict("REJECT")));
        assertEquals("REJECT",reject.outcome());
        assertTrue(reject.reason().length()>=10);
    }

    @Test void quorumClosesWhenMajorityIsGuaranteed() {
        var policy=verdicts(ReviewMode.COLLECTIVE,3);
        assertNull(RecruitmentAutomaticDecision.evaluate(policy,List.of(verdict("APPROVE"))));
        var done=RecruitmentAutomaticDecision.evaluate(policy,
            List.of(verdict("APPROVE"),verdict("APPROVE")));
        assertEquals("APPROVE",done.outcome());
        assertEquals("REVIEWER_QUORUM",done.source());
        assertEquals("REJECT",RecruitmentAutomaticDecision.evaluate(policy,
            List.of(verdict("REJECT"),verdict("APPROVE"),verdict("REJECT"))).outcome());
    }

    @Test void tieWaitsForDecider() {
        var policy=verdicts(ReviewMode.COLLECTIVE,2);
        assertNull(RecruitmentAutomaticDecision.evaluate(policy,
            List.of(verdict("APPROVE"),verdict("REJECT"))));
        assertNull(RecruitmentAutomaticDecision.evaluate(policy,List.of(verdict("APPROVE"))));
    }

    @Test void assessmentsWithoutVerdictDoNotCountAsVotes() {
        var policy=verdicts(ReviewMode.COLLECTIVE,3);
        assertNull(RecruitmentAutomaticDecision.evaluate(policy,
            List.of(verdict("APPROVE"),verdict(null),verdict(null))));
    }

    @Test void rigidCutOffApprovesAtOrAboveAndRejectsBelow() {
        var policy=scores(1,"70","70");
        assertEquals("APPROVE",RecruitmentAutomaticDecision.evaluate(policy,List.of(score("70"))).outcome());
        var reject=RecruitmentAutomaticDecision.evaluate(policy,List.of(score("69.99")));
        assertEquals("REJECT",reject.outcome());
        assertEquals("SCORE_THRESHOLD",reject.source());
    }

    @Test void intervalsLeaveTheMiddleToADecider() {
        var policy=scores(1,"50","80");
        assertEquals("REJECT",RecruitmentAutomaticDecision.evaluate(policy,List.of(score("49.99"))).outcome());
        assertNull(RecruitmentAutomaticDecision.evaluate(policy,List.of(score("50"))));
        assertNull(RecruitmentAutomaticDecision.evaluate(policy,List.of(score("79.99"))));
        assertEquals("APPROVE",RecruitmentAutomaticDecision.evaluate(policy,List.of(score("80"))).outcome());
    }

    @Test void meanOfScoresWaitsForAllRequiredReviewers() {
        var policy=scores(2,"60","60");
        assertNull(RecruitmentAutomaticDecision.evaluate(policy,List.of(score("90"))));
        assertNull(RecruitmentAutomaticDecision.evaluate(policy,List.of(score("90"),verdict("APPROVE"))));
        var result=RecruitmentAutomaticDecision.evaluate(policy,List.of(score("90"),score("40")));
        assertEquals("APPROVE",result.outcome());
        assertTrue(result.reason().contains("65,00"));
        assertEquals("REJECT",RecruitmentAutomaticDecision.evaluate(policy,
            List.of(score("50"),score("60.01"))).outcome());
    }

    @Test void examBandsUseExactComparison() {
        // 69.99996% must not round up to the 70% cut-off.
        assertEquals("REJECT",RecruitmentAutomaticDecision.evaluateExam(6999996,10000000,n("70"),null).outcome());
        assertEquals("APPROVE",RecruitmentAutomaticDecision.evaluateExam(7,10,n("70"),null).outcome());
        assertNull(RecruitmentAutomaticDecision.evaluateExam(8,10,n("70"),n("90")));
        assertEquals("APPROVE",RecruitmentAutomaticDecision.evaluateExam(9,10,n("70"),n("90")).outcome());
        assertEquals("REJECT",RecruitmentAutomaticDecision.evaluateExam(6,10,n("70"),n("90")).outcome());
    }

    @Test void legacyJsonStaysManualAndNewFieldsRoundTrip() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var legacy=RecruitmentDecisionPolicy.parse(mapper,
            "{\"reviewMode\":\"INDIVIDUAL\",\"decisionMode\":\"MANUAL\",\"minimumAssessments\":1}");
        assertFalse(legacy.runsAutomatically());
        assertFalse(legacy.scoreBased());
        var stored=mapper.writeValueAsString(scores(2,"50","80"));
        var back=RecruitmentDecisionPolicy.parse(mapper,stored);
        assertTrue(back.runsAutomatically());
        assertTrue(back.scoreBased());
        assertEquals(0,n("80").compareTo(back.scoreApproveFrom()));
    }

    @Test void policyValidationRulesForAutomaticFields() {
        assertNotNull(RecruitmentDecisionPolicy.validate(scores(1,"50","80")));
        assertNotNull(RecruitmentDecisionPolicy.validate(verdicts(ReviewMode.COLLECTIVE,3)));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->RecruitmentDecisionPolicy.validate(scores(1,"80","50")));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->RecruitmentDecisionPolicy.validate(scores(1,"50","100.5")));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->RecruitmentDecisionPolicy.validate(new RecruitmentDecisionPolicy(
                ReviewMode.INDIVIDUAL,DecisionMode.MANUAL,1,null,null,false,n("50"),n("80"))));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->RecruitmentDecisionPolicy.validate(new RecruitmentDecisionPolicy(
                ReviewMode.COLLECTIVE,DecisionMode.AUTOMATIC_VOTE,2,2,
                RecruitmentDecisionPolicy.TiePolicy.MANAGER_OVERRIDE,true,null,null)));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->RecruitmentDecisionPolicy.validate(new RecruitmentDecisionPolicy(
                ReviewMode.INDIVIDUAL,DecisionMode.MANUAL,1,null,null,true,n("50"),null)));
    }
}
