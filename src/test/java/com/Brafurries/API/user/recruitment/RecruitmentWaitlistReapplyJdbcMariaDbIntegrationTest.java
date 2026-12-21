package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Waiting list, archiving and the cool-down against the real constraints (V20261222_001). */
@EnabledIfEnvironmentVariable(named = "BRF_RECRUITMENT_JDBC_INTEGRATION", matches = "true")
@Testcontainers
@DataJpaTest
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.open-in-view=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({RecruitmentDecisionDeskRepository.class, RecruitmentCandidateRepository.class,
    RecruitmentTrackingRepository.class})
class RecruitmentWaitlistReapplyJdbcMariaDbIntegrationTest {
    @Container @ServiceConnection
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_waitlist_disposable")
        .withUsername("brf_waitlist_synthetic")
        .withPassword("brf_waitlist_synthetic_only")
        .withInitScript("recruitment_schema.sql");

    @Autowired JdbcTemplate jdbc;
    @Autowired RecruitmentDecisionDeskRepository desk;
    @Autowired RecruitmentCandidateRepository candidates;
    @Autowired RecruitmentTrackingRepository tracking;

    private void application(long id,long candidate,String status,String resolvedAgo) {
        jdbc.update("INSERT INTO recruitment_applications "
            + "(id,community_id,process_id,process_version_id,candidate_user_id,status,resolved_at) "
            + "VALUES (?,981001,982001,983001,?,?,"
            + (resolvedAgo==null ? "NULL" : "DATE_SUB(UTC_TIMESTAMP(6),INTERVAL "+resolvedAgo+")")+")",
            id,candidate,status);
    }

    @BeforeEach void seed() {
        jdbc.update("INSERT INTO users (id,username) VALUES (981001,'a'),(981002,'b'),(981003,'c'),"
            + "(981004,'d'),(981009,'manager')");
        jdbc.update("INSERT INTO communities (id,name,owner_user_id) VALUES (981001,'Community A',981009)");
        jdbc.update("INSERT INTO user_community_status (community_id,user_id,member_since,is_present,banned) "
            + "VALUES (981001,981001,UTC_TIMESTAMP(),1,0),(981001,981002,UTC_TIMESTAMP(),1,0),"
            + "(981001,981003,UTC_TIMESTAMP(),1,0),(981001,981004,UTC_TIMESTAMP(),1,0),"
            + "(981001,981009,UTC_TIMESTAMP(),1,0)");
        jdbc.update("INSERT INTO recruitment_processes (id,community_id,title,created_by_user_id,status,"
            + "reapply_cooldown_days) VALUES (982001,981001,'Selection',981009,'ACTIVE',30)");
        jdbc.update("INSERT INTO recruitment_process_versions "
            + "(id,community_id,process_id,version_number,status,created_by_user_id) "
            + "VALUES (983001,981001,982001,1,'PUBLISHED',981009)");
        application(985001,981001,"REJECTED","40 DAY");     // cool-down elapsed
        application(985002,981002,"REJECTED","5 DAY");      // still cooling down
        application(985003,981003,"AWAITING_PUBLICATION",null);
        application(985004,981004,"AWAITING_PUBLICATION",null);
    }

    @Test void onlyAnElapsedCooldownArchivesAndFreesTheCandidate() {
        assertNull(candidates.archiveReapplyable(981001,982001,981002),"still cooling down");
        assertEquals(985001L,candidates.archiveReapplyable(981001,982001,981001));
        assertNull(candidates.archiveReapplyable(981001,982001,981001),"nothing left to archive");
        assertEquals("ARCHIVED",jdbc.queryForObject(
            "SELECT status FROM recruitment_applications WHERE id=985001",String.class));
        // A new active application is possible, a second one is not.
        application(985010,981001,"IN_PROGRESS",null);
        assertThrows(DataIntegrityViolationException.class,()->application(985011,981001,"IN_PROGRESS",null));
    }

    @Test void withoutACooldownNothingIsArchivedAutomatically() {
        jdbc.update("UPDATE recruitment_processes SET reapply_cooldown_days=NULL WHERE id=982001");
        assertNull(candidates.archiveReapplyable(981001,982001,981001));
        assertNull(tracking.ownById(981001,981001,985001L).reapplyAvailableAt());
    }

    @Test void waitingListKeepsOrderAndPromotionApproves() {
        desk.lockProcess(981001,982001L);
        assertEquals(1,desk.nextWaitlistPosition(981001,982001L));
        assertTrue(desk.publishWaitlisted(981001,985003L,1));
        assertFalse(desk.publishWaitlisted(981001,985003L,2),"already published");
        assertEquals(2,desk.nextWaitlistPosition(981001,982001L));
        assertTrue(desk.publishWaitlisted(981001,985004L,2));
        var queue=desk.waitlist(981001,982001L);
        assertEquals(2,queue.size());
        assertEquals(985003L,queue.get(0).applicationId());
        desk.setWaitlistPosition(981001,985004L,1);
        desk.setWaitlistPosition(981001,985003L,2);
        assertEquals(985004L,desk.waitlist(981001,982001L).get(0).applicationId());
        assertTrue(desk.promoteWaitlisted(981001,982001L,985004L));
        assertFalse(desk.promoteWaitlisted(981001,982001L,985004L));
        assertEquals(1,desk.waitlist(981001,982001L).size());
        assertNull(jdbc.queryForObject(
            "SELECT waitlist_position FROM recruitment_applications WHERE id=985004",Integer.class));
    }

    @Test void archivingIsOnlyForRejectedAndHidesFromQueueAndOwnList() {
        assertFalse(desk.archiveRejected(981001,982001L,985003L),"not rejected");
        assertTrue(desk.archiveRejected(981001,982001L,985002L));
        assertTrue(desk.queue(981001,982001L,981009,null).stream().noneMatch(i->i.id()==985002L));
        assertTrue(tracking.own(981001,981002,null).isEmpty());
    }

    @Test void candidateSeesTheWaitlistAndWhenTheyMayTryAgain() {
        assertTrue(desk.publishWaitlisted(981001,985003L,1));
        assertEquals("WAITLISTED",tracking.own(981001,981003,null).get(0).publicStatus());
        var rejected=tracking.own(981001,981002,null).get(0);
        assertEquals("REJECTED",rejected.publicStatus());
        assertNotNull(rejected.reapplyAvailableAt());
        assertTrue(rejected.reapplyAvailableAt().isAfter(java.time.Instant.now()));
        assertNull(tracking.own(981001,981003,null).get(0).reapplyAvailableAt());
    }
}
