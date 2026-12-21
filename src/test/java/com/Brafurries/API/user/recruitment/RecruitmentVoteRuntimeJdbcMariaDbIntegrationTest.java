package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Frozen electorate and automatic closure with real commits, locks and rollback
 * on disposable MariaDB. Authorization is stubbed but still reads inside the
 * caller's transaction, as the real service does.
 */
@EnabledIfEnvironmentVariable(named="BRF_RECRUITMENT_JDBC_INTEGRATION",matches="true")
@Testcontainers
@DataJpaTest
@Transactional(propagation=Propagation.NOT_SUPPORTED)
@TestPropertySource(properties={
    "spring.jpa.hibernate.ddl-auto=validate","spring.jpa.open-in-view=false",
    "app.recruitment.vote-electorate.enabled=true",
    "app.recruitment.vote-closure.enabled=true",
    "app.recruitment.final-deciders.enabled=true"
})
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({RecruitmentStageVotingService.class,RecruitmentStageDecisionService.class,
    RecruitmentHumanReviewService.class,RecruitmentCandidateAnswerValidator.class,
    RecruitmentHumanReviewRepository.class,RecruitmentStageVoteRepository.class,
    RecruitmentStageDecisionRepository.class,RecruitmentVoteElectorateRepository.class,
    RecruitmentVoteElectorateResolver.class,RecruitmentVoteLifecycle.class,RecruitmentAutomaticDecisionService.class,
    RecruitmentDecisionAuthority.class,RecruitmentStageDeciderRepository.class,
    RecruitmentStageDeciderService.class,RecruitmentDeciderAccess.class,
    RecruitmentDecisionDeskRepository.class,RecruitmentDecisionDeskService.class,
    RecruitmentPendingDecisionRepository.class,RecruitmentPendingDecisionService.class,
    RecruitmentPendingReviewRepository.class,RecruitmentPendingReviewService.class,
    RecruitmentCandidateAttemptRepository.class,RecruitmentObjectiveGradeRepository.class})
class RecruitmentVoteRuntimeJdbcMariaDbIntegrationTest {
    @Container @ServiceConnection
    static MariaDBContainer<?> database=new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_vote_runtime_disposable")
        .withUsername("brf_runtime_synthetic")
        .withPassword("brf_runtime_synthetic_only")
        .withInitScript("recruitment_schema.sql");

    @TestConfiguration
    static class JacksonConfig {
        @Bean ObjectMapper runtimeMapper() { return new ObjectMapper(); }
    }

    private static final AtomicInteger SEQUENCE=new AtomicInteger();
    private static final String POLICY=
        "{\"reviewMode\":\"COLLECTIVE\",\"decisionMode\":\"AUTOMATIC_VOTE\","
        + "\"minimumAssessments\":2,\"minimumVotes\":2,\"tiePolicy\":\"MANAGER_OVERRIDE\"}";

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RecruitmentVoteLifecycle lifecycle;
    @Autowired RecruitmentStageVotingService voting;
    @Autowired RecruitmentHumanReviewService reviews;
    @Autowired RecruitmentStageDeciderService deciderConfig;
    @Autowired RecruitmentDecisionDeskService desk;
    @Autowired RecruitmentPendingDecisionService pendingQueue;
    @Autowired RecruitmentPendingReviewService reviewQueue;
    @MockitoBean CommunityAuthorizationService authorization;
    @MockitoBean RecruitmentFeatureGate gate;

    /** Fresh ids per test because every write here really commits. */
    private int tenant,otherTenant,candidate,a,b,c,outsider;
    private long application,first,second;

    @BeforeEach void seed() {
        int base=700000+SEQUENCE.incrementAndGet()*100;
        tenant=base;otherTenant=base+1;
        candidate=base+2;a=base+3;b=base+4;c=base+5;outsider=base+6;
        long process=base,version=base;
        application=base;first=base;second=base+1;
        for (int user : List.of(candidate,a,b,c,outsider))
            jdbc.update("INSERT INTO users (id,username) VALUES (?,?)",user,"user-"+user);
        for (int community : List.of(tenant,otherTenant))
            jdbc.update("INSERT INTO communities (id,name,owner_user_id) VALUES (?,?,?)",
                community,"community-"+community,a);
        for (int user : List.of(candidate,a,b,c,outsider))
            jdbc.update("INSERT INTO user_community_status "
                + "(community_id,user_id,member_since,is_present,banned) "
                + "VALUES (?,?,UTC_TIMESTAMP(),1,0)",tenant,user);
        jdbc.update("INSERT INTO recruitment_processes "
            + "(id,community_id,title,created_by_user_id,status) VALUES (?,?,'Runtime',?,'ACTIVE')",
            process,tenant,a);
        jdbc.update("INSERT INTO recruitment_process_versions "
            + "(id,community_id,process_id,version_number,status,created_by_user_id) "
            + "VALUES (?,?,?,1,'PUBLISHED',?)",version,tenant,process,a);
        int position=1;
        for (long stage : List.of(first,second)) {
            jdbc.update("INSERT INTO recruitment_stages "
                + "(id,community_id,process_id,process_version_id,position,"
                + "internal_name,public_name,stage_type,evaluation_config_json) "
                + "VALUES (?,?,?,?,?,?,?,'HUMAN_EVALUATION',?)",
                stage,tenant,process,version,position,"S"+position,"S"+position,POLICY);
            for (int reviewer : List.of(a,b,c))
                jdbc.update("INSERT INTO recruitment_stage_reviewers "
                    + "(community_id,process_version_id,stage_id,user_id,created_by_user_id) "
                    + "VALUES (?,?,?,?,?)",tenant,version,stage,reviewer,a);
            position++;
        }
        jdbc.update("INSERT INTO recruitment_applications "
            + "(id,community_id,process_id,process_version_id,candidate_user_id) "
            + "VALUES (?,?,?,?,?)",application,tenant,process,version,candidate);
        jdbc.update("INSERT INTO recruitment_application_stages "
            + "(community_id,application_id,process_version_id,stage_id,status) "
            + "VALUES (?,?,?,?,'AWAITING_REVIEW'),(?,?,?,?,'PENDING')",
            tenant,application,version,first,tenant,application,version,second);

        when(authorization.requireCapability(any(),anyInt(),any())).thenAnswer(call->{
            Authentication auth=call.getArgument(0);
            int communityId=call.getArgument(1);
            // Consistent read before any lock, like the real authorization lookup.
            jdbc.queryForObject("SELECT COUNT(*) FROM user_community_status "
                + "WHERE community_id=?",Integer.class,communityId);
            var community=new Community();community.setId(communityId);
            var user=new User();user.setId(Integer.valueOf(auth.getName()));
            CommunityCapability capability=call.getArgument(2);
            if (capability==CommunityCapability.RECRUITMENT_MANAGE_PROCESSES && user.getId()!=a)
                throw new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
            return new CommunityAuthorizationService.CommunityAccessContext(
                community,user,false,false,true,Set.of(capability),
                List.of(),Map.of(),Set.of());
        });
        when(authorization.activeUsersWithCapability(anyInt(),any(),any()))
            .thenAnswer(call->call.getArgument(1));

        // Only user "a" manages processes; the others are reviewers.
        when(authorization.resolve(any(),anyInt())).thenAnswer(call->{
            Authentication auth=call.getArgument(0);
            var community=new Community();community.setId(call.getArgument(1));
            var user=new User();user.setId(Integer.valueOf(auth.getName()));
            var capabilities=user.getId()==a
                ? Set.of(CommunityCapability.RECRUITMENT_MANAGE_PROCESSES,
                    CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS)
                : Set.of(CommunityCapability.RECRUITMENT_REVIEW_APPLICATIONS);
            return new CommunityAuthorizationService.CommunityAccessContext(
                community,user,false,false,true,capabilities,List.of(),Map.of(),Set.of());
        });

        new TransactionTemplate(transactions).executeWithoutResult(status->
            lifecycle.stageOpened(tenant,application,first,version));
    }

    private Authentication as(int user) {
        return new TestingAuthenticationToken(String.valueOf(user),"unused");
    }
    private void assess(int user) {
        reviews.assess(as(user),tenant,application,first,
            new RecruitmentHumanReviewService.AssessmentRequest(null,"Parecer",Map.of()));
    }
    private void vote(int user) {
        voting.cast(as(user),tenant,application,first,
            new RecruitmentStageVotingService.CastRequest("APPROVE"));
    }
    private int count(String table,long stage) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM "+table
            +" WHERE community_id=? AND application_id=? AND stage_id=?",
            Integer.class,tenant,application,stage);
    }
    private String stageStatus(long stage) {
        return jdbc.queryForObject("SELECT status FROM recruitment_application_stages "
            + "WHERE community_id=? AND application_id=? AND stage_id=?",
            String.class,tenant,application,stage);
    }
    private int systemAudits() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM community_audit_log "
            + "WHERE community_id=? AND actor_type='SYSTEM'",Integer.class,tenant);
    }

    @Test void definitiveVoteClosesAsSystemAndFreezesTheNextStage() {
        assertEquals(3,count("recruitment_vote_electorate_members",first));
        assess(a);assess(b);
        vote(a);
        assertEquals("AWAITING_REVIEW",stageStatus(first));
        vote(b);
        assertEquals("COMPLETED",stageStatus(first));
        assertEquals("AWAITING_REVIEW",stageStatus(second));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM recruitment_stage_decisions "
            + "WHERE community_id=? AND application_id=? AND decided_by_user_id IS NULL "
            + "AND decision_actor_type='SYSTEM'",Integer.class,tenant,application));
        assertEquals(1,systemAudits());
        assertEquals(3,count("recruitment_vote_electorate_members",second));
    }

    @Test void outsidersAndOtherCommunitiesCannotParticipate() {
        jdbc.update("INSERT INTO recruitment_stage_reviewers "
            + "(community_id,process_version_id,stage_id,user_id,created_by_user_id) "
            + "VALUES (?,?,?,?,?)",tenant,application,first,outsider,a);
        assertThrows(ResponseStatusException.class,()->assess(outsider));
        assertThrows(ResponseStatusException.class,()->reviews.assess(as(a),otherTenant,
            application,first,new RecruitmentHumanReviewService.AssessmentRequest(
                null,"Parecer",Map.of())));
        assertEquals(0,count("recruitment_stage_assessments",first));
    }

    @Test void concurrentDecidingVotesProduceOneDecision() throws Exception {
        assess(a);assess(b);assess(c);
        vote(a);
        var start=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try {
            var attempts=List.of(b,c).stream().map(user->pool.submit(()->{
                start.await();
                try { vote(user);return true; }
                catch (ResponseStatusException late) { return false; }
            })).toList();
            start.countDown();
            int accepted=0;
            for (var attempt : attempts)
                if (attempt.get(30,TimeUnit.SECONDS)) accepted++;
            assertEquals(1,accepted);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1,count("recruitment_stage_decisions",first));
        assertEquals(2,count("recruitment_stage_votes",first));
        assertEquals(1,systemAudits());
    }

    @Test void staleSnapshotCannotVoteOnAClosedStage() throws Exception {
        assess(a);assess(b);assess(c);
        vote(a);
        var pool=Executors.newSingleThreadExecutor();
        try {
            assertThrows(ResponseStatusException.class,()->
                new TransactionTemplate(transactions).executeWithoutResult(status->{
                    assertEquals("AWAITING_REVIEW",stageStatus(first));
                    try { pool.submit(()->vote(b)).get(30,TimeUnit.SECONDS); }
                    catch (Exception failure) { throw new IllegalStateException(failure); }
                    vote(c);
                }));
        } finally {
            pool.shutdownNow();
        }
        assertEquals("COMPLETED",stageStatus(first));
        assertEquals(2,count("recruitment_stage_votes",first));
    }

    @Test void auditFailureRollsBackVoteDecisionAndProgression() {
        assess(a);assess(b);
        vote(a);
        jdbc.execute("CREATE TRIGGER reject_system_audit BEFORE INSERT ON community_audit_log "
            + "FOR EACH ROW BEGIN IF NEW.actor_type='SYSTEM' THEN "
            + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='synthetic audit failure'; "
            + "END IF; END");
        try {
            assertThrows(RuntimeException.class,()->vote(b));
        } finally {
            jdbc.execute("DROP TRIGGER reject_system_audit");
        }
        assertEquals("AWAITING_REVIEW",stageStatus(first));
        assertEquals("PENDING",stageStatus(second));
        assertEquals(1,count("recruitment_stage_votes",first));
        assertEquals(0,count("recruitment_stage_decisions",first));
        assertEquals(0,systemAudits());
    }

    private void finalizeTie(int user) {
        voting.finalizeVote(as(user),tenant,application,first,
            new RecruitmentStageVotingService.TieOverride("APPROVE","Desempate registrado"));
    }
    private void tie() {
        assess(a);assess(b);
        vote(a);
        voting.cast(as(b),tenant,application,first,
            new RecruitmentStageVotingService.CastRequest("REJECT"));
    }

    @Test void designatedDeciderReplacesTheManagerOnThatStage() {
        deciderConfig.assign(as(a),tenant,first,
            new RecruitmentStageDeciderService.DeciderRequest(c,null));
        tie();
        assertThrows(ResponseStatusException.class,()->finalizeTie(a));
        assertEquals("AWAITING_REVIEW",stageStatus(first));
        finalizeTie(c);
        assertEquals("COMPLETED",stageStatus(first));
        assertEquals(c,jdbc.queryForObject("SELECT decided_by_user_id FROM recruitment_stage_decisions "
            + "WHERE community_id=? AND application_id=? AND stage_id=?",
            Integer.class,tenant,application,first));
    }

    @Test void roleDesignationFollowsTheLiveRoleAndStaysInItsCommunity() {
        int role=tenant;
        jdbc.update("INSERT INTO community_team_roles (id,community_id,name,active) "
            + "VALUES (?,?,?,1)",role,tenant,"Deciders "+role);
        deciderConfig.assign(as(a),tenant,first,
            new RecruitmentStageDeciderService.DeciderRequest(null,role));
        assertThrows(ResponseStatusException.class,()->deciderConfig.assign(as(a),otherTenant,first,
            new RecruitmentStageDeciderService.DeciderRequest(null,role)));
        tie();
        assertThrows(ResponseStatusException.class,()->finalizeTie(c));
        jdbc.update("INSERT INTO community_team_role_assignments (community_id,role_id,user_id) "
            + "VALUES (?,?,?)",tenant,role,c);
        finalizeTie(c);
        assertEquals("COMPLETED",stageStatus(first));
    }

    private int pendingFor(int user) {
        return pendingQueue.pending(as(user),tenant,null).items().size();
    }

    @Test void pendingQueueListsOnlyWhatDependsOnAPerson() {
        assess(a);assess(b);
        vote(a);
        assertEquals(0,pendingFor(a));
        voting.cast(as(b),tenant,application,first,
            new RecruitmentStageVotingService.CastRequest("REJECT"));
        // Quorum reached, but the third ballot can still settle it automatically.
        assertEquals(0,pendingFor(a));
        assess(c);
        voting.cast(as(c),tenant,application,first,
            new RecruitmentStageVotingService.CastRequest("APPROVE"));
        assertEquals("COMPLETED",stageStatus(first));
        assertEquals(0,pendingFor(a));
    }

    @Test void deciderSeesOnlyThePendingCaseAssignedToThem() {
        jdbc.update("UPDATE recruitment_stages SET evaluation_config_json=? "
            + "WHERE community_id=? AND id=?",
            "{\"reviewMode\":\"INDIVIDUAL\",\"decisionMode\":\"MANUAL\",\"minimumAssessments\":1}",
            tenant,first);
        long process=application;
        assertThrows(ResponseStatusException.class,()->
            desk.detail(as(outsider),tenant,process,application));
        deciderConfig.assign(as(a),tenant,first,
            new RecruitmentStageDeciderService.DeciderRequest(c,null));
        assess(a);
        assertEquals(1,pendingFor(c));
        assertEquals(0,pendingFor(a));
        assertEquals(0,pendingFor(b));
        assertEquals(2,desk.detail(as(c),tenant,process,application).stages().size());
        assertEquals(1,desk.evidence(as(c),tenant,process,application,first).assessments().size());
        assertThrows(ResponseStatusException.class,()->
            desk.evidence(as(c),tenant,process,application,second));
    }

    private List<RecruitmentPendingReviewService.Action> owedBy(int user) {
        return reviewQueue.pending(as(user),tenant,null).items().stream()
            .map(RecruitmentPendingReviewService.Pending::action).toList();
    }

    @Test void reviewerQueueFollowsAssessmentThenBallot() {
        var assess=List.of(RecruitmentPendingReviewService.Action.ASSESS);
        assertEquals(assess,owedBy(a));
        assertEquals(List.of(),owedBy(candidate));
        assertEquals(List.of(),owedBy(outsider));
        // Designated after the electorate was frozen: not part of this case.
        jdbc.update("INSERT INTO recruitment_stage_reviewers "
            + "(community_id,process_version_id,stage_id,user_id,created_by_user_id) "
            + "VALUES (?,?,?,?,?)",tenant,application,first,outsider,a);
        assertEquals(List.of(),owedBy(outsider));
        assess(a);
        assertEquals(List.of(RecruitmentPendingReviewService.Action.VOTE),owedBy(a));
        vote(a);
        assertEquals(List.of(),owedBy(a));
        assertEquals(assess,owedBy(b));
    }

    @Test void closedExamWaitsForAPersonInThePendingQueue() {
        jdbc.update("UPDATE recruitment_stages SET stage_type='AUTO_EVALUATION' "
            + "WHERE community_id=? AND id=?",tenant,first);
        jdbc.update("UPDATE recruitment_application_stages SET status='AWAITING_CANDIDATE' "
            + "WHERE community_id=? AND application_id=? AND stage_id=?",tenant,application,first);
        jdbc.update("INSERT INTO recruitment_stage_attempt_policies "
            + "(community_id,process_version_id,stage_id,max_attempts,time_limit_seconds,deadline_at) "
            + "VALUES (?,?,?,1,600,UTC_TIMESTAMP(6)+INTERVAL 1 DAY)",tenant,application,first);
        assertEquals(0,pendingFor(a));
        jdbc.update("UPDATE recruitment_stage_attempt_policies "
            + "SET deadline_at=UTC_TIMESTAMP(6)-INTERVAL 1 DAY "
            + "WHERE community_id=? AND stage_id=?",tenant,first);
        assertEquals(1,pendingFor(a));
        assertTrue(pendingQueue.pending(as(a),tenant,null).items().get(0).objective());
        assertEquals(0,pendingFor(b));
    }
}
