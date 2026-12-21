package com.Brafurries.API.user.recruitment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Pure rules for automatic stage decisions. No I/O: callers pass what the reviewers
 * submitted and persist the verdict. A null result means a person must decide.
 */
final class RecruitmentAutomaticDecision {
    private RecruitmentAutomaticDecision() {}

    record Signal(BigDecimal score,String verdict) {}
    record Result(String outcome,String source,String reason) {}

    /** Reviewer input to consider for a stage governed by {@code policy}. */
    static Result evaluate(RecruitmentDecisionPolicy policy,List<Signal> signals) {
        if (policy==null || !policy.runsAutomatically() ||
            policy.decisionMode()==RecruitmentDecisionPolicy.DecisionMode.AUTOMATIC_VOTE ||
            signals==null) return null;
        int required=policy.minimumAssessments();
        if (policy.scoreBased()) return byScore(policy,signals,required);
        return byVerdict(signals,required,policy.reviewMode());
    }

    /** Mean of the scores once the required number of scored assessments exists. */
    private static Result byScore(RecruitmentDecisionPolicy policy,List<Signal> signals,int required) {
        var scores=signals.stream().map(Signal::score).filter(s->s!=null).toList();
        if (scores.size()<required) return null;
        var sum=scores.stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        var mean=sum.divide(BigDecimal.valueOf(scores.size()),2,RoundingMode.HALF_UP);
        String shown=format(mean);
        String basis=scores.size()==1 ? "Nota do avaliador "+shown
            : "Média das notas "+shown+" ("+scores.size()+" pareceres)";
        if (mean.compareTo(policy.scoreApproveFrom())>=0)
            return new Result("APPROVE","SCORE_THRESHOLD",
                basis+" na faixa de aprovação (a partir de "+format(policy.scoreApproveFrom())+")");
        if (mean.compareTo(policy.scoreRejectBelow())<0)
            return new Result("REJECT","SCORE_THRESHOLD",
                basis+" abaixo da nota de corte "+format(policy.scoreRejectBelow()));
        return null; // intermediate band: a decider chooses
    }

    /**
     * Strict majority of the expected reviewers. Closes as soon as the result cannot change,
     * even before every reviewer has answered; a tie waits for a decider.
     */
    private static Result byVerdict(List<Signal> signals,int required,
        RecruitmentDecisionPolicy.ReviewMode mode) {
        long approve=signals.stream().filter(s->"APPROVE".equals(s.verdict())).count();
        long reject=signals.stream().filter(s->"REJECT".equals(s.verdict())).count();
        long total=Math.max(required,signals.size());
        boolean single=mode==RecruitmentDecisionPolicy.ReviewMode.INDIVIDUAL;
        if (approve*2>total)
            return new Result("APPROVE",single?"REVIEWER_VERDICT":"REVIEWER_QUORUM",
                single ? "Avaliador aprovou a etapa"
                    : "Quórum de avaliadores: "+approve+" aprovações e "+reject
                        +" reprovações de "+total+" esperados");
        if (reject*2>total)
            return new Result("REJECT",single?"REVIEWER_VERDICT":"REVIEWER_QUORUM",
                single ? "Avaliador reprovou a etapa"
                    : "Quórum de avaliadores: "+approve+" aprovações e "+reject
                        +" reprovações de "+total+" esperados");
        return null;
    }

    /**
     * Exam band decision for the selected attempt; null = decider required. Comparisons are
     * exact (earned*100 against threshold*possible), never through a rounded percentage.
     */
    static Result evaluateExam(int earned,int possible,BigDecimal cutOff,BigDecimal approveFrom) {
        if (possible<=0 || cutOff==null) return null;
        var scaled=BigDecimal.valueOf(earned).multiply(BigDecimal.valueOf(100));
        String shown=format(scaled.divide(BigDecimal.valueOf(possible),2,RoundingMode.HALF_UP));
        if (scaled.compareTo(cutOff.multiply(BigDecimal.valueOf(possible)))<0)
            return new Result("REJECT","OBJECTIVE_GRADE",
                "Nota objetiva "+shown+"% abaixo da nota de corte "+format(cutOff)+"%");
        BigDecimal approve=approveFrom==null ? cutOff : approveFrom;
        if (scaled.compareTo(approve.multiply(BigDecimal.valueOf(possible)))>=0)
            return new Result("APPROVE","OBJECTIVE_GRADE",
                "Nota objetiva "+shown+"% na faixa de aprovação (a partir de "+format(approve)+"%)");
        return null;
    }

    private static String format(BigDecimal value) {
        return value.setScale(2,RoundingMode.HALF_UP).toPlainString().replace('.',',');
    }
}
