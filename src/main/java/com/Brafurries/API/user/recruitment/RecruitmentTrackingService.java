package com.Brafurries.API.user.recruitment;

import static com.Brafurries.API.user.recruitment.RecruitmentTrackingDtos.*;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.ArrayList;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V1 read-only triage. No decisions, notes, scores or result publication.
 * Do not infer candidate-visible status from internal application/stage state.
 */
@Service
public class RecruitmentTrackingService {
    private final RecruitmentFeatureGate gate;
    private final CommunityAuthorizationService authorization;
    private final RecruitmentTrackingRepository repository;
    private final ObjectMapper json;
    private final CommunityAuditLogRepository audits;
    private final RecruitmentCandidateAttemptRepository attempts;
    private final RecruitmentObjectiveGradeRepository grades;

    public RecruitmentTrackingService(
        RecruitmentFeatureGate gate,
        CommunityAuthorizationService authorization,
        RecruitmentTrackingRepository repository,
        ObjectMapper json,
        CommunityAuditLogRepository audits,
        RecruitmentCandidateAttemptRepository attempts,
        RecruitmentObjectiveGradeRepository grades
    ) {
        this.gate = gate;
        this.authorization = authorization;
        this.repository = repository;
        this.json = json;
        this.audits = audits;
        this.grades = grades;
        this.attempts = attempts;
    }

    @Transactional(readOnly = true)
    public List<OwnApplication> own(
        Authentication auth, Integer communityId, Long beforeId
    ) {
        var actor = candidate(auth, communityId);
        return repository.own(communityId, actor.user().getId(), cursor(beforeId));
    }

    @Transactional(readOnly = true)
    public OwnApplication ownDetail(
        Authentication auth, Integer communityId, Long applicationId
    ) {
        var actor = candidate(auth, communityId);
        var application = repository.ownById(
            communityId, actor.user().getId(), applicationId
        );
        if (application == null) throw missing();
        return application;
    }

    @Transactional(readOnly = true)
    public List<ReviewProcess> reviewProcesses(Authentication auth, Integer communityId) {
        var reviewer = reviewer(auth, communityId);
        return repository.reviewProcesses(communityId, reviewer.user().getId());
    }

    @Transactional(readOnly = true)
    public List<ReviewQueueItem> queue(
        Authentication auth, Integer communityId, Long processId, Long beforeId
    ) {
        var reviewer = reviewer(auth, communityId);
        if (processId == null || processId <= 0) throw invalid("Processo inválido");
        return repository.queue(
            communityId, processId, reviewer.user().getId(), cursor(beforeId)
        );
    }

    @Transactional
    public ReviewApplication reviewDetail(
        Authentication auth, Integer communityId, Long applicationId
    ) {
        var reviewer = reviewer(auth, communityId);
        if (applicationId == null || applicationId <= 0) throw invalid("Candidatura inválida");
        var item = repository.reviewById(communityId, applicationId);
        if (item == null) throw missing();
        // Do not allow staff to review their own submissions through privileged
        // endpoints even when they have a direct or role-based grant.
        if (item.candidateUserId().equals(reviewer.user().getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Não é possível revisar a própria candidatura");
        }
        // A global reviewer grant alone must not reveal candidate answers.
        if (!repository.canReview(communityId, applicationId, reviewer.user().getId())) throw missing();
        var raw = repository.candidateAnswers(communityId, applicationId, reviewer.user().getId());
        JsonNode answers = null;
        if (raw != null) {
            try {
                answers = json.readTree(raw.json());
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Respostas persistidas inválidas", exception);
            }
            if (answers == null || !answers.isObject()) {
                throw new IllegalStateException("Respostas persistidas não são um objeto");
            }
        }
        var result = new ReviewApplication(
            item, repository.reviewStages(communityId, applicationId, reviewer.user().getId()),
            raw == null ? null : raw.stageId(), answers,
            raw == null ? List.of() : answerQuestions(json,raw.candidateFormJson()),
            markClosedExams(communityId, item,
                repository.stageProgress(communityId, applicationId, reviewer.user().getId()))
        );
        var log = new CommunityAuditLog();
        log.setCommunity(reviewer.community());
        log.setActorUser(reviewer.user());
        log.setAction("RECRUITMENT_APPLICATION_VIEWED");
        log.setTargetType("RECRUITMENT_APPLICATION");
        log.setTargetId(applicationId.toString());
        audits.save(log);
        return result;
    }

    private static final java.util.Set<String> CLOSED = java.util.Set.of("COMPLETED","AWAITING_PUBLICATION");

    /**
     * Read-only history of closed stages for the reviewer. Anti-bias rules: only closed stages,
     * nothing while the viewer owes their own assessment, anonymous evaluators, no decision
     * reason or decider, and never exam answers.
     */
    @Transactional
    public List<HistoryStage> history(Authentication auth, Integer communityId, Long applicationId) {
        var reviewer = reviewer(auth, communityId);
        if (applicationId == null || applicationId <= 0) throw invalid("Candidatura inválida");
        var item = repository.reviewById(communityId, applicationId);
        if (item == null) throw missing();
        if (item.candidateUserId().equals(reviewer.user().getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Não é possível revisar a própria candidatura");
        }
        if (!repository.canReview(communityId, applicationId, reviewer.user().getId())) throw missing();
        var result = new ArrayList<HistoryStage>();
        for (var stage : repository.historyStages(communityId, applicationId, reviewer.user().getId())) {
            if ("APPLICATION".equals(stage.stageType())) continue; // already shown as candidate answers
            if (stage.status() == null) continue; // not reached
            String content;
            List<HistoryAssessment> assessments = List.of();
            List<AnswerQuestion> questions = List.of();
            HistoryExamResult examResult = null;
            if (!CLOSED.contains(stage.status())) {
                content = "NOT_CLOSED";
            } else if ("AUTO_EVALUATION".equals(stage.stageType())) {
                // Objective score only; the questions and answers stay out of the staff view.
                content = "EXAM_RESULT";
                examResult = examResult(communityId, item.processVersionId(), applicationId, stage.stageId());
            } else if (stage.ownPending()) {
                content = "WITHHELD_OWN_PENDING";
            } else {
                content = "ASSESSMENTS";
                var rows = repository.closedAssessments(communityId, applicationId,
                    item.processVersionId(), stage.stageId());
                var numbered = new ArrayList<HistoryAssessment>();
                for (int i = 0; i < rows.size(); i++) {
                    var row = rows.get(i);
                    numbered.add(new HistoryAssessment(i + 1, row.score(), row.opinion(),
                        parseNode(row.staffAnswersJson()), row.submittedAt(), row.verdict()));
                }
                assessments = List.copyOf(numbered);
                if (!assessments.isEmpty()) questions = answerQuestions(json, stage.staffFormJson());
            }
            result.add(new HistoryStage(stage.stageId(), stage.position(), stage.publicName(),
                stage.stageType(), stage.status(), content, assessments, questions, examResult));
        }
        var log = new CommunityAuditLog();
        log.setCommunity(reviewer.community());
        log.setActorUser(reviewer.user());
        log.setAction("RECRUITMENT_APPLICATION_HISTORY_VIEWED");
        log.setTargetType("RECRUITMENT_APPLICATION");
        log.setTargetId(applicationId.toString());
        audits.save(log);
        return List.copyOf(result);
    }

    private HistoryExamResult examResult(
        Integer communityId, long versionId, Long applicationId, Long stageId
    ) {
        var policy = grades.policy(communityId, versionId, stageId);
        if (policy == null) return null;
        var selected = RecruitmentObjectiveGradeSelector.select(
            grades.grades(communityId, applicationId, stageId), policy.resultStrategy());
        if (selected == null) return null;
        return new HistoryExamResult(selected.earnedPoints(), selected.possiblePoints(),
            selected.correctQuestions(), selected.totalQuestions(), selected.passed());
    }

    private JsonNode parseNode(String source) {
        if (source == null) return null;
        try { return json.readTree(source); }
        catch (JsonProcessingException exception) { return null; }
    }

    /**
     * The stored stage stays AWAITING_CANDIDATE until a finalization, so flag the
     * exams where the candidate has nothing left to do.
     */
    private List<StageProgress> markClosedExams(
        Integer communityId, ReviewQueueItem item, List<StageProgress> progress
    ) {
        return progress.stream().map(stage -> {
            if (!"AWAITING_CANDIDATE".equals(stage.internalStatus())) return stage;
            var policy = attempts.policy(communityId, item.processVersionId(), stage.stageId());
            if (policy == null) return stage;
            var window = RecruitmentExamWindow.inspect(policy,
                attempts.attempts(communityId, item.id(), stage.stageId()), attempts.dbNow());
            if (window.integrityBlocked()
                || window.closure(window.submittedCount()) != RecruitmentExamWindow.Closure.READY)
                return stage;
            return new StageProgress(stage.stageId(), stage.position(), stage.publicName(),
                stage.internalStatus(), true);
        }).toList();
    }

    // A legacy missing or malformed definition must not make the stored answers unreadable.
    static List<AnswerQuestion> answerQuestions(ObjectMapper json,String definition) {
        if (definition == null) return List.of();
        try {
            var form = json.readTree(definition);
            if (form == null || !form.path("questions").isArray()) return List.of();
            List<AnswerQuestion> questions = new ArrayList<>();
            for (var question : form.path("questions")) {
                if (!question.path("id").isTextual() || !question.path("label").isTextual()) continue;
                List<AnswerOption> options = new ArrayList<>();
                for (var option : question.path("options")) {
                    if (option.path("id").isTextual() && option.path("label").isTextual()) {
                        options.add(new AnswerOption(option.path("id").asText(), option.path("label").asText()));
                    }
                }
                questions.add(new AnswerQuestion(question.path("id").asText(), question.path("label").asText(),
                    question.path("type").asText(), List.copyOf(options)));
            }
            return List.copyOf(questions);
        } catch (JsonProcessingException invalidLegacyForm) {
            return List.of();
        }
    }

    private CommunityAuthorizationService.CommunityAccessContext candidate(
        Authentication auth, Integer communityId
    ) {
        gate.requireEnabledFor(communityId);
        var context = authorization.resolve(auth, communityId);
        if (!context.activeMember()) throw missing();
        return context;
    }

    private CommunityAuthorizationService.CommunityAccessContext reviewer(
        Authentication auth, Integer communityId
    ) {
        gate.requireEnabledFor(communityId);
        var reviewer = authorization.requireCapability(
            auth, communityId, CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS
        );
        // Owners and Community admins can possess global capabilities without
        // an active membership. Private applicant data still requires membership.
        if (!reviewer.activeMember()) throw missing();
        return reviewer;
    }

    private Long cursor(Long value) {
        if (value != null && value <= 0) throw invalid("Cursor inválido");
        return value;
    }

    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Candidatura indisponível");
    }

    private ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
