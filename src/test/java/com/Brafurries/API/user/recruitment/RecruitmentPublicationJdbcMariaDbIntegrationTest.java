package com.Brafurries.API.user.recruitment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.Brafurries.API.user.recruitment.RecruitmentPublicationDtos.*;
import static com.Brafurries.API.user.recruitment.RecruitmentStageEditorDtos.*;
import static com.Brafurries.API.user.recruitment.RecruitmentConfigurationService.*;
import com.Brafurries.API.entity.community.Community;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.user.CommunityAuthorizationService;
import com.Brafurries.API.user.CommunityCapability;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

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

/**
 * Real MariaDB publication safety, with no shared datasource.
 * Baseline + Database #12 + #13 are pinned by CI.
 */
@EnabledIfEnvironmentVariable(named = "BRF_RECRUITMENT_JDBC_INTEGRATION", matches = "true")
@Testcontainers
@DataJpaTest
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.open-in-view=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({RecruitmentDraftRepository.class, RecruitmentPublicationRepository.class})
class RecruitmentPublicationJdbcMariaDbIntegrationTest {
    @Container
    @ServiceConnection
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_recruitment_publication")
        .withUsername("brf_recruitment_synthetic")
        .withPassword("brf_recruitment_synthetic_only")
        .withInitScript("recruitment_schema.sql");

    @Autowired JdbcTemplate jdbc;
    @Autowired RecruitmentDraftRepository drafts;
    @Autowired RecruitmentPublicationRepository publication;
    @Autowired PlatformTransactionManager transactionManager;

    @BeforeEach
    void setup() {
        jdbc.update("INSERT INTO users (id,username) VALUES (981001,'publisher-actor')");
        jdbc.update("INSERT INTO communities (id,name,owner_user_id) VALUES "
            + "(981001,'Tenant A',981001),(981002,'Tenant B',981001)");
    }

    private long createDraft(Integer communityId) {
        long process = drafts.create(communityId, 981001, "Selection", null);
        jdbc.update("UPDATE recruitment_process_versions SET eligibility_rules_json=? "
            + "WHERE community_id=? AND process_id=?",
            "{\"minMembershipDays\":30,\"requireVip\":false,\"requirePartner\":false}",
            communityId, process);
        return process;
    }

    @Test
    void consolidatedSaveRollsBackFirstWriteWhenLaterValidationFails() {
        // End the test-managed transaction so each facade invocation owns its
        // actual commit/rollback. Dedicated fixtures cannot collide with other tests.
        TestTransaction.flagForRollback();
        TestTransaction.end();
        int tenant=982101;
        long process=new TransactionTemplate(transactionManager).execute(status -> {
            jdbc.update("INSERT INTO users (id,username) VALUES (982101,'atomic-editor')");
            jdbc.update("INSERT INTO communities (id,name,owner_user_id) VALUES (982101,'Atomic tenant',982101)");
            return drafts.create(tenant,tenant,"Atomic selection",null);
        });
        var mapper=new ObjectMapper();
        var gate=new RecruitmentFeatureGate(true,tenant);
        var authorization=mock(CommunityAuthorizationService.class);
        var audits=mock(CommunityAuditLogRepository.class);
        var community=new Community(); community.setId(tenant);
        var user=new User(); user.setId(tenant);
        when(authorization.requireCapability(null,tenant,CommunityCapability.RECRUITMENT_MANAGE_PROCESSES))
            .thenReturn(new CommunityAuthorizationService.CommunityAccessContext(community,user,false,false,true,
                Set.of(CommunityCapability.RECRUITMENT_MANAGE_PROCESSES),List.of(),Map.of(),Set.of()));
        var realPublication=new RecruitmentPublicationService(gate,authorization,publication,new RecruitmentFormValidator(),
            audits,mapper,new RecruitmentEligibilityService(jdbc));
        var stageRepo=new RecruitmentStageEditorRepository(jdbc,mapper);
        var realStages=new RecruitmentStageEditorService(gate,authorization,drafts,stageRepo,new RecruitmentFormValidator(),audits);
        var decisionService=mock(RecruitmentDecisionPolicyService.class);
        var target=new RecruitmentConfigurationService(realPublication,realStages,decisionService,
            mock(RecruitmentCandidateAttemptService.class),mock(RecruitmentObjectiveGradeService.class));
        var proxy=new ProxyFactory(target);
        proxy.addAdvice(new TransactionInterceptor(transactionManager,new AnnotationTransactionAttributeSource()));
        var service=(RecruitmentConfigurationService)proxy.getProxy();

        var rules=new EligibilityRules(30,"ANY",List.of(),false,0,List.of());
        assertThrows(ResponseStatusException.class,()->service.saveProcess(null,tenant,process,
            new ProcessConfiguration(0L,rules,"curto")));
        assertEquals(0L,publication.findProcess(tenant,process).revision());
        assertNull(publication.drafts(tenant,process).get(0).eligibilityJson());
        assertNull(publication.drafts(tenant,process).get(0).termsJson());
        var saved=service.saveProcess(null,tenant,process,new ProcessConfiguration(0L,rules,"Termos completos para inscrição"));
        assertEquals(2L,saved.draftRevision());
        assertTrue(publication.drafts(tenant,process).get(0).eligibilityJson().contains("30"));

        var stage=new TransactionTemplate(transactionManager).execute(status ->
            drafts.appendDraftStage(tenant,process,"Original","Original",RecruitmentDraftDtos.StageType.ANALYSIS,2L));
        var definition=new SaveStageRequest("Alterado","Alterado",RecruitmentDraftDtos.StageType.ANALYSIS,null,null,3L);
        var decision=RecruitmentDecisionPolicy.parse(mapper,null);
        when(decisionService.update(org.mockito.ArgumentMatchers.isNull(),org.mockito.ArgumentMatchers.eq(tenant),
            org.mockito.ArgumentMatchers.eq(process),org.mockito.ArgumentMatchers.eq(stage.id()),org.mockito.ArgumentMatchers.any()))
            .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST));
        assertThrows(ResponseStatusException.class,()->service.saveStage(null,tenant,process,stage.id(),
            new StageConfiguration(definition,decision,null,null)));
        assertEquals("Original",stageRepo.find(tenant,process,stage.id()).internalName());
        assertEquals(3L,publication.findProcess(tenant,process).revision());
    }

    @Test
    void publishedVersionIsFrozenWhileIntakeStaysClosedAndPrivate() {
        long process = createDraft(981001);
        var before = publication.lockProcess(981001, process);
        assertNotNull(before);
        assertEquals("DRAFT", before.status());
        long version = publication.drafts(981001, process).get(0).id();
        assertTrue(publication.publish(981001, process, version, 0L));

        assertEquals("ACTIVE", publication.findProcess(981001, process).status());
        assertEquals(1L, publication.findProcess(981001, process).revision());
        assertTrue(publication.drafts(981001, process).isEmpty());
        String statuses = jdbc.queryForObject(
            "SELECT CONCAT(status,':',visibility,':',enrollment_status) "
                + "FROM recruitment_processes WHERE community_id=? AND id=?",
            String.class, 981001, process
        );
        assertEquals("ACTIVE:PRIVATE:CLOSED", statuses);
        String versionStatus = jdbc.queryForObject(
            "SELECT status FROM recruitment_process_versions "
                + "WHERE community_id=? AND process_id=? AND id=?",
            String.class, 981001, process, version
        );
        assertEquals("PUBLISHED", versionStatus);
        assertFalse(drafts.updateDraft(981001, process, "Illegal", null, 1L));
    }

    @Test
    void readsPublishedConfigurationWithoutCrossTenantAccess() {
        long process = createDraft(981001);
        long version = publication.drafts(981001, process).get(0).id();
        assertNull(publication.publishedConfiguration(981001, process));
        assertTrue(publication.updateTerms(981001, process, version, 0L,
            "{\"text\":\"Termos congelados da seleção\"}"));
        assertTrue(publication.publish(981001, process, version, 1L));

        var config = publication.publishedConfiguration(981001, process);
        assertNotNull(config);
        assertEquals(version, config.id());
        assertEquals(1, config.versionNumber());
        assertTrue(config.eligibilityJson().contains("30"));
        assertTrue(config.termsJson().contains("Termos congelados"));
        assertNull(config.enrollmentStartsAt());
        assertNull(config.enrollmentEndsAt());
        assertNull(publication.publishedConfiguration(981002, process));
        assertFalse(publication.updateTerms(981001, process, version, 2L, "{}"));
    }

    @Test
    void staleRevisionCannotOverwriteEligibilityAndDifferentTenantsStayIsolated() {
        long processA = createDraft(981001);
        long processB = createDraft(981002);
        long versionA = publication.drafts(981001, processA).get(0).id();
        long versionB = publication.drafts(981002, processB).get(0).id();
        assertFalse(publication.updateEligibility(981002, processA, versionA, 0L, "{}"));
        assertTrue(publication.updateEligibility(981001, processA, versionA, 0L,
            "{\"minMembershipDays\":90,\"requireVip\":true,\"requirePartner\":false}"));
        assertFalse(publication.updateEligibility(981001, processA, versionA, 0L, "{}"));
        assertEquals(1L, publication.findProcess(981001, processA).revision());
        assertEquals(0L, publication.findProcess(981002, processB).revision());
        assertEquals(0L, publication.findProcess(981001, processB) == null ? 0L : -1L);
        assertEquals(1, publication.drafts(981002, processB).size());
        assertEquals(versionB, publication.drafts(981002, processB).get(0).id());
    }
}
