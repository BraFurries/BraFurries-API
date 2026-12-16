package com.Brafurries.API.user.recruitment;

import java.util.Map;
import java.util.Set;

/**
 * Pure closure rule for a future persisted, immutable electorate per application stage.
 * A live reviewer assignment list is NOT an electorate snapshot. No caller should
 * enable automatic progression until the snapshot is stored and enforced at vote time.
 */
final class RecruitmentVoteClosure {
    private RecruitmentVoteClosure() {}

    enum State {
        WAITING_ELECTORATE, INVALID_CONTEXT, WAITING_ASSESSMENTS, WAITING_QUORUM,
        WAITING_BALLOTS, MANAGER_REQUIRED, APPROVED, REJECTED, TIE_REJECTED
    }

    /**
     * All identities must come from the same tenant/application/stage under its lock.
     * Ballots are immutable and keyed by voter. An unknown voter or unassessed voter
     * invalidates automatic closure instead of silently discarding historical votes.
     */
    static State evaluate(RecruitmentDecisionPolicy policy, int candidateId,
        Set<Integer> electorate, Set<Integer> assessed, Map<Integer,String> ballots) {
        if (policy == null ||
            policy.reviewMode() != RecruitmentDecisionPolicy.ReviewMode.COLLECTIVE ||
            policy.decisionMode() != RecruitmentDecisionPolicy.DecisionMode.AUTOMATIC_VOTE ||
            policy.minimumAssessments() == null || policy.minimumAssessments() < 2 ||
            policy.minimumAssessments() > 20 ||
            policy.minimumVotes() == null || policy.minimumVotes() < 2 ||
            policy.minimumVotes() > 20 || policy.tiePolicy() == null)
            return State.INVALID_CONTEXT;
        if (electorate == null || electorate.isEmpty()) return State.WAITING_ELECTORATE;
        if (candidateId <= 0 || electorate.contains(candidateId) ||
            electorate.stream().anyMatch(id -> id == null || id <= 0) ||
            assessed == null || ballots == null ||
            assessed.stream().anyMatch(id -> id == null || id <= 0) ||
            ballots.keySet().stream().anyMatch(id -> id == null || id <= 0) ||
            !electorate.containsAll(assessed) || !assessed.containsAll(ballots.keySet()) ||
            electorate.size() < Math.max(policy.minimumAssessments(),policy.minimumVotes()))
            return State.INVALID_CONTEXT;
        int approves=0,rejects=0;
        for (String choice : ballots.values()) {
            if ("APPROVE".equals(choice)) approves++;
            else if ("REJECT".equals(choice)) rejects++;
            else return State.INVALID_CONTEXT;
        }
        if (assessed.size() < policy.minimumAssessments()) return State.WAITING_ASSESSMENTS;
        if (ballots.size() < policy.minimumVotes()) return State.WAITING_QUORUM;
        int remaining=electorate.size()-ballots.size();
        // Strict lead must survive every possible allocation of uncast ballots.
        // Do not close on a prospective tie: provenance and manager policy matter.
        if (approves-rejects > remaining) return State.APPROVED;
        if (rejects-approves > remaining) return State.REJECTED;
        if (remaining != 0) return State.WAITING_BALLOTS;
        return policy.tiePolicy() == RecruitmentDecisionPolicy.TiePolicy.REJECT_ON_TIE
            ? State.TIE_REJECTED : State.MANAGER_REQUIRED;
    }
}
