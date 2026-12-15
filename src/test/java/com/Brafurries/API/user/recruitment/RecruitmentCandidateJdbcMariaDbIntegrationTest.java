package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.*;
import com.Brafurries.API.entity.user.UserCommunityStatus;
import java.util.List;
import java.time.ZoneOffset;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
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
    RecruitmentEligibilityService.class
})
class RecruitmentCandidateJdbcMariaDbIntegrationTest {
    @Container @ServiceConnection
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_candidate_disposable")
        .withUsername("brf_synthetic_candidate")
        .withPassword("brf_synthetic_candidate_only")
        .withInitScript("recruitment_schema.sql");

    @Autowired JdbcTemplate jdbc;
    @Autowired RecruitmentDraftRepository drafts;
    @Autowired RecruitmentCandidateRepository candidates;
    @Autowired RecruitmentPublicationRepository publication;
    @Autowired RecruitmentEligibilityService eligibility;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO users (id,username) VALUES (981001,'applicant'),(981002,'reviewer')");
        jdbc.update("INSERT INTO communities (id,name,owner_user_id) VALUES "
            + "(981001,'Tenant A',981002),(981002,'Tenant B',981002)");
        jdbc.update("INSERT INTO user_community_status "
            + "(community_id,user_id,member_since,is_present,banned) "
            + "VALUES (981001,981001,UTC_TIMESTAMP(),1,0)");
    }

    private UserCommunityStatus member() {
        var member = new UserCommunityStatus();
        member.setMemberSince(LocalDateTime.now(ZoneOffset.UTC).minusDays(120));
        return member;
    }

    @Test
    void internalRoleRulesAreExactActiveAndTenantScoped() {
        jdbc.update("INSERT INTO community_team_roles (id,community_id,name,active) VALUES "
            + "(991001,981001,'Staff',1),(991002,981001,'Coordinator',1),"
            + "(991003,981002,'Foreign',1),(991004,981001,'Inactive',0)");
        jdbc.update("INSERT INTO community_team_role_assignments (community_id,role_id,user_id) VALUES (981001,991001,981001)");
        var any = new EligibilityRules(30,"ANY",List.of(991001,991002),false,0,List.of());
        var all = new EligibilityRules(30,"ALL",List.of(991001,991002),false,0,List.of());
        eligibility.validateConfiguration(981001,any);
        assertTrue(eligibility.blockers(981001,981001,member(),any).isEmpty());
        assertFalse(eligibility.blockers(981001,981001,member(),all).isEmpty());
        var unrestricted = new EligibilityRules(0,"ANY",List.of(),false,0,List.of());
        assertTrue(eligibility.blockers(981001,981001,member(),unrestricted).isEmpty());
        // Additional roles do not disqualify a member who meets the required role.
        jdbc.update("INSERT INTO community_team_role_assignments (community_id,role_id,user_id) VALUES (981001,991002,981001)");
        assertTrue(eligibility.blockers(981001,981001,member(),all).isEmpty());
        for (int invalidRole : List.of(991003,991004)) {
            assertThrows(ResponseStatusException.class, () -> eligibility.validateConfiguration(981001,
                new EligibilityRules(0,"ANY",List.of(invalidRole),false,0,List.of())));
        }
        assertThrows(ResponseStatusException.class, () -> eligibility.validateConfiguration(981001,
            new EligibilityRules(0,"ANY",List.of(991001,991001),false,0,List.of())));
    }

    @Test
    void expiredRecentWarningsAndRevokedBansUseSeparateRules() {
        jdbc.update("INSERT INTO user_warnings (community_id,user_id,date,reason,expired,applied_by) "
            + "VALUES (981002,981001,UTC_DATE(),'Foreign',0,981002),"
            + "(981001,981001,UTC_DATE(),'Expired',1,981002)");
        jdbc.update("INSERT INTO user_bans (community_id,user_id,date,reason,revoked_at,applied_by) "
            + "VALUES (981001,981001,UTC_DATE(),'Revoked',UTC_TIMESTAMP(),981002)");
        var active = new EligibilityRules(0,"ANY",List.of(),true,0,List.of());
        var recent = new EligibilityRules(0,"ANY",List.of(),false,3,List.of());
        assertTrue(eligibility.blockers(981001,981001,member(),active).isEmpty());
        assertFalse(eligibility.blockers(981001,981001,member(),recent).isEmpty());
        jdbc.update("UPDATE user_warnings SET date=DATE_SUB(UTC_DATE(), INTERVAL 4 MONTH) WHERE community_id=981001");
        assertTrue(eligibility.blockers(981001,981001,member(),recent).isEmpty());
        jdbc.update("UPDATE user_warnings SET expired=0 WHERE community_id=981001");
        assertFalse(eligibility.blockers(981001,981001,member(),active).isEmpty());
        jdbc.update("UPDATE user_warnings SET expired=1 WHERE community_id=981001");
        jdbc.update("UPDATE user_bans SET revoked_at=NULL,valid_until=DATE_SUB(UTC_DATE(), INTERVAL 1 DAY) WHERE community_id=981001");
        assertTrue(eligibility.blockers(981001,981001,member(),active).isEmpty());
        assertFalse(eligibility.blockers(981001,981001,member(),recent).isEmpty());
    }

    @Test
    void discordRequiresContinuousVerifiedPresenceInConfiguredTenant() {
        jdbc.update("INSERT INTO community_discord (id,community_id,name,guild_id,active,membership_sync_state,last_full_reconciliation_at) "
            + "VALUES (991001,981001,'Official',12345001,1,'HEALTHY',UTC_TIMESTAMP()),"
            + "(991002,981002,'Foreign',12345002,1,'HEALTHY',UTC_TIMESTAMP())");
        jdbc.update("INSERT INTO community_network_member_status "
            + "(community_id,network_type,external_network_id,user_id,is_present,current_presence_since) "
            + "VALUES (981002,'DISCORD',12345002,981001,1,DATE_SUB(UTC_TIMESTAMP(), INTERVAL 100 DAY)),"
            + "(981001,'DISCORD',12345001,981001,1,DATE_SUB(UTC_TIMESTAMP(), INTERVAL 1 DAY))");
        var rules = new EligibilityRules(0,"ANY",List.of(),false,0,List.of(new NetworkRequirement("DISCORD",991001,30)));
        eligibility.validateConfiguration(981001,rules);
        assertFalse(eligibility.blockers(981001,981001,member(),rules).isEmpty());
        jdbc.update("UPDATE community_network_member_status SET current_presence_since=DATE_SUB(UTC_TIMESTAMP(), INTERVAL 45 DAY) WHERE community_id=981001");
        assertTrue(eligibility.blockers(981001,981001,member(),rules).isEmpty());
        jdbc.update("UPDATE community_network_member_status SET is_present=0 WHERE community_id=981001");
        assertFalse(eligibility.blockers(981001,981001,member(),rules).isEmpty());
        jdbc.update("UPDATE community_network_member_status SET is_present=1,current_presence_since=UTC_TIMESTAMP() WHERE community_id=981001");
        assertFalse(eligibility.blockers(981001,981001,member(),rules).isEmpty());
        jdbc.update("UPDATE community_discord SET membership_sync_state='DEGRADED' WHERE community_id=981001");
        assertThrows(ResponseStatusException.class, () -> eligibility.validateConfiguration(981001,rules));
        assertThrows(ResponseStatusException.class, () -> eligibility.validateConfiguration(981002,rules));
        assertThrows(ResponseStatusException.class, () -> eligibility.validateConfiguration(981001,
            new EligibilityRules(0,"ANY",List.of(),false,0,List.of(new NetworkRequirement("TELEGRAM",991001,30)))));
    }

    private long published() {
        long process = drafts.create(981001, 981002, "Moderation", null);
        var stage = drafts.appendDraftStage(
            981001,process,"Inscrição","Inscrição",
            RecruitmentDraftDtos.StageType.APPLICATION,0L
        );
        jdbc.update("UPDATE recruitment_stages SET candidate_form_json=? "
            + "WHERE community_id=981001 AND id=?",
            "{\"questions\":[{\"id\":\"why\",\"label\":\"Por quê?\","
                + "\"type\":\"SHORT_TEXT\",\"required\":true}]}",stage.id());
        jdbc.update("UPDATE recruitment_process_versions SET "
            + "eligibility_rules_json=?, terms_json=? WHERE community_id=981001 AND process_id=?",
            "{\"minMembershipDays\":0,\"requireVip\":false,\"requirePartner\":false}",
            "{\"text\":\"Aceito todos os termos da seleção da BraFurries.\"}",process);
        long version = publication.drafts(981001,process).get(0).id();
        assertTrue(publication.publish(981001,process,version,1L));
        return process;
    }

    @Test
    void applicationIsTenantScopedUniqueAndRecordsAnswersAndConsent() {
        long process = published();
        assertTrue(candidates.listOpen(981001).isEmpty());
        assertNull(candidates.publishedSelection(981001,process,true,false));
        assertTrue(candidates.openEnrollment(981001,process,
            LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(2),2L));
        assertEquals(1,candidates.listOpen(981001).size());
        assertTrue(candidates.listOpen(981002).isEmpty());

        var selection = candidates.publishedSelection(981001,process,true,false);
        assertNotNull(selection);
        assertEquals("APPLICATION", jdbc.queryForObject(
            "SELECT stage_type FROM recruitment_stages WHERE id=?",
            String.class,selection.firstStageId()));
        var stageIds = candidates.stageIds(981001,process,selection.versionId());
        var result = candidates.submit(
            981001,process,selection.versionId(),981001,
            selection.firstStageId(),stageIds,"{\"why\":\"Quero ajudar\"}","a".repeat(64)
        );
        assertNotNull(result.applicationId());
        assertEquals(1,jdbc.queryForObject(
            "SELECT COUNT(*) FROM recruitment_application_answers "
                + "WHERE community_id=? AND application_id=?",
            Integer.class,981001,result.applicationId()));
        assertEquals("AWAITING_REVIEW",jdbc.queryForObject(
            "SELECT status FROM recruitment_application_stages "
                + "WHERE community_id=? AND application_id=? AND stage_id=?",
            String.class,981001,result.applicationId(),selection.firstStageId()));
        assertEquals(0,jdbc.queryForObject(
            "SELECT COUNT(*) FROM recruitment_application_answers WHERE community_id=981002",
            Integer.class));
        assertThrows(DataIntegrityViolationException.class,()->candidates.submit(
            981001,process,selection.versionId(),981001,
            selection.firstStageId(),stageIds,"{}","a".repeat(64)));
    }

    @Test
    void cannotOpenIntakeAcrossTenantOrWithStaleRevision() {
        long process = published();
        LocalDateTime deadline = LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(2);
        assertFalse(candidates.openEnrollment(981002,process,deadline,2L));
        assertFalse(candidates.openEnrollment(981001,process,deadline,0L));
        assertTrue(candidates.openEnrollment(981001,process,deadline,2L));
        assertFalse(candidates.openEnrollment(981001,process,deadline,2L));
        assertNull(candidates.publishedSelection(981002,process,false,false));
    }
}
