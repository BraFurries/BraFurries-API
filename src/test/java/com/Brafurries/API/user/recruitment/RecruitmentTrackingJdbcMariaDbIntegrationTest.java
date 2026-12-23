package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@EnabledIfEnvironmentVariable(named = "BRF_RECRUITMENT_JDBC_INTEGRATION", matches = "true")
@Testcontainers
@DataJpaTest
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.open-in-view=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
    RecruitmentDraftRepository.class,
    RecruitmentCandidateRepository.class,
    RecruitmentPublicationRepository.class,
    RecruitmentTrackingRepository.class
})
class RecruitmentTrackingJdbcMariaDbIntegrationTest {
    @Container @ServiceConnection
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_tracking_disposable")
        .withUsername("brf_tracking_synthetic")
        .withPassword("brf_tracking_synthetic_only")
        .withInitScript("recruitment_schema.sql");

    @Autowired JdbcTemplate jdbc;
    @Autowired RecruitmentDraftRepository drafts;
    @Autowired RecruitmentCandidateRepository candidates;
    @Autowired RecruitmentPublicationRepository publication;
    @Autowired RecruitmentTrackingRepository tracking;

    @BeforeEach void seed() {
        jdbc.update(
            "INSERT INTO users (id,username) VALUES (981001,'applicant'),(981002,'reviewer')"
        );
        jdbc.update(
            "INSERT INTO communities (id,name,owner_user_id) VALUES "
                + "(981001,'Tenant A',981002),(981002,'Tenant B',981002)"
        );
        jdbc.update(
            "INSERT INTO user_community_status (community_id,user_id,member_since,is_present,banned) "
                + "VALUES (981001,981001,UTC_TIMESTAMP(),1,0),"
                + "(981001,981002,UTC_TIMESTAMP(),1,0)"
        );
    }

    private long submitOne() {
        long process = drafts.create(981001,981002,"Selection",null);
        var stage = drafts.appendDraftStage(
            981001,process,"Application","Application",
            RecruitmentDraftDtos.StageType.APPLICATION,0L
        );
        long version = publication.drafts(981001,process).get(0).id();
        assertTrue(publication.publish(981001,process,version,1L));
        assertTrue(candidates.openEnrollment(
            981001,process,LocalDateTime.now(ZoneOffset.UTC).plusDays(2),2L
        ));
        return candidates.submit(
            981001,process,version,981001,stage.id(),
            candidates.stageIds(981001,process,version),
            "{\"why\":\"Quero contribuir\"}","a".repeat(64)
        ).applicationId();
    }

    private void assignReviewer(long applicationId) {
        var instance = jdbc.queryForMap(
            "SELECT process_version_id,stage_id FROM recruitment_application_stages "
                + "WHERE community_id=? AND application_id=?",
            981001, applicationId
        );
        jdbc.update(
            "INSERT INTO recruitment_stage_reviewers "
                + "(community_id,process_version_id,stage_id,user_id,created_by_user_id) "
                + "VALUES (?,?,?,?,?)",
            981001, ((Number) instance.get("process_version_id")).longValue(),
            ((Number) instance.get("stage_id")).longValue(), 981002, 981002
        );
    }

    @Test void ownReceiptsNeverExposeInternalStageOrApplicationStatus() {
        long applicationId = submitOne();
        jdbc.update(
            "UPDATE recruitment_applications SET status='AWAITING_PUBLICATION' "
                + "WHERE community_id=981001 AND id=?",applicationId
        );
        var mine = tracking.own(981001,981001,null);
        assertEquals(1,mine.size());
        assertEquals(applicationId,mine.get(0).id());
        assertEquals("RECEIVED",mine.get(0).publicStatus());
        assertNotNull(mine.get(0).submittedAt());
        assertEquals("RECEIVED",tracking.ownById(981001,981001,applicationId).publicStatus());

        jdbc.update("UPDATE recruitment_applications SET status='REJECTED' "
            + "WHERE community_id=981001 AND id=?",applicationId);
        assertEquals("REJECTED",tracking.ownById(981001,981001,applicationId).publicStatus());
        jdbc.update("UPDATE recruitment_applications SET status='APPROVED' "
            + "WHERE community_id=981001 AND id=?",applicationId);
        assertEquals("APPROVED",tracking.own(981001,981001,null).get(0).publicStatus());

        assertNull(tracking.ownById(981001,981002,applicationId));
        assertNull(tracking.ownById(981002,981001,applicationId));
        assertEquals(0,tracking.own(981002,981001,null).size());
    }

    private List<String> stageStatuses(long applicationId) {
        var listed = tracking.own(981001,981001,null).get(0).stages();
        assertEquals(listed,tracking.ownById(981001,981001,applicationId).stages());
        return listed.stream().map(RecruitmentTrackingDtos.OwnStage::status).toList();
    }

    private void application(long id,String status) {
        jdbc.update("UPDATE recruitment_applications SET status=? WHERE community_id=981001 AND id=?",status,id);
    }

    private void stage(long id,int position,String assignments) {
        jdbc.update("UPDATE recruitment_application_stages ras JOIN recruitment_stages s ON s.id=ras.stage_id "
            + "SET " + assignments + " WHERE ras.community_id=981001 AND ras.application_id=? AND s.position=?",id,position);
    }

    private void decide(long id,int position,String outcome) {
        jdbc.update("INSERT INTO recruitment_stage_decisions "
            + "(community_id,application_id,stage_id,decided_by_user_id,outcome,reason) "
            + "SELECT ras.community_id,ras.application_id,ras.stage_id,981002,?,'Motivo interno sigiloso' "
            + "FROM recruitment_application_stages ras JOIN recruitment_stages s ON s.id=ras.stage_id "
            + "WHERE ras.community_id=981001 AND ras.application_id=? AND s.position=?",outcome,id,position);
        stage(id,position,"ras.status='COMPLETED',ras.completed_at=UTC_TIMESTAMP(6)");
    }

    @Test void candidateSeesStagesButNeverADecisionBeforePublication() {
        long process = drafts.create(981001,981002,"Selection",null);
        var first = drafts.appendDraftStage(981001,process,"Interno","Inscrição",
            RecruitmentDraftDtos.StageType.APPLICATION,0L);
        drafts.appendDraftStage(981001,process,"Interno","Prova",RecruitmentDraftDtos.StageType.AUTO_EVALUATION,1L);
        drafts.appendDraftStage(981001,process,"Interno","Entrevista",RecruitmentDraftDtos.StageType.INTERVIEW,2L);
        long version = publication.drafts(981001,process).get(0).id();
        assertTrue(publication.publish(981001,process,version,3L));
        long id = candidates.submit(981001,process,version,981001,first.id(),
            candidates.stageIds(981001,process,version),"{}","a".repeat(64)).applicationId();

        assertEquals(List.of("IN_REVIEW","UPCOMING","UPCOMING"),stageStatuses(id));
        assertEquals(List.of("Inscrição","Prova","Entrevista"),tracking.ownById(981001,981001,id).stages()
            .stream().map(RecruitmentTrackingDtos.OwnStage::publicName).toList());

        decide(id,1,"APPROVE");
        stage(id,2,"ras.status='AWAITING_CANDIDATE',ras.entered_at=UTC_TIMESTAMP(6)");
        assertEquals(List.of("APPROVED","IN_PROGRESS","UPCOMING"),stageStatuses(id));

        // Rejected but not published: identical to a review, without even a completion date.
        decide(id,2,"REJECT");
        stage(id,3,"ras.status='BLOCKED'");
        application(id,"AWAITING_PUBLICATION");
        var hidden = tracking.ownById(981001,981001,id);
        assertEquals("RECEIVED",hidden.publicStatus());
        assertEquals(List.of("APPROVED","IN_REVIEW","UPCOMING"),stageStatuses(id));
        assertNull(hidden.stages().get(1).completedAt());
        assertNull(hidden.resultPublishedAt());

        jdbc.update("UPDATE recruitment_applications SET status='REJECTED',resolved_at=UTC_TIMESTAMP(6) WHERE id=?",id);
        var shown = tracking.ownById(981001,981001,id);
        assertEquals(List.of("APPROVED","REJECTED","NOT_REACHED"),stageStatuses(id));
        assertNotNull(shown.stages().get(1).completedAt());
        assertNotNull(shown.resultPublishedAt());
        assertFalse(shown.toString().contains("sigiloso"));
    }

    @Test void finalApprovalAlsoWaitsForPublication() {
        long id = submitOne();
        decide(id,1,"APPROVE");
        application(id,"AWAITING_PUBLICATION");
        assertEquals(List.of("IN_REVIEW"),stageStatuses(id));
        application(id,"APPROVED");
        assertEquals(List.of("APPROVED"),stageStatuses(id));
    }

    @Test void reviewerCanSeeAnswersAndStagesOnlyInOwnCommunity() {
        long applicationId = submitOne();
        long processId = tracking.reviewById(981001,applicationId).processId();

        assertEquals(0,tracking.reviewProcesses(981001,981002).size());
        assertFalse(tracking.canReview(981001,applicationId,981002));
        assignReviewer(applicationId);
        assertTrue(tracking.canReview(981001,applicationId,981002));
        assertEquals(1,tracking.reviewProcesses(981001,981002).size());
        assertEquals(0,tracking.reviewProcesses(981001,981001).size());
        assertEquals(0,tracking.reviewProcesses(981002,981002).size());
        assertEquals(1,tracking.queue(981001,processId,981002,null).size());
        assertEquals(0,tracking.queue(981001,processId,981001,null).size());
        assertEquals(0,tracking.queue(981002,processId,981002,null).size());

        var item = tracking.reviewById(981001,applicationId);
        assertEquals(981001,item.candidateUserId());
        assertEquals("IN_PROGRESS",item.internalStatus());
        assertEquals("applicant",item.candidateName());
        assertEquals("applicant",tracking.queue(981001,processId,981002,null).get(0).candidateName());
        assertNull(tracking.reviewById(981002,applicationId));

        var stages = tracking.reviewStages(981001,applicationId,981002);
        assertEquals(1,stages.size());
        assertEquals("AWAITING_REVIEW",stages.get(0).internalStatus());
        assertEquals(0,tracking.reviewStages(981002,applicationId,981002).size());

        var answers = tracking.candidateAnswers(981001,applicationId,981002);
        assertNotNull(answers);
        assertEquals("{\"why\":\"Quero contribuir\"}",answers.json());
        assertEquals(stages.get(0).stageId(),answers.stageId());
        assertNull(tracking.candidateAnswers(981002,applicationId,981002));
    }

    @Test void futureOrBlockedStagesStayInvisibleEvenWithReviewerDesignation() {
        long applicationId = submitOne();
        long processId = tracking.reviewById(981001,applicationId).processId();
        assignReviewer(applicationId);
        jdbc.update(
            "UPDATE recruitment_application_stages SET status='PENDING' "
                + "WHERE community_id=? AND application_id=?", 981001, applicationId
        );
        assertFalse(tracking.canReview(981001, applicationId, 981002));
        assertTrue(tracking.reviewProcesses(981001,981002).isEmpty());
        assertTrue(tracking.queue(981001,processId,981002,null).isEmpty());
        assertTrue(tracking.reviewStages(981001,applicationId,981002).isEmpty());
        assertNull(tracking.candidateAnswers(981001,applicationId,981002));
        jdbc.update(
            "UPDATE recruitment_application_stages SET status='BLOCKED' "
                + "WHERE community_id=? AND application_id=?", 981001, applicationId
        );
        assertFalse(tracking.canReview(981001,applicationId,981002));
        jdbc.update(
            "UPDATE recruitment_application_stages SET status='COMPLETED' "
                + "WHERE community_id=? AND application_id=?", 981001, applicationId
        );
        assertTrue(tracking.canReview(981001,applicationId,981002));
        assertEquals(1,tracking.queue(981001,processId,981002,null).size());
    }

    @Test void progressIncludesFutureStagesButDoesNotGrantAssessmentAccess() {
        long process = drafts.create(981001,981002,"Selection",null);
        var first = drafts.appendDraftStage(981001,process,"Application","Inscrição",
            RecruitmentDraftDtos.StageType.APPLICATION,0L);
        var second = drafts.appendDraftStage(981001,process,"Interview","Entrevista",
            RecruitmentDraftDtos.StageType.INTERVIEW,1L);
        long version = publication.drafts(981001,process).get(0).id();
        jdbc.update("UPDATE recruitment_stages SET candidate_form_json=? WHERE community_id=? AND id=?",
            "{\"questions\":[{\"id\":\"why\",\"label\":\"Por quê?\",\"type\":\"SHORT_TEXT\"}]}",
            981001,first.id());
        assertTrue(publication.publish(981001,process,version,2L));
        assertTrue(candidates.openEnrollment(981001,process,LocalDateTime.now(ZoneOffset.UTC).plusDays(2),3L));
        long applicationId = candidates.submit(981001,process,version,981001,first.id(),
            candidates.stageIds(981001,process,version),"{\"why\":\"Sim\"}","a".repeat(64)).applicationId();
        assertTrue(tracking.stageProgress(981001,applicationId,981002).isEmpty());
        jdbc.update("INSERT INTO recruitment_stage_reviewers "
            + "(community_id,process_version_id,stage_id,user_id,created_by_user_id) VALUES (?,?,?,?,?)",
            981001,version,first.id(),981002,981002);
        var progress = tracking.stageProgress(981001,applicationId,981002);
        assertEquals(2,progress.size());
        assertEquals(second.id(),progress.get(1).stageId());
        assertEquals("PENDING",progress.get(1).internalStatus());
        assertEquals(1,tracking.reviewStages(981001,applicationId,981002).size());
        assertTrue(tracking.candidateAnswers(981001,applicationId,981002).candidateFormJson().contains("Por quê?"));
        assertTrue(tracking.stageProgress(981002,applicationId,981002).isEmpty());
        assertTrue(tracking.stageProgress(981001,applicationId,981001).isEmpty());

        var history = tracking.historyStages(981001,applicationId,981002);
        assertEquals(2,history.size());
        assertEquals("INTERVIEW",history.get(1).stageType());
        assertFalse(history.get(1).ownPending());
        jdbc.update("INSERT INTO recruitment_stage_reviewers "
            + "(community_id,process_version_id,stage_id,user_id,created_by_user_id) VALUES (?,?,?,?,?)",
            981001,version,second.id(),981002,981002);
        assertTrue(tracking.historyStages(981001,applicationId,981002).get(1).ownPending());
        assertTrue(tracking.closedAssessments(981001,applicationId,version,second.id()).isEmpty());
        assertTrue(tracking.historyStages(981002,applicationId,981002).isEmpty());
        assertTrue(tracking.historyStages(981001,applicationId,981001).isEmpty());
    }

    @Test void paginatedQueueUsesStableIdsAndCannotEnumerateCrossProcess() {
        long first = submitOne();
        long processId = tracking.reviewById(981001,first).processId();
        assignReviewer(first);
        assertEquals(1,tracking.queue(981001,processId,981002,null).size());
        assertEquals(0,tracking.queue(981001,processId,981002,first).size());
        assertEquals(0,tracking.own(981001,981001,first).size());
        assertEquals(0,tracking.queue(981001,99999999L,981002,null).size());
    }
}
