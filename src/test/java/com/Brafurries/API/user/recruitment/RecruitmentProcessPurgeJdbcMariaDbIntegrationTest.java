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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real RESTRICT foreign keys: the purge order must leave nothing behind and touch nothing else. */
@EnabledIfEnvironmentVariable(named = "BRF_RECRUITMENT_JDBC_INTEGRATION", matches = "true")
@Testcontainers
@DataJpaTest
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.open-in-view=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(RecruitmentProcessPurgeRepository.class)
class RecruitmentProcessPurgeJdbcMariaDbIntegrationTest {
    @Container @ServiceConnection
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_purge_disposable")
        .withUsername("brf_purge_synthetic")
        .withPassword("brf_purge_synthetic_only")
        .withInitScript("recruitment_schema.sql");

    @Autowired JdbcTemplate jdbc;
    @Autowired RecruitmentProcessPurgeRepository purge;

    private void process(long community,long process,long version,long stageA,long stageB,long app,
                         long candidate,long creator) {
        jdbc.update("INSERT INTO recruitment_processes (id,community_id,title,created_by_user_id,status) "
            + "VALUES (?,?,?,?,'ACTIVE')",process,community,"Selection "+process,creator);
        jdbc.update("INSERT INTO recruitment_process_versions "
            + "(id,community_id,process_id,version_number,status,created_by_user_id) "
            + "VALUES (?,?,?,1,'PUBLISHED',?)",version,community,process,creator);
        jdbc.update("INSERT INTO recruitment_stages (id,community_id,process_id,process_version_id,position,"
            + "internal_name,public_name,stage_type) VALUES (?,?,?,?,1,'Application','Application','APPLICATION'),"
            + "(?,?,?,?,2,'Exam','Exam','AUTO_EVALUATION')",
            stageA,community,process,version,stageB,community,process,version);
        jdbc.update("INSERT INTO recruitment_stage_attempt_policies "
            + "(community_id,process_version_id,stage_id,time_limit_seconds) VALUES (?,?,?,600)",
            community,version,stageB);
        jdbc.update("INSERT INTO recruitment_applications "
            + "(id,community_id,process_id,process_version_id,candidate_user_id) VALUES (?,?,?,?,?)",
            app,community,process,version,candidate);
        jdbc.update("INSERT INTO recruitment_application_stages "
            + "(community_id,application_id,process_version_id,stage_id,status) VALUES (?,?,?,?,'COMPLETED'),"
            + "(?,?,?,?,'COMPLETED')",community,app,version,stageA,community,app,version,stageB);
        jdbc.update("INSERT INTO recruitment_application_answers "
            + "(community_id,application_id,stage_id,answers_json) VALUES (?,?,?,'{}')",community,app,stageA);
        jdbc.update("INSERT INTO recruitment_stage_assessments "
            + "(community_id,application_id,stage_id,evaluator_user_id,opinion) VALUES (?,?,?,?,'ok')",
            community,app,stageA,creator);
        jdbc.update("INSERT INTO recruitment_candidate_attempts "
            + "(community_id,application_id,process_version_id,stage_id,attempt_number,expires_at) "
            + "VALUES (?,?,?,?,1,UTC_TIMESTAMP(6))",community,app,version,stageB);
        long attempt=jdbc.queryForObject("SELECT id FROM recruitment_candidate_attempts "
            + "WHERE community_id=? AND application_id=?",Long.class,community,app);
        jdbc.update("INSERT INTO recruitment_candidate_attempt_grades "
            + "(community_id,attempt_id,earned_points,possible_points,correct_questions,total_questions,"
            + "passing_percentage,passed) VALUES (?,?,1,1,1,1,50.00,1)",community,attempt);
        jdbc.update("INSERT INTO recruitment_stage_decisions "
            + "(community_id,application_id,stage_id,decided_by_user_id,outcome) VALUES (?,?,?,?,'APPROVE')",
            community,app,stageA,creator);
    }

    @BeforeEach void seed() {
        jdbc.update("INSERT INTO users (id,username) VALUES (981001,'candidate'),(981002,'manager'),"
            + "(981003,'other')");
        jdbc.update("INSERT INTO communities (id,name,owner_user_id) VALUES "
            + "(981001,'Community A',981002),(981002,'Community B',981003)");
        jdbc.update("INSERT INTO user_community_status (community_id,user_id,member_since,is_present,banned) "
            + "VALUES (981001,981001,UTC_TIMESTAMP(),1,0),(981001,981002,UTC_TIMESTAMP(),1,0),"
            + "(981002,981001,UTC_TIMESTAMP(),1,0),(981002,981003,UTC_TIMESTAMP(),1,0)");
        process(981001,982001,983001,984001,984002,985001,981001,981002);
        // Same community, another process: must survive. Other community: must survive.
        process(981001,982002,983002,984003,984004,985002,981001,981002);
        process(981002,982003,983003,984005,984006,985003,981001,981003);
    }

    private int count(String table,long community) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE community_id=?",
            Integer.class,community);
    }

    @Test void purgeRemovesOnlyTheTargetProcessWithoutViolatingForeignKeys() {
        assertEquals("Selection 982001",purge.lockedTitle(981001,982001L));
        assertNull(purge.lockedTitle(981002,982001L));
        var removed=purge.purge(981001,982001L);
        assertEquals(1,removed.get("process"));
        assertEquals(1,removed.get("applications"));
        assertEquals(1,removed.get("candidate_attempts"));
        assertEquals(1,removed.get("attempt_grades"));
        assertEquals(1,removed.get("stage_decisions"));
        assertEquals(2,removed.get("stages"));
        assertNull(purge.lockedTitle(981001,982001L));
        // The sibling process in the same community is intact.
        assertEquals("Selection 982002",purge.lockedTitle(981001,982002L));
        assertEquals(1,count("recruitment_applications",981001));
        assertEquals(1,count("recruitment_candidate_attempts",981001));
        assertEquals(1,count("recruitment_candidate_attempt_grades",981001));
        assertEquals(1,count("recruitment_stage_decisions",981001));
        assertEquals(1,count("recruitment_stage_assessments",981001));
        assertEquals(2,count("recruitment_stages",981001));
        // Another community is untouched.
        assertEquals(1,count("recruitment_applications",981002));
        assertEquals(2,count("recruitment_stages",981002));
        assertEquals(1,count("recruitment_processes",981002));
    }

    @Test void purgeIsScopedByCommunity() {
        var removed=purge.purge(981002,982001L);
        assertEquals(0,removed.get("process"));
        assertEquals(2,count("recruitment_applications",981001));
        assertNotNull(purge.lockedTitle(981001,982001L));
    }
}
