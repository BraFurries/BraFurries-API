package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;

import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Uses the exact Database-owned migration, never a shared environment. */
@EnabledIfEnvironmentVariable(named = "BRF_RECRUITMENT_JDBC_INTEGRATION", matches = "true")
@Testcontainers
@DataJpaTest
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.open-in-view=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class CommunitySystemAuditJdbcMariaDbIntegrationTest {
    @Container @ServiceConnection
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_audit_disposable")
        .withUsername("brf_audit_synthetic")
        .withPassword("brf_audit_synthetic_only")
        .withInitScript("recruitment_schema.sql");

    @Autowired JdbcTemplate jdbc;
    @Autowired CommunityAuditLogRepository audits;

    @BeforeEach void seed() {
        jdbc.update("INSERT INTO users (id,username) VALUES (981001,'owner-a'),(981002,'owner-b')");
        jdbc.update("INSERT INTO communities (id,name,owner_user_id) VALUES "
            + "(981001,'Community A',981001),(981002,'Community B',981002)");
    }

    @Test void writesSystemWithoutUserAndPreservesTenantScopedHumanHistory() {
        assertEquals(1,audits.insertSystemEvent(981001,"RECRUITMENT_OBJECTIVE_STAGE_FINALIZED",
            "RECRUITMENT_APPLICATION_STAGE","100:200"));
        jdbc.update("INSERT INTO community_audit_log "
            + "(community_id,actor_user_id,action,created_at) VALUES "
            + "(981001,981001,'RECRUITMENT_STAGE_DECIDED',UTC_TIMESTAMP(6))");
        assertEquals(1,audits.insertSystemEvent(981002,"RECRUITMENT_VOTE_DECISION_FINALIZED",
            "RECRUITMENT_APPLICATION_STAGE","300:400"));

        var all=audits.findCommunityActivity(981001,null,null,null,null,null,"ALL",
            List.of("unused"),List.of("unused"),false,PageRequest.of(0,10));
        assertEquals(2,all.size());
        var system=audits.findCommunityActivity(981001,null,null,null,null,null,"ALL",
            List.of("unused"),List.of("unused"),true,PageRequest.of(0,10));
        assertEquals(1,system.size());
        assertNull(system.getFirst().getActorUser());
        assertEquals("100:200",system.getFirst().getTargetId());
        assertEquals("SYSTEM",jdbc.queryForObject(
            "SELECT actor_type FROM community_audit_log WHERE id=?",String.class,system.getFirst().getId()));
        var humans=audits.findCommunityActivity(981001,981001,null,null,null,null,"ALL",
            List.of("unused"),List.of("unused"),false,PageRequest.of(0,10));
        assertEquals(1,humans.size());
        assertEquals(981001,humans.getFirst().getActorUser().getId());
        assertEquals("HUMAN",jdbc.queryForObject(
            "SELECT actor_type FROM community_audit_log WHERE id=?",String.class,humans.getFirst().getId()));
    }

    @Test void rejectsUnknownCommunity() {
        assertThrows(DataIntegrityViolationException.class, () ->
            audits.insertSystemEvent(999999,"RECRUITMENT_OBJECTIVE_STAGE_FINALIZED",
                "RECRUITMENT_APPLICATION_STAGE","100:200"));
    }
}
