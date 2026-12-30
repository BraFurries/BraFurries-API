package com.Brafurries.API.creatorstudio;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real Creator Studio SQL against the Database-owned migration chain at an exact
 * reviewed SHA. PR CI generates the init script from the canonical baseline
 * and actual Database migrations. The database is private to this disposable
 * Testcontainers instance. No SMTP/Zoho requests or production connections.
 */
@EnabledIfEnvironmentVariable(named = "BRF_CREATOR_STUDIO_JDBC_INTEGRATION", matches = "true")
@Testcontainers
class CreatorStudioMariaDbIntegrationTest {
    private static final int ARTIST_A = 992001;
    private static final int ARTIST_B = 992002;
    private static final int PLATFORM_OWNER = 992003;
    private static final String TEST_SECRET = "synthetic-cpaas-hmac-only-for-disposable-ci";

    @Container
    static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_creator_disposable")
        .withUsername("brf_creator_synthetic")
        .withPassword("brf_creator_synthetic_password")
        .withInitScript("creator_studio_integration_schema.sql");

    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;

    @BeforeEach
    void resetAndSeed() {
        var datasource = new DriverManagerDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword());
        jdbc = new JdbcTemplate(datasource);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(datasource));

        // Only synthetic fixtures in a brand-new ephemeral MariaDB container.
        jdbc.update("DELETE FROM creator_studio_retention_notices");
        jdbc.update("DELETE FROM creator_studio_retention_holds");
        jdbc.update("DELETE FROM creator_studio_activity");
        jdbc.update("DELETE FROM creator_studio_reference_links");
        jdbc.update("DELETE FROM creator_studio_commission_steps");
        jdbc.update("DELETE FROM creator_studio_client_notes");
        jdbc.update("DELETE FROM creator_studio_order_sharing");
        jdbc.update("DELETE FROM creator_studio_client_accounts");
        jdbc.update("DELETE FROM creator_studio_client_codes");
        jdbc.update("DELETE FROM creator_studio_sharing_defaults");
        jdbc.update("DELETE FROM creator_studio_subscriptions");
        jdbc.update("DELETE FROM creator_studio_pending_notices");
        jdbc.update("DELETE FROM creator_studio_discord_notices");
        jdbc.update("DELETE FROM creator_studio_public_queues");
        jdbc.update("DELETE FROM creator_studio_commissions");
        jdbc.update("DELETE FROM creator_studio_queues");
        jdbc.update("DELETE FROM users WHERE id IN (992001,992002,992003)");
        jdbc.update("""
            INSERT INTO users(id,username,email,email_verified_at)
            VALUES
              (992001,'ci-creator-a','artist-a@example.invalid',UTC_TIMESTAMP(6)),
              (992002,'ci-creator-b','artist-b@example.invalid',UTC_TIMESTAMP(6)),
              (992003,'ci-creator-owner','owner@example.invalid',UTC_TIMESTAMP(6))
            """);
    }

    private long completedCommission(int owner, String title) {
        jdbc.update("""
            INSERT INTO creator_studio_commissions
                (owner_user_id,title,client_name,requested_on,status,completed_at)
            VALUES (?,?,'Synthetic client',DATE_SUB(UTC_DATE(),INTERVAL 480 DAY),
                    'COMPLETED',DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 15 MONTH))
            """, owner, title);
        return jdbc.queryForObject(
            "SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND title=?",
            Long.class, owner, title);
    }

    private long notice(int owner, long commission, String kind,
                        String status, boolean confirmed, String ref) {
        if (confirmed) {
            jdbc.update("""
                INSERT INTO creator_studio_retention_notices
                    (owner_user_id,commission_id,completed_at,notice_kind,status,
                     sent_at,recipient_email,delivery_state,delivery_provider,
                     delivery_event_ref,delivery_evidence_at)
                SELECT c.owner_user_id,c.id,c.completed_at,?,'SENT',
                       UTC_TIMESTAMP(6),u.email,'SERVER_ACCEPTED','CI_SYNTHETIC',?,
                       UTC_TIMESTAMP(6)
                  FROM creator_studio_commissions c
                  JOIN users u ON u.id=c.owner_user_id
                 WHERE c.id=? AND c.owner_user_id=?
                """, kind, ref, commission, owner);
        } else if ("SENT".equals(status)) {
            jdbc.update("""
                INSERT INTO creator_studio_retention_notices
                    (owner_user_id,commission_id,completed_at,notice_kind,status,
                     sent_at,recipient_email)
                SELECT c.owner_user_id,c.id,c.completed_at,?,'SENT',
                       UTC_TIMESTAMP(6),u.email
                  FROM creator_studio_commissions c
                  JOIN users u ON u.id=c.owner_user_id
                 WHERE c.id=? AND c.owner_user_id=?
                """, kind, commission, owner);
        } else {
            jdbc.update("""
                INSERT INTO creator_studio_retention_notices
                    (owner_user_id,commission_id,completed_at,notice_kind,status)
                SELECT owner_user_id,id,completed_at,?,?
                  FROM creator_studio_commissions
                 WHERE id=? AND owner_user_id=?
                """, kind, status, commission, owner);
        }
        return jdbc.queryForObject("""
            SELECT id FROM creator_studio_retention_notices
             WHERE owner_user_id=? AND commission_id=? AND notice_kind=?
            """, Long.class, owner, commission, kind);
    }

    private Authentication platformAuthentication(PlatformAuthorizationService identity) {
        Authentication authentication = mock(Authentication.class);
        User owner = new User();
        owner.setId(PLATFORM_OWNER);
        when(identity.requireOwner(authentication)).thenReturn(owner);
        return authentication;
    }

    @Test
    void realCompositeForeignKeysIsolateArtistsAndReportsUseCurrentEpochOnly() {
        long first = completedCommission(ARTIST_A, "Alpha");
        long second = completedCommission(ARTIST_B, "Beta");

        assertThrows(DataIntegrityViolationException.class, () ->
            jdbc.update("""
                INSERT INTO creator_studio_reference_links
                    (owner_user_id,commission_id,label,url,position)
                VALUES (?,?,?,?,1)
                """, ARTIST_A, second, "Not mine", "https://example.invalid/", 1));

        notice(ARTIST_A, first, "D30", "PENDING", false, null);
        notice(ARTIST_B, second, "D30", "SENT", false, null);
        PlatformAuthorizationService identity = mock(PlatformAuthorizationService.class);
        Authentication authentication = platformAuthentication(identity);

        var health = new CreatorStudioRetentionHealthService(identity, jdbc).inspect(authentication);
        assertEquals(2, health.totalNotices());
        assertEquals(1, health.pending());
        assertEquals(1, health.smtpUnconfirmed());
        assertEquals(0, health.providerConfirmed());

        var report = new CreatorStudioRetentionDryRunService(identity, jdbc).inspect(authentication);
        assertEquals(2, report.expiredCommissions());
        assertEquals(1, report.blockedByMissingD30());
        assertEquals(1, report.blockedByMissingD7());

        // An old completion epoch must not enter a current-epoch health tally.
        jdbc.update("""
            UPDATE creator_studio_commissions
               SET completed_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 14 MONTH)
             WHERE id=? AND owner_user_id=?
            """, first, ARTIST_A);
        assertEquals(1, new CreatorStudioRetentionHealthService(identity, jdbc)
            .inspect(authentication).totalNotices());

        jdbc.update("""
            UPDATE creator_studio_commissions
               SET status='PAUSED',completed_at=NULL
             WHERE id=? AND owner_user_id=?
            """, second, ARTIST_B);
        assertEquals(0, new CreatorStudioRetentionHealthService(identity, jdbc)
            .inspect(authentication).totalNotices());
    }

    @Test
    void purgeRequiresTwoIndependentDeliveryConfirmationsAndPreservesOtherOwner() {
        long unsafe = completedCommission(ARTIST_A, "No provider evidence");
        long eligible = completedCommission(ARTIST_B, "Both confirmed");
        notice(ARTIST_A, unsafe, "D30", "SENT", false, null);
        notice(ARTIST_A, unsafe, "D7", "SENT", false, null);
        notice(ARTIST_B, eligible, "D30", "SENT", true, "synthetic-b-30");
        notice(ARTIST_B, eligible, "D7", "SENT", true, "synthetic-b-7");

        for (int owner : new int[] {ARTIST_A, ARTIST_B}) jdbc.update("""
            INSERT INTO creator_studio_client_notes(owner_user_id,client_name,notes)
            VALUES (?,'Synthetic client','Private note')
            """, owner);

        jdbc.update("""
            INSERT INTO creator_studio_order_sharing(commission_id,owner_user_id,link_token,link_created_at)
            SELECT id,owner_user_id,REPEAT('a',64),UTC_TIMESTAMP(6) FROM creator_studio_commissions WHERE id=?
            """, eligible);
        jdbc.update("""
            INSERT INTO creator_studio_pending_notices(commission_id,owner_user_id,before_status,due_at)
            SELECT id,owner_user_id,'IN_PROGRESS',UTC_TIMESTAMP(6) FROM creator_studio_commissions WHERE id=?
            """, eligible);
        CreatorStudioRetentionPurgeWorker worker = new CreatorStudioRetentionPurgeWorker(jdbc);
        assertFalse(Boolean.TRUE.equals(
            transactions.execute(t -> worker.purgeEligibleCommission(unsafe))));
        assertTrue(Boolean.TRUE.equals(
            transactions.execute(t -> worker.purgeEligibleCommission(eligible))));
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM creator_studio_commissions WHERE id=? AND owner_user_id=?",
            Integer.class, unsafe, ARTIST_A));
        assertEquals(0, jdbc.queryForObject(
            "SELECT COUNT(*) FROM creator_studio_commissions WHERE id=? AND owner_user_id=?",
            Integer.class, eligible, ARTIST_B));
        assertEquals(List.of(ARTIST_A), jdbc.queryForList(
            "SELECT owner_user_id FROM creator_studio_client_notes", Integer.class));
        assertEquals(2, jdbc.queryForObject(
            "SELECT COUNT(*) FROM creator_studio_retention_notices WHERE owner_user_id=?",
            Integer.class, ARTIST_A));
    }

    @Test
    void legalHoldAndBouncesBlockPurgeDespiteTwoAcceptedReminders() {
        long held = completedCommission(ARTIST_A, "Legal hold");
        notice(ARTIST_A, held, "D30", "SENT", true, "hold-30");
        notice(ARTIST_A, held, "D7", "SENT", true, "hold-7");
        jdbc.update("""
            INSERT INTO creator_studio_retention_holds
                (owner_user_id,commission_id,active,category,reason,
                 created_by_user_id,updated_by_user_id)
            VALUES (?, ?,1,'DISPUTE','Synthetic legal hold',?,?)
            """, ARTIST_A, held, PLATFORM_OWNER, PLATFORM_OWNER);
        var worker = new CreatorStudioRetentionPurgeWorker(jdbc);
        assertFalse(Boolean.TRUE.equals(
            transactions.execute(t -> worker.purgeEligibleCommission(held))));
        jdbc.update("""
            UPDATE creator_studio_retention_holds
               SET active=0 WHERE owner_user_id=? AND commission_id=?
            """, ARTIST_A, held);
        jdbc.update("""
            UPDATE creator_studio_retention_notices
               SET delivery_state='BOUNCED',delivery_evidence_at=NULL
             WHERE owner_user_id=? AND commission_id=? AND notice_kind='D7'
            """, ARTIST_A, held);
        assertFalse(Boolean.TRUE.equals(
            transactions.execute(t -> worker.purgeEligibleCommission(held))));
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM creator_studio_commissions WHERE id=?", Integer.class, held));
    }

    @Test
    void signedSyntheticCpaasEventsRecordAndDoNotReverseBounce() throws Exception {
        long commission = completedCommission(ARTIST_A, "Synthetic webhook");
        long id = notice(ARTIST_A, commission, "D30", "SENT", false, null);
        var webhook = new CreatorStudioZohoCpaasWebhookController(
            jdbc, new ObjectMapper(), TEST_SECRET, "ci-agent");

        String delivered = event(id, "delivered", "event-delivered-ci");
        assertEquals(HttpStatus.OK, transactions.execute(t ->
            webhook.event(signature(delivered), delivered.getBytes(StandardCharsets.UTF_8))
        ).getStatusCode());
        assertEquals("SERVER_ACCEPTED", jdbc.queryForObject(
            "SELECT delivery_state FROM creator_studio_retention_notices WHERE id=?",
            String.class, id));

        String bounce = event(id, "hardbounce", "event-bounce-ci");
        transactions.execute(t ->
            webhook.event(signature(bounce), bounce.getBytes(StandardCharsets.UTF_8)));
        assertEquals("BOUNCED", jdbc.queryForObject(
            "SELECT delivery_state FROM creator_studio_retention_notices WHERE id=?",
            String.class, id));
        String late = event(id, "delivered", "event-late-ci");
        transactions.execute(t ->
            webhook.event(signature(late), late.getBytes(StandardCharsets.UTF_8)));
        assertEquals("BOUNCED", jdbc.queryForObject(
            "SELECT delivery_state FROM creator_studio_retention_notices WHERE id=?",
            String.class, id));

        String tampered = event(id, "delivered", "event-tamper-ci");
        var bad = assertThrows(ResponseStatusException.class, () ->
            transactions.execute(t ->
                webhook.event(signature(tampered), (tampered + " ").getBytes(StandardCharsets.UTF_8))));
        assertEquals(HttpStatus.FORBIDDEN, bad.getStatusCode());
    }

    @Test
    void clientsReferencesAndSearchStayInsideTheArtistAndNotesFollowTheOrders() {
        CreatorStudioAccessService access = mock(CreatorStudioAccessService.class);
        Authentication artist = mock(Authentication.class);
        Authentication outsider = mock(Authentication.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        when(access.requirePro(outsider)).thenReturn(ARTIST_B);
        var commissions = new CreatorStudioCommissionService(access, jdbc);
        var library = new CreatorStudioLibraryService(access, jdbc);
        var references = new CreatorStudioReferenceService(access, jdbc);
        var today = java.time.LocalDate.of(2026, 12, 30);

        transactions.executeWithoutResult(tx -> {
            long first = commissions.create(artist, new CreatorStudioCommissionDtos.SaveCommission(
                "Ref sheet 100%", "Duda", null, null, today.minusDays(9), null, null)).id();
            long second = commissions.create(artist, new CreatorStudioCommissionDtos.SaveCommission(
                "Badge", "duda ", null, null, today, null, null)).id();
            long other = commissions.create(artist, new CreatorStudioCommissionDtos.SaveCommission(
                "Icone", "Teo", null, null, today.minusDays(20), null, null)).id();
            long foreign = commissions.create(outsider, new CreatorStudioCommissionDtos.SaveCommission(
                "Badge", "Duda", null, null, today, null, null)).id();
            commissions.changeStatus(artist, first, new CreatorStudioCommissionDtos.ChangeStatus(
                CreatorStudioCommissionDtos.Status.COMPLETED));

            // Same client whatever the letter case; another artist's Duda is someone else.
            var clients = library.clients(artist, "", CreatorStudioLibraryDtos.ClientSort.RECENT, 1, 24);
            assertEquals(2, clients.total());
            assertEquals(2, clients.items().size());
            assertEquals(second, clients.items().get(0).orderId());
            assertEquals(2, clients.items().get(0).totalOrders());
            assertEquals(1, clients.items().get(0).openOrders());
            assertEquals(today.minusDays(9), clients.items().get(0).firstRequestedOn());
            // Most orders first, but an exact name beats both orders.
            long newest = commissions.create(artist, new CreatorStudioCommissionDtos.SaveCommission(
                "Sticker", "Maria Duda", null, null, today.plusDays(1), null, null)).id();
            var frequent = CreatorStudioLibraryDtos.ClientSort.FREQUENT;
            assertEquals(List.of(second, newest, other), library.clients(artist, "", frequent, 1, 24)
                .items().stream().map(CreatorStudioLibraryDtos.Client::orderId).toList());
            assertEquals(second, library.clients(artist, "DUDA", CreatorStudioLibraryDtos.ClientSort.RECENT, 1, 24)
                .items().get(0).orderId());
            jdbc.update("DELETE FROM creator_studio_commission_steps WHERE commission_id=?", newest);
            jdbc.update("DELETE FROM creator_studio_commissions WHERE id=?", newest);
            assertEquals(List.of(second, first), library.client(artist, first).orders().stream()
                .map(CreatorStudioCommissionDtos.Commission::id).toList());
            assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> library.client(artist, foreign)).getStatusCode());

            var notes = new CreatorStudioLibraryDtos.SaveClientNotes(" Prefere tons frios ");
            assertEquals("Prefere tons frios", library.saveNotes(artist, first, notes).client().notes());
            assertEquals("Prefere tons frios", library.client(artist, second).client().notes());
            assertNull(library.client(outsider, foreign).client().notes());
            assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> library.saveNotes(outsider, first, notes)).getStatusCode());

            // Wildcards are plain text.
            assertEquals(List.of(first), library.search(artist, "100%").orders().stream()
                .map(CreatorStudioCommissionDtos.Commission::id).toList());
            assertTrue(library.search(artist, "_").orders().isEmpty());
            assertEquals(2, library.search(artist, "DUDA").orders().size());
            assertEquals(1, library.search(artist, "DUDA").clients().size());

            references.create(artist, first,
                new CreatorStudioDetailsDtos.ReferenceDraft("Pose", "https://example.invalid/pose"));
            references.create(outsider, foreign,
                new CreatorStudioDetailsDtos.ReferenceDraft("Pose", "https://example.invalid/pose"));
            var links = library.references(artist, "duda", 1, 24);
            assertEquals(1, links.total());
            assertEquals("Ref sheet 100%", links.items().get(0).commissionTitle());
            assertEquals(0, library.references(artist, "nada", 1, 24).total());

            // One renamed order leaves the note; the last one takes it along.
            commissions.update(artist, first, new CreatorStudioCommissionDtos.SaveCommission(
                "Ref sheet", "Teo", null, null, today, null, null));
            assertNull(library.client(artist, first).client().notes());
            library.saveNotes(artist, other, new CreatorStudioLibraryDtos.SaveClientNotes("Paga adiantado"));
            commissions.update(artist, second, new CreatorStudioCommissionDtos.SaveCommission(
                "Badge", "Teo", null, null, today, null, null));
            assertEquals("Paga adiantado\nPrefere tons frios", library.client(artist, second).client().notes());
            assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM creator_studio_client_notes WHERE owner_user_id=?", Integer.class, ARTIST_A));
            assertNull(library.saveNotes(artist, second,
                new CreatorStudioLibraryDtos.SaveClientNotes("  ")).client().notes());
        });
    }

    @Test
    void startIsRecordedOnceAndNeverGuessedForOlderOrders() {
        CreatorStudioAccessService access = mock(CreatorStudioAccessService.class);
        Authentication artist = mock(Authentication.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        var commissions = new CreatorStudioCommissionService(access, jdbc);
        java.util.function.BiFunction<Long, CreatorStudioCommissionDtos.Status, java.time.LocalDateTime> change =
            (id, status) -> commissions.changeStatus(artist, id,
                new CreatorStudioCommissionDtos.ChangeStatus(status)).startedAtUtc();

        transactions.executeWithoutResult(tx -> {
            long id = commissions.create(artist, new CreatorStudioCommissionDtos.SaveCommission(
                "Sketch", "Teo", null, null, java.time.LocalDate.now(), null, null)).id();
            assertNull(commissions.find(artist, id).startedAtUtc());
            var started = change.apply(id, CreatorStudioCommissionDtos.Status.IN_PROGRESS);
            assertNotNull(started);
            assertEquals(started, change.apply(id, CreatorStudioCommissionDtos.Status.PAUSED));
            assertEquals(started, change.apply(id, CreatorStudioCommissionDtos.Status.IN_PROGRESS));
            assertEquals(started, change.apply(id, CreatorStudioCommissionDtos.Status.COMPLETED));
            assertNull(change.apply(id, CreatorStudioCommissionDtos.Status.QUEUED));

            // Already under way before starts were recorded.
            jdbc.update("""
                UPDATE creator_studio_commissions
                   SET status='PAUSED',created_at='2026-12-01 00:00:00' WHERE id=?
                """, id);
            assertNull(change.apply(id, CreatorStudioCommissionDtos.Status.IN_PROGRESS));
            // Waiting for the client before any work, on a newer order.
            jdbc.update("""
                UPDATE creator_studio_commissions
                   SET status='WAITING',created_at='2027-02-01 00:00:00' WHERE id=?
                """, id);
            assertNotNull(change.apply(id, CreatorStudioCommissionDtos.Status.IN_PROGRESS));
        });
    }

    @Test
    void paceReadsOnlyTheArtistsRecentDeliveriesInBrazilianDays() {
        CreatorStudioAccessService access = mock(CreatorStudioAccessService.class);
        Authentication artist = mock(Authentication.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        completedCommission(ARTIST_A, "Older than a year");
        long recent = completedCommission(ARTIST_A, "Recent");
        long foreign = completedCommission(ARTIST_B, "Someone else's");
        // 01:30 UTC is still the previous evening in Brazil: on time by one day.
        jdbc.update("""
            UPDATE creator_studio_commissions
               SET completed_at=TIMESTAMP(UTC_DATE(),'01:30:00'),
                   started_at=TIMESTAMP(DATE_SUB(UTC_DATE(),INTERVAL 3 DAY),'15:00:00'),
                   requested_on=DATE_SUB(UTC_DATE(),INTERVAL 8 DAY),
                   due_on=DATE_SUB(UTC_DATE(),INTERVAL 1 DAY)
             WHERE id IN (?,?)
            """, recent, foreign);
        jdbc.update("""
            INSERT INTO creator_studio_commissions(owner_user_id,title,client_name,requested_on)
            VALUES (?,'Open','synthetic CLIENT',DATE_SUB(UTC_DATE(),INTERVAL 1 DAY)),
                   (?,'Other client','Once',DATE_SUB(UTC_DATE(),INTERVAL 1 DAY))
            """, ARTIST_A, ARTIST_A);
        var service = new CreatorStudioPaceService(access, jdbc);
        var pace = service.pace(artist, 3);
        assertEquals(3, pace.orders());
        assertEquals(1, pace.deliveries());
        assertEquals(new CreatorStudioPaceService.OnTime(1, 1), pace.onTime());
        // The old order counts to know that this client came back.
        assertEquals(2, pace.clients().total());
        assertEquals(1, pace.clients().returning());
        assertEquals(1, pace.clients().top().size());
        assertEquals("synthetic client", pace.clients().top().get(0).name().toLowerCase());
        assertEquals(2, pace.clients().top().get(0).orders());
        assertEquals(1, pace.types().size());
        assertNull(pace.types().get(0).artTypeId());
        assertEquals(new CreatorStudioPaceService.Duration(7, 1), pace.types().get(0).sinceRequest());
        assertEquals(new CreatorStudioPaceService.Duration(2, 1), pace.types().get(0).sinceStart());
        assertEquals(3, pace.months().size());
        assertThrows(ResponseStatusException.class, () -> service.pace(artist, 13));
    }

    @Test
    void processBoardMovementAndProvenanceUseRealArtistScopedMariaDbSnapshots() {
        CreatorStudioAccessService access = mock(CreatorStudioAccessService.class);
        Authentication artist = mock(Authentication.class);
        Authentication outsider = mock(Authentication.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        when(access.requirePro(outsider)).thenReturn(ARTIST_B);
        var commissions = new CreatorStudioCommissionService(access, jdbc);
        var steps = new CreatorStudioStepService(access, jdbc);

        transactions.execute(tx -> {
            jdbc.update("""
                INSERT INTO creator_studio_workflows(owner_user_id,name,is_default)
                VALUES (?,'CI - Ícones',0)
                """, ARTIST_A);
            long workflowId = jdbc.queryForObject("""
                SELECT id FROM creator_studio_workflows
                 WHERE owner_user_id=? AND name='CI - Ícones'
                """, Long.class, ARTIST_A);
            jdbc.update("""
                INSERT INTO creator_studio_stage_definitions(owner_user_id,name)
                VALUES (?,'CI - Rascunho')
                """, ARTIST_A);
            long stageId = jdbc.queryForObject("""
                SELECT id FROM creator_studio_stage_definitions
                 WHERE owner_user_id=? AND name='CI - Rascunho'
                """, Long.class, ARTIST_A);
            jdbc.update("""
                INSERT INTO creator_studio_workflow_steps
                  (owner_user_id,workflow_id,stage_definition_id,name,position)
                VALUES (?, ?, ?, 'CI - Rascunho', 0),
                       (?, ?, NULL, 'CI - Pintura', 1)
                """, ARTIST_A, workflowId, stageId, ARTIST_A, workflowId);

            var order = commissions.create(artist,
                new CreatorStudioCommissionDtos.SaveCommission(
                    "Ícone de teste", "Cliente sintético", null, null,
                    java.time.LocalDate.of(2026,11,18), null, null, workflowId));
            assertEquals(workflowId, order.sourceWorkflowId());
            assertEquals(Integer.valueOf(0), order.currentStagePosition());
            assertEquals(stageId, order.currentStageDefinitionId());
            assertEquals(Integer.valueOf(2), order.totalSteps());
            assertEquals(Integer.valueOf(0), order.completedSteps());
            assertEquals(1, commissions.filteredList(
                artist, null, 1, 12, workflowId, null, false).total());
            assertEquals(1, commissions.filteredList(
                artist, null, 1, 12, null, stageId, false).total());

            var original = steps.list(artist, order.id());
            assertEquals(2, original.size());
            commissions.changeStatus(artist, order.id(),
                new CreatorStudioCommissionDtos.ChangeStatus(
                    CreatorStudioCommissionDtos.Status.PAUSED));
            steps.moveToStep(artist, order.id(), original.get(1).id());
            var updated = steps.list(artist, order.id());
            assertEquals(CreatorStudioProductionDtos.StepStatus.DONE,
                updated.get(0).status());
            assertEquals(CreatorStudioProductionDtos.StepStatus.IN_PROGRESS,
                updated.get(1).status());
            assertEquals(CreatorStudioCommissionDtos.Status.PAUSED,
                commissions.find(artist, order.id()).status());
            assertEquals(Integer.valueOf(1),
                commissions.find(artist, order.id()).currentStagePosition());
            assertEquals(Integer.valueOf(1),
                commissions.find(artist, order.id()).completedSteps());
            assertEquals(0, commissions.filteredList(
                artist, null, 1, 12, null, stageId, false).total());
            steps.moveToStep(artist, order.id(), original.get(0).id());
            assertEquals(CreatorStudioProductionDtos.StepStatus.PENDING,
                steps.list(artist, order.id()).get(1).status());

            assertEquals(HttpStatus.NOT_FOUND, assertThrows(
                ResponseStatusException.class,
                () -> steps.moveToStep(outsider, order.id(), original.get(0).id()))
                .getStatusCode());
            assertEquals(0, commissions.filteredList(
                outsider, null, 1, 12, workflowId, null, false).total());

            // An existing, empty legacy commission can explicitly import a
            // personal workflow; only this real import sets its provenance.
            var empty = commissions.create(artist,
                new CreatorStudioCommissionDtos.SaveCommission(
                    "Pedido existente", "Cliente sintético", null, null,
                    java.time.LocalDate.of(2026,11,18), null, null, null));
            assertNull(empty.sourceWorkflowId());
            steps.importWorkflow(artist, empty.id(), workflowId);
            assertEquals(workflowId, commissions.find(artist, empty.id()).sourceWorkflowId());
            tx.setRollbackOnly();
            return null;
        });
    }

    @Test
    void platformStarterCanBeImportedAndEditedWithoutRewritingArtistPrivateCopy() {
        var access = mock(CreatorStudioAccessService.class);
        var platform = mock(PlatformAuthorizationService.class);
        Authentication artistAuthentication = mock(Authentication.class);
        Authentication adminAuthentication = mock(Authentication.class);
        when(access.requirePro(artistAuthentication)).thenReturn(ARTIST_A);
        User owner = new User();
        owner.setId(PLATFORM_OWNER);
        when(platform.requireOwner(adminAuthentication)).thenReturn(owner);

        var catalog = new CreatorStudioCatalogService(access, jdbc);
        var library = new CreatorStudioGlobalWorkflowService(access, platform, catalog, jdbc);
        transactions.execute(tx -> {
            var published = library.published(artistAuthentication);
            assertEquals(1, published.size());
            var starter = published.get(0);
            assertEquals("Processo básico", starter.name());
            assertEquals(5, starter.steps().size());

            var copied = library.importAsPersonal(artistAuthentication, starter.id(),
                new CreatorStudioGlobalWorkflowService.ImportDraft(true));
            assertEquals(5, copied.steps().size());
            assertTrue(copied.isDefault());
            // Import now links stages to THIS artist's private reusable library.
            assertEquals(5, jdbc.queryForObject("""
                SELECT COUNT(*) FROM creator_studio_workflow_steps
                 WHERE workflow_id=? AND owner_user_id=?
                   AND stage_definition_id IS NOT NULL
                """, Integer.class, copied.id(), ARTIST_A));
            assertEquals(5, jdbc.queryForObject("""
                SELECT COUNT(*) FROM creator_studio_stage_definitions
                 WHERE owner_user_id=?
                """, Integer.class, ARTIST_A));
            assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM creator_studio_workflows
                 WHERE owner_user_id=?
                """, Integer.class, ARTIST_B));

            // Platform edits are only changes to the reusable source.
            library.update(adminAuthentication, starter.id(),
                new CreatorStudioGlobalWorkflowService.GlobalWorkflowDraft(
                    "Processo básico", "Versão atualizada", true,
                    List.of("Novo briefing", "Entrega")));
            assertEquals(5, jdbc.queryForObject("""
                SELECT COUNT(*) FROM creator_studio_workflow_steps
                 WHERE owner_user_id=? AND workflow_id=?
                """, Integer.class, ARTIST_A, copied.id()));
            assertEquals("Alinhamento do pedido", jdbc.queryForObject("""
                SELECT name FROM creator_studio_workflow_steps
                 WHERE owner_user_id=? AND workflow_id=? AND position=0
                """, String.class, ARTIST_A, copied.id()));
            tx.setRollbackOnly(); // Never mutate the seeded global catalog between tests.
            return null;
        });
    }

    private String event(long noticeId, String kind, String eventId) {
        return """
            {"mailagent_key":"ci-agent","webhook_request_id":"%s",
             "event_name":["%s"],"event_message":[{"email_info":{
               "is_smtp_trigger":true,"client_reference":"cs-ret-%d",
               "to":[{"email_address":{"address":"artist-a@example.invalid"}}]}}]}
            """.formatted(eventId, kind, noticeId);
    }

    private String signature(String body) {
        try {
            long timestamp = Instant.now().toEpochMilli();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String encoded = Base64.getEncoder().encodeToString(
                mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
            return "s-algorithm=HmacSHA256;ts=" + timestamp + ";s=" +
                URLEncoder.encode(encoded, StandardCharsets.UTF_8);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("Synthetic CI HMAC unavailable", e);
        }
    }

    @Test
    void calendarPlansRealSnapshotsAndDoesNotCrossOwnersOrChangeProgress() throws Exception {
        var auth = mock(Authentication.class);
        var access = mock(CreatorStudioAccessService.class);
        when(access.requirePro(auth)).thenReturn(ARTIST_A);
        var calendar = new CreatorStudioCalendarService(access,jdbc);
        jdbc.update("""
            INSERT INTO creator_studio_commissions(owner_user_id,title,client_name,requested_on,due_on,status)
            VALUES (?, 'Calendar A','Synthetic','2026-11-01','2026-11-30','PAUSED'),
                   (?, 'Calendar B','Synthetic','2026-11-01','2026-11-30','QUEUED'),
                   (?, 'Simple A','Synthetic','2026-11-02',NULL,'QUEUED')
            """,ARTIST_A,ARTIST_B,ARTIST_A);
        long a=jdbc.queryForObject("SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND title='Calendar A'",Long.class,ARTIST_A);
        long b=jdbc.queryForObject("SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND title='Calendar B'",Long.class,ARTIST_B);
        long simple=jdbc.queryForObject("SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND title='Simple A'",Long.class,ARTIST_A);
        jdbc.update("""
            INSERT INTO creator_studio_commission_steps(owner_user_id,commission_id,name,position,status,notes)
            VALUES (?,?,'Draft',0,'IN_PROGRESS','Keep'),(?,?,'Color',1,'PENDING',NULL),
                   (?,?,'Other',0,'PENDING',NULL)
            """,ARTIST_A,a,ARTIST_A,a,ARTIST_B,b);
        long draft=jdbc.queryForObject("SELECT id FROM creator_studio_commission_steps WHERE commission_id=? AND position=0",Long.class,a);
        long color=jdbc.queryForObject("SELECT id FROM creator_studio_commission_steps WHERE commission_id=? AND position=1",Long.class,a);
        long other=jdbc.queryForObject("SELECT id FROM creator_studio_commission_steps WHERE commission_id=?",Long.class,b);
        var date=java.time.LocalDate.of(2026,11,19);
        var plan=new CreatorStudioCalendarDtos.Plan(date);
        assertEquals(3,calendar.unplanned(auth,1,100).items().size());
        assertTrue(calendar.unplanned(auth,1,1).hasMore());
        transactions.executeWithoutResult(t -> calendar.plan(auth,a,draft,plan));
        transactions.executeWithoutResult(t -> calendar.plan(auth,a,color,new CreatorStudioCalendarDtos.Plan(date.plusDays(1))));
        transactions.executeWithoutResult(t -> calendar.plan(auth,simple,null,plan));
        assertEquals("PAUSED",jdbc.queryForObject("SELECT status FROM creator_studio_commissions WHERE id=?",String.class,a));
        assertEquals("IN_PROGRESS",jdbc.queryForObject("SELECT status FROM creator_studio_commission_steps WHERE id=?",String.class,draft));
        assertEquals("Keep",jdbc.queryForObject("SELECT notes FROM creator_studio_commission_steps WHERE id=?",String.class,draft));
        assertEquals(0,calendar.unplanned(auth,1,100).items().size());
        var month=calendar.calendar(auth,date.withDayOfMonth(1),date.withDayOfMonth(30),1,100);
        assertEquals(4,month.items().size());
        assertTrue(month.items().stream().noneMatch(item->item.commissionId()==b));
        assertEquals(1,month.items().stream().filter(item->item.kind()==CreatorStudioCalendarDtos.Kind.DELIVERY).count());
        assertEquals(2,calendar.calendar(auth,date,date,1,100).items().size());
        assertTrue(calendar.calendar(auth,date,date,1,1).hasMore());
        assertEquals(1,calendar.calendar(auth,date,date,2,1).items().size());
        assertEquals(HttpStatus.NOT_FOUND,assertThrows(ResponseStatusException.class,()->
            transactions.executeWithoutResult(t->calendar.plan(auth,a,other,plan))).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,assertThrows(ResponseStatusException.class,()->
            calendar.commission(auth,b)).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,()->
            transactions.executeWithoutResult(t->calendar.plan(auth,a,null,plan))).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,assertThrows(ResponseStatusException.class,()->
            calendar.calendar(auth,date,date.plusDays(42),1,100)).getStatusCode());
        transactions.executeWithoutResult(t->calendar.plan(auth,a,draft,new CreatorStudioCalendarDtos.Plan(null)));
        assertEquals(1,calendar.unplanned(auth,1,100).items().size());
        jdbc.update("UPDATE creator_studio_commission_steps SET status='DONE' WHERE id=?",color);
        var first=date.withDayOfMonth(1);var last=date.withDayOfMonth(30);
        var all=CreatorStudioCalendarDtos.StatusFilter.ALL;
        var active=CreatorStudioCalendarDtos.StatusFilter.ACTIVE;
        var done=CreatorStudioCalendarDtos.StatusFilter.DONE;
        // A finished step is history; its open commission's delivery and other plans stay active.
        assertEquals(3,calendar.calendar(auth,first,last,1,100,all).items().size());
        assertEquals(3,calendar.calendar(auth,first,last,1,100).items().size());
        assertTrue(calendar.calendar(auth,first,last,1,100,active).items().stream()
            .noneMatch(item->java.util.Objects.equals(item.stepId(),color)));
        assertEquals(2,calendar.calendar(auth,first,last,1,100,active).items().size());
        assertEquals(java.util.List.of(color),calendar.calendar(auth,first,last,1,100,done).items().stream()
            .map(CreatorStudioCalendarDtos.Item::stepId).toList());
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,()->
            transactions.executeWithoutResult(t->calendar.plan(auth,a,color,plan))).getStatusCode());
        assertEquals(date.plusDays(1),calendar.commission(auth,a).stream()
            .filter(item->java.util.Objects.equals(item.stepId(),color)).findFirst().orElseThrow().date());
        // Existing general planning survives adding a snapshot step.
        jdbc.update("INSERT INTO creator_studio_commission_steps(owner_user_id,commission_id,name,position) VALUES (?,?,'New',0)",ARTIST_A,simple);
        assertEquals(2,calendar.commission(auth,simple).size());
        transactions.executeWithoutResult(t->calendar.plan(auth,simple,null,new CreatorStudioCalendarDtos.Plan(null)));
        assertEquals(1,calendar.commission(auth,simple).size());
        jdbc.update("UPDATE creator_studio_commissions SET status='COMPLETED' WHERE id=?",a);
        // A completed commission moves its delivery and every step out of ACTIVE.
        assertEquals(0,calendar.calendar(auth,first,last,1,100,active).items().size());
        var finished=calendar.calendar(auth,first,last,1,100,done).items();
        assertEquals(2,finished.size());
        assertTrue(finished.stream().allMatch(item->item.commissionId()==a));
        assertEquals(1,finished.stream().filter(item->item.kind()==CreatorStudioCalendarDtos.Kind.DELIVERY).count());
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,()->
            transactions.executeWithoutResult(t->calendar.plan(auth,a,draft,plan))).getStatusCode());
        // Missing date fails deserialization instead of silently clearing.
        assertThrows(com.fasterxml.jackson.databind.JsonMappingException.class,()->
            new ObjectMapper().readValue("{}",CreatorStudioCalendarDtos.Plan.class));
        assertNull(new ObjectMapper().readValue("{\"plannedOn\":null}",CreatorStudioCalendarDtos.Plan.class).plannedOn());
    }

    private static HttpStatus refusal(org.junit.jupiter.api.function.Executable action) {
        return (HttpStatus) assertThrows(ResponseStatusException.class, action).getStatusCode();
    }

    private long order(int owner, String title, String client, String requestedOn, String status) {
        jdbc.update("""
            INSERT INTO creator_studio_commissions
                (owner_user_id,title,client_name,description,private_notes,requested_on,due_on,status)
            VALUES (?,?,?,'SEGREDO descrição','SEGREDO anotação',?,'2027-02-10',?)
            """, owner, title, client, requestedOn, status);
        return jdbc.queryForObject("SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND title=?",
            Long.class, owner, title);
    }

    @Test
    void clientSeesOnlyWhatTheArtistSharesByLinkAndByLinkedAccount() throws Exception {
        var artist = mock(Authentication.class);
        var otherArtist = mock(Authentication.class);
        var client = mock(Authentication.class);
        var access = mock(CreatorStudioAccessService.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        when(access.requirePro(otherArtist)).thenReturn(ARTIST_B);
        when(access.actorId(artist)).thenReturn(ARTIST_A);
        when(access.actorId(client)).thenReturn(PLATFORM_OWNER);
        jdbc.update("""
            INSERT INTO creator_studio_subscriptions(user_id,tier,source_kind,status,starts_at,issued_by_user_id)
            VALUES (?,'PRO','PILOT','ACTIVE','2026-01-01',?)
            """, ARTIST_A, PLATFORM_OWNER);
        var sharing = new CreatorStudioSharingService(access, jdbc);
        var tracking = new CreatorOrderTrackingService(access, jdbc);
        var orders = new CreatorStudioCommissionService(access, jdbc);
        var json = new ObjectMapper().findAndRegisterModules();

        long first = order(ARTIST_A, "Ref sheet", "Duda", "2026-12-01", "IN_PROGRESS");
        long queued = order(ARTIST_A, "Ícone", "duda", "2026-12-05", "QUEUED");
        order(ARTIST_A, "Pedido alheio", "Outra cliente", "2026-12-02", "QUEUED");
        jdbc.update("""
            INSERT INTO creator_studio_commission_steps(owner_user_id,commission_id,name,position,status,notes)
            VALUES (?,?,'Rascunho',0,'DONE','SEGREDO etapa'),(?,?,'Cores',1,'IN_PROGRESS',NULL)
            """, ARTIST_A, first, ARTIST_A, first);

        // The link: one address, only the shared fields, and only for its owner to manage.
        assertNull(sharing.sharing(artist, first).linkToken());
        String token = transactions.execute(t -> sharing.createLink(artist, first)).linkToken();
        assertTrue(token.matches("[0-9a-f]{64}"));
        assertEquals(token, transactions.execute(t -> sharing.createLink(artist, first)).linkToken());
        var view = tracking.byLink(token);
        assertEquals("Ref sheet", view.title());
        assertEquals("Cores", view.currentStep());
        assertEquals(List.of(CreatorStudioTrackingDtos.StepState.DONE, CreatorStudioTrackingDtos.StepState.CURRENT),
            view.steps().stream().map(CreatorStudioTrackingDtos.TrackedStep::state).toList());
        assertNull(view.dueOn());
        assertNull(view.queuePosition());
        String answer = json.writeValueAsString(view);
        assertFalse(answer.contains("SEGREDO") || answer.contains("Duda") || answer.contains("artist-a@"), answer);
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> sharing.sharing(otherArtist, first)));
        assertEquals(HttpStatus.NOT_FOUND, refusal(() ->
            transactions.execute(t -> sharing.cancelLink(otherArtist, first))));
        for (String wrong : new String[] {null, "", "0".repeat(64), token.toUpperCase(java.util.Locale.ROOT) + "x"})
            assertEquals(HttpStatus.NOT_FOUND, refusal(() -> tracking.byLink(wrong)));

        // The code came with the link. It opens every order of that client, once.
        assertEquals(CreatorStudioTrackingDtos.FollowState.OWN_ORDER, tracking.follow(artist, token).state());
        assertEquals(CreatorStudioTrackingDtos.FollowState.NONE, tracking.follow(client, token).state());
        assertTrue(tracking.mine(client).orders().isEmpty());
        String code = sharing.sharing(artist, queued).clientCode();
        assertTrue(code.matches("[2-9A-HJKMNP-Z]{5}-[2-9A-HJKMNP-Z]{5}"), code);
        assertEquals(HttpStatus.CONFLICT, refusal(() -> transactions.execute(t -> tracking.redeem(artist, code))));
        for (String wrong : new String[] {null, "", "22222-22222", code + "2", "' OR 1=1 --"})
            assertEquals(HttpStatus.NOT_FOUND, refusal(() -> transactions.execute(t -> tracking.redeem(client, wrong))));
        assertEquals("ci-creator-a", transactions.execute(t ->
            tracking.redeem(client, " " + code.toLowerCase(java.util.Locale.ROOT).replace("-", " "))).artistName());
        assertEquals(CreatorStudioTrackingDtos.FollowState.LINKED, tracking.follow(client, token).state());
        assertNull(sharing.sharing(artist, first).clientCode());
        assertNull(transactions.execute(t -> sharing.createLink(artist, first)).clientCode());
        var mine = tracking.mine(client);
        assertEquals(java.util.Set.of(first, queued), mine.orders().stream()
            .map(CreatorStudioTrackingDtos.FollowedOrder::id).collect(java.util.stream.Collectors.toSet()));
        assertFalse(json.writeValueAsString(mine).contains("Duda"));
        assertEquals("ci-creator-owner", new CreatorStudioLibraryService(access, jdbc)
            .client(artist, first).client().accountName());

        // Defaults reach orders without a choice of their own; an order's choice wins over them.
        transactions.execute(t -> sharing.saveDefaults(artist, new CreatorStudioTrackingDtos.Visibility(false, true, true)));
        assertNull(tracking.byLink(token).steps());
        assertEquals("Cores", tracking.byLink(token).currentStep());
        assertEquals(java.time.LocalDate.of(2027, 2, 10), tracking.byLink(token).dueOn());
        assertEquals(Integer.valueOf(2), sharing.sharing(artist, queued).preview().queuePosition());
        transactions.execute(t -> sharing.save(artist, first,
            new CreatorStudioTrackingDtos.SaveSharing(true, false, false, false)));
        assertNull(tracking.byLink(token).dueOn());
        assertEquals(token, sharing.sharing(artist, first).linkToken());
        transactions.execute(t -> sharing.save(artist, queued,
            new CreatorStudioTrackingDtos.SaveSharing(true, false, false, true)));
        assertEquals(List.of(first), tracking.mine(client).orders().stream()
            .map(CreatorStudioTrackingDtos.FollowedOrder::id).toList());

        // Losing the studio closes both doors; getting it back opens them again.
        jdbc.update("UPDATE creator_studio_subscriptions SET status='REVOKED' WHERE user_id=?", ARTIST_A);
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> tracking.byLink(token)));
        assertTrue(tracking.mine(client).orders().isEmpty());
        jdbc.update("UPDATE creator_studio_subscriptions SET status='ACTIVE' WHERE user_id=?", ARTIST_A);

        transactions.execute(t -> sharing.cancelLink(artist, first));
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> tracking.byLink(token)));
        assertNotEquals(token, transactions.execute(t -> sharing.createLink(artist, first)).linkToken());

        // An account never follows a client to another name.
        for (long id : new long[] {first, queued}) transactions.execute(t -> orders.update(artist, id,
            new CreatorStudioCommissionDtos.SaveCommission("Pedido " + id, "Bia", null, null,
                java.time.LocalDate.of(2026, 12, 1), null, null)));
        assertTrue(tracking.mine(client).artists().isEmpty());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM creator_studio_client_accounts", Integer.class));
    }

    @Test
    void aCodeWorksOnceAndDiesWithWhatItWasSentFor() {
        var artist = mock(Authentication.class);
        var one = mock(Authentication.class);
        var two = mock(Authentication.class);
        var access = mock(CreatorStudioAccessService.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        when(access.actorId(one)).thenReturn(ARTIST_B);
        when(access.actorId(two)).thenReturn(PLATFORM_OWNER);
        jdbc.update("""
            INSERT INTO creator_studio_subscriptions(user_id,tier,source_kind,status,starts_at,issued_by_user_id)
            VALUES (?,'PRO','PILOT','ACTIVE','2026-01-01',?)
            """, ARTIST_A, PLATFORM_OWNER);
        var sharing = new CreatorStudioSharingService(access, jdbc);
        var tracking = new CreatorOrderTrackingService(access, jdbc);
        var orders = new CreatorStudioCommissionService(access, jdbc);
        long id = order(ARTIST_A, "Sticker", "Teo", "2026-12-01", "QUEUED");
        var created = transactions.execute(t -> sharing.createLink(artist, id));
        String token = created.linkToken();
        assertEquals(created.clientCode(), transactions.execute(t -> sharing.createLink(artist, id)).clientCode());

        // An old unanswered request grants nothing, and does not get in the way of the code.
        jdbc.update("INSERT INTO creator_studio_client_accounts(owner_user_id,client_name,user_id) VALUES (?,'Teo',?)",
            ARTIST_A, ARTIST_B);
        assertTrue(tracking.mine(one).artists().isEmpty());
        assertNull(sharing.sharing(artist, id).account());
        transactions.execute(t -> tracking.redeem(one, created.clientCode()));
        assertEquals(1, tracking.mine(one).orders().size());
        assertEquals(HttpStatus.NOT_FOUND, refusal(() ->
            transactions.execute(t -> tracking.redeem(two, created.clientCode()))));
        assertTrue(tracking.mine(two).orders().isEmpty());
        assertNull(transactions.execute(t -> sharing.newCode(artist, id)).clientCode());

        // One client cannot end another's link; each side can end its own, and coming back takes a new code.
        long account = sharing.sharing(artist, id).account().id();
        assertEquals(HttpStatus.NOT_FOUND, refusal(() ->
            transactions.executeWithoutResult(t -> tracking.leave(two, account))));
        transactions.executeWithoutResult(t -> tracking.leave(one, account));
        assertNull(sharing.sharing(artist, id).account());
        assertEquals(HttpStatus.NOT_FOUND, refusal(() ->
            transactions.execute(t -> tracking.redeem(one, created.clientCode()))));
        String second = transactions.execute(t -> sharing.newCode(artist, id)).clientCode();
        transactions.execute(t -> tracking.redeem(two, second));
        long again = sharing.sharing(artist, id).account().id();
        transactions.executeWithoutResult(t -> sharing.remove(artist, again));
        assertTrue(tracking.mine(two).orders().isEmpty());
        assertEquals("Sticker", tracking.byLink(token).title());

        // Replacing it, cancelling the link, losing the studio or renaming the client ends an unused code.
        String replaced = transactions.execute(t -> sharing.newCode(artist, id)).clientCode();
        String current = transactions.execute(t -> sharing.newCode(artist, id)).clientCode();
        assertNotEquals(replaced, current);
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> transactions.execute(t -> tracking.redeem(two, replaced))));
        jdbc.update("UPDATE creator_studio_subscriptions SET status='REVOKED' WHERE user_id=?", ARTIST_A);
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> transactions.execute(t -> tracking.redeem(two, current))));
        jdbc.update("UPDATE creator_studio_subscriptions SET status='ACTIVE' WHERE user_id=?", ARTIST_A);
        assertNull(transactions.execute(t -> sharing.cancelLink(artist, id)).clientCode());
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> transactions.execute(t -> tracking.redeem(two, current))));
        order(ARTIST_A, "Outro do Teo", "Teo", "2026-12-02", "QUEUED");
        String beforeRename = transactions.execute(t -> sharing.createLink(artist, id)).clientCode();
        transactions.execute(t -> orders.update(artist, id, new CreatorStudioCommissionDtos.SaveCommission(
            "Sticker", "Bia", null, null, java.time.LocalDate.of(2026, 12, 1), null, null)));
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> transactions.execute(t -> tracking.redeem(two, beforeRename))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM creator_studio_client_codes", Integer.class));
    }

    private void openStudio(int artist) {
        jdbc.update("""
            INSERT INTO creator_studio_subscriptions(user_id,tier,source_kind,status,starts_at,issued_by_user_id)
            VALUES (?,'PRO','PILOT','ACTIVE','2026-01-01',?)
            """, artist, PLATFORM_OWNER);
    }

    @Test
    void publicQueueShowsOnlyWhatTheArtistChose() throws Exception {
        var artist = mock(Authentication.class);
        var other = mock(Authentication.class);
        var access = mock(CreatorStudioAccessService.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        when(access.requirePro(other)).thenReturn(ARTIST_B);
        openStudio(ARTIST_A);
        var queues = new CreatorStudioQueueService(access, jdbc);
        var orders = new CreatorStudioCommissionService(access, jdbc);

        long working = order(ARTIST_A, "Dragão", "SEGREDO cliente", "2026-12-01", "IN_PROGRESS");
        long secret = order(ARTIST_A, "SEGREDO título", "SEGREDO cliente", "2026-12-02", "QUEUED");
        long hidden = order(ARTIST_A, "SEGREDO surpresa", "SEGREDO cliente", "2026-12-03", "QUEUED");
        long patron = order(ARTIST_A, "Do Patreon", "SEGREDO cliente", "2026-12-04", "QUEUED");
        order(ARTIST_B, "SEGREDO de outro artista", "SEGREDO cliente", "2026-12-04", "QUEUED");
        jdbc.update("INSERT INTO creator_studio_art_types(owner_user_id,name) VALUES (?,'Fullbody')", ARTIST_A);
        jdbc.update("UPDATE creator_studio_commissions SET art_type_id=(SELECT MAX(id) FROM creator_studio_art_types WHERE owner_user_id=?) WHERE id=?",
            ARTIST_A, secret);

        long patrons = transactions.execute(t -> queues.addQueue(artist, new CreatorStudioPublicDtos.SaveQueue(" Patreon "))).get(0).id();
        assertEquals(HttpStatus.CONFLICT, refusal(() ->
            transactions.execute(t -> queues.addQueue(artist, new CreatorStudioPublicDtos.SaveQueue("patreon")))));
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> transactions.executeWithoutResult(t ->
            queues.moveOrder(other, patron, new CreatorStudioPublicDtos.SetQueue(null)))));
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> transactions.execute(t -> queues.removeQueue(other, patrons))));
        transactions.executeWithoutResult(t -> queues.moveOrder(artist, patron, new CreatorStudioPublicDtos.SetQueue(patrons)));
        assertEquals(patrons, orders.find(artist, patron).queueId());
        assertEquals(1, orders.filteredList(artist, null, 1, 12, null, null, false, patrons).total());
        assertEquals(3, orders.filteredList(artist, null, 1, 12, null, null, false, 0L).total());
        transactions.executeWithoutResult(t -> queues.setPublicMode(artist, secret,
            new CreatorStudioPublicDtos.SavePublicMode(CreatorStudioPublicDtos.PublicMode.ANONYMOUS)));
        transactions.executeWithoutResult(t -> queues.setPublicMode(artist, hidden,
            new CreatorStudioPublicDtos.SavePublicMode(CreatorStudioPublicDtos.PublicMode.HIDDEN)));

        // Closed until the artist opens it, and the address is theirs alone.
        assertEquals("ci-creator-a", queues.settings(artist).handle());
        assertFalse(queues.settings(artist).enabled());
        assertEquals(3, queues.settings(artist).openOrders());
        transactions.execute(t -> queues.saveSettings(artist, new CreatorStudioPublicDtos.SavePublicQueue(false, "zyria", " ")));
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> queues.publicQueue("zyria")));
        transactions.execute(t -> queues.saveSettings(artist, new CreatorStudioPublicDtos.SavePublicQueue(true, "Zyria", "Fechada!")));
        assertEquals(HttpStatus.CONFLICT, refusal(() -> transactions.execute(t ->
            queues.saveSettings(other, new CreatorStudioPublicDtos.SavePublicQueue(true, "zyria", null)))));
        for (String wrong : new String[] {null, "", "zy", "../zyria", "outra"})
            assertEquals(HttpStatus.NOT_FOUND, refusal(() -> queues.publicQueue(wrong)));

        var page = queues.publicQueue("zyria");
        assertEquals("Fechada!", page.message());
        assertEquals(List.of("Dragão"), page.working().stream().map(CreatorStudioPublicDtos.PublicOrder::title).toList());
        assertEquals(java.util.Arrays.asList(null, "Patreon"),
            page.waiting().stream().map(CreatorStudioPublicDtos.WaitingQueue::name).toList());
        assertNull(page.waiting().get(0).orders().get(0).title());
        assertEquals("Fullbody", page.waiting().get(0).orders().get(0).kind());
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(page);
        assertFalse(json.contains("SEGREDO") || json.contains("2027-02-10"), json);

        // Each queue counts its own places, also for the client.
        var sharing = new CreatorStudioSharingService(access, jdbc);
        transactions.execute(t -> sharing.saveDefaults(artist, new CreatorStudioTrackingDtos.Visibility(true, false, true)));
        assertEquals(Integer.valueOf(1), sharing.sharing(artist, patron).preview().queuePosition());
        assertEquals(Integer.valueOf(2), sharing.sharing(artist, hidden).preview().queuePosition());
        assertEquals(CreatorStudioPublicDtos.PublicMode.HIDDEN, sharing.sharing(artist, hidden).publicMode());
        assertTrue(sharing.sharing(artist, working).shownPublicly());

        transactions.execute(t -> queues.removeQueue(artist, patrons));
        assertNull(orders.find(artist, patron).queueId());
        jdbc.update("UPDATE creator_studio_subscriptions SET status='REVOKED' WHERE user_id=?", ARTIST_A);
        assertEquals(HttpStatus.NOT_FOUND, refusal(() -> queues.publicQueue("zyria")));
        jdbc.update("UPDATE creator_studio_commissions SET art_type_id=NULL WHERE owner_user_id=?", ARTIST_A);
        jdbc.update("DELETE FROM creator_studio_art_types WHERE owner_user_id=?", ARTIST_A);
    }

    @Test
    void noticesWaitCompareAndAreSentAtMostOnce() {
        var artist = mock(Authentication.class);
        var access = mock(CreatorStudioAccessService.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        openStudio(ARTIST_A);
        var webhooks = mock(com.Brafurries.API.user.GuildWebhookService.class);
        var sender = mock(com.Brafurries.API.user.GuildNoticeSender.class);
        when(webhooks.create(any(), any(), any())).thenReturn(
            new com.Brafurries.API.user.dto.GuildWebhookDtos.Webhook("800", "Zyria", "600", "fila", null),
            new com.Brafurries.API.user.dto.GuildWebhookDtos.Webhook("801", "Zyria", "601", "outro", null));
        var actor = new com.Brafurries.API.user.GuildActorService.GuildActor("500", 1L, null, null);
        when(sender.ready(ARTIST_A, 500L)).thenReturn(actor);
        var notices = new CreatorStudioNoticeService(access, jdbc, webhooks, sender, "https://site/");
        var orders = new CreatorStudioCommissionService(access, jdbc);
        var steps = new CreatorStudioStepService(access, jdbc);
        var queues = new CreatorStudioQueueService(access, jdbc);
        long id = order(ARTIST_A, "Dragão", "SEGREDO", "2026-12-01", "IN_PROGRESS");
        jdbc.update("""
            INSERT INTO creator_studio_commission_steps(owner_user_id,commission_id,name,position,status)
            VALUES (?,?,'Sketch',0,'IN_PROGRESS'),(?,?,'Lineart',1,'PENDING'),(?,?,'Cor',2,'PENDING')
            """, ARTIST_A, id, ARTIST_A, id, ARTIST_A, id);
        List<Long> ids = jdbc.queryForList("SELECT id FROM creator_studio_commission_steps WHERE commission_id=? ORDER BY position", Long.class, id);
        Runnable later = () -> jdbc.update("UPDATE creator_studio_pending_notices SET due_at=due_at-INTERVAL 6 MINUTE");
        java.util.function.IntSupplier pending = () -> jdbc.queryForObject("SELECT COUNT(*) FROM creator_studio_pending_notices", Integer.class);

        // Without a channel nothing is even remembered.
        transactions.execute(t -> steps.moveToStep(artist, id, ids.get(1)));
        assertEquals(0, pending.getAsInt());
        var first = notices.save(artist, new CreatorStudioPublicDtos.SaveNotices(true, "500", "Servidor", "600", "Zyria", null, "pt", false, true, true));
        assertEquals("fila", first.settings().channelName());

        // Two steps in a row become one notice, and only after the wait.
        transactions.execute(t -> steps.moveToStep(artist, id, ids.get(0)));
        jdbc.update("DELETE FROM creator_studio_pending_notices");
        transactions.execute(t -> steps.moveToStep(artist, id, ids.get(1)));
        transactions.execute(t -> steps.moveToStep(artist, id, ids.get(2)));
        notices.dispatchDue();
        verify(sender, never()).send(any(), anyLong(), any(), any());
        later.run();
        notices.dispatchDue();
        notices.dispatchDue();
        var sent = org.mockito.ArgumentCaptor.forClass(com.Brafurries.API.user.dto.GuildWebhookDtos.WebhookMessageRequest.class);
        verify(sender, times(1)).send(same(actor), eq(800L), any(), sent.capture());
        assertEquals("ci-creator-a completou \"Sketch\" e \"Lineart\"", sent.getValue().embeds().get(0).title());
        assertFalse(sent.getValue().allowMentions());
        assertFalse(sent.getValue().toString().contains("SEGREDO"));

        // Undone in time: silence.
        transactions.execute(t -> orders.changeStatus(artist, id, new CreatorStudioCommissionDtos.ChangeStatus(CreatorStudioCommissionDtos.Status.COMPLETED)));
        transactions.execute(t -> orders.changeStatus(artist, id, new CreatorStudioCommissionDtos.ChangeStatus(CreatorStudioCommissionDtos.Status.IN_PROGRESS)));
        later.run();
        notices.dispatchDue();
        verify(sender, times(1)).send(any(), anyLong(), any(), any());
        assertEquals(0, pending.getAsInt());

        // Hiding the order forgets what was waiting, and it stays quiet.
        transactions.execute(t -> orders.changeStatus(artist, id, new CreatorStudioCommissionDtos.ChangeStatus(CreatorStudioCommissionDtos.Status.COMPLETED)));
        assertEquals(1, pending.getAsInt());
        transactions.executeWithoutResult(t -> queues.setPublicMode(artist, id, new CreatorStudioPublicDtos.SavePublicMode(CreatorStudioPublicDtos.PublicMode.HIDDEN)));
        assertEquals(0, pending.getAsInt());
        transactions.execute(t -> orders.changeStatus(artist, id, new CreatorStudioCommissionDtos.ChangeStatus(CreatorStudioCommissionDtos.Status.IN_PROGRESS)));
        assertEquals(0, pending.getAsInt());
        transactions.executeWithoutResult(t -> queues.setPublicMode(artist, id, new CreatorStudioPublicDtos.SavePublicMode(CreatorStudioPublicDtos.PublicMode.NAME)));

        // Coddy away: it waits. Refused by Discord: the notices stop and say why.
        doThrow(new com.Brafurries.API.user.GuildOperationException(HttpStatus.SERVICE_UNAVAILABLE, "bot_not_ready", "x")).when(sender).ready(ARTIST_A, 500L);
        transactions.execute(t -> orders.changeStatus(artist, id, new CreatorStudioCommissionDtos.ChangeStatus(CreatorStudioCommissionDtos.Status.COMPLETED)));
        later.run();
        notices.dispatchDue();
        assertEquals(1, pending.getAsInt());
        doThrow(new com.Brafurries.API.user.GuildOperationException(HttpStatus.FORBIDDEN, "guild_access_denied", "x")).when(sender).ready(ARTIST_A, 500L);
        notices.dispatchDue();
        assertEquals(0, pending.getAsInt());
        var stopped = notices.state(artist).settings();
        assertFalse(stopped.enabled());
        assertEquals("Você não administra mais esse servidor", stopped.problem());
        verify(sender, times(1)).send(any(), anyLong(), any(), any());

        // Another channel: the new webhook exists before the old one is removed.
        notices.save(artist, new CreatorStudioPublicDtos.SaveNotices(true, "500", "Servidor", "601", "Zyria", null, "en", false, true, true));
        var order = inOrder(webhooks);
        order.verify(webhooks, times(2)).create(any(), eq("500"), any());
        order.verify(webhooks).delete(artist, "500", "800");
        assertNull(notices.state(artist).settings().problem());
        notices.disconnect(artist);
        verify(webhooks).delete(artist, "500", "801");
        assertNull(notices.state(artist).settings());
    }

    @Test
    void importedBoardKeepsItsOwnOrderAndIsNeverDuplicated() {
        var artist = mock(Authentication.class);
        var other = mock(Authentication.class);
        var access = mock(CreatorStudioAccessService.class);
        when(access.requirePro(artist)).thenReturn(ARTIST_A);
        when(access.requirePro(other)).thenReturn(ARTIST_B);
        openStudio(ARTIST_A);
        var orders = new CreatorStudioCommissionService(access, jdbc);
        var queues = new CreatorStudioQueueService(access, jdbc);
        var imports = new CreatorStudioImportService(access, orders, queues, jdbc);
        order(ARTIST_A, "Já existia", "Ana", "2027-01-05", "QUEUED");
        long foreign = order(ARTIST_B, "De outro artista", "Ana", "2020-01-01", "QUEUED");

        java.util.function.BiFunction<String, String, CreatorStudioImportDtos.ImportOrder> card = (title, date) ->
            new CreatorStudioImportDtos.ImportOrder(title, "Bia", " ", LocalDate.parse(date), null, List.of());
        var working = new CreatorStudioImportDtos.ImportOrder("Com etapas", "Bia", "Notas", LocalDate.parse("2026-05-01"), null,
            List.of(new CreatorStudioImportDtos.ImportStep("Sketch", true), new CreatorStudioImportDtos.ImportStep("Lineart", false)));
        var board = new CreatorStudioImportDtos.ImportRequest(List.of(
            new CreatorStudioImportDtos.ImportGroup(null, CreatorStudioCommissionDtos.Status.IN_PROGRESS, List.of(working)),
            // Arranged by hand: not in date order.
            new CreatorStudioImportDtos.ImportGroup(null, CreatorStudioCommissionDtos.Status.QUEUED,
                List.of(card.apply("Primeiro", "2026-09-01"), card.apply("Segundo", "2026-03-01"))),
            new CreatorStudioImportDtos.ImportGroup("Patreon", CreatorStudioCommissionDtos.Status.QUEUED,
                List.of(card.apply("Patrono", "2026-08-01")))));
        assertEquals(new CreatorStudioImportDtos.ImportResult(4, 0), transactions.execute(t -> imports.run(artist, board)));
        assertEquals(new CreatorStudioImportDtos.ImportResult(0, 4), transactions.execute(t -> imports.run(artist, board)));
        assertEquals(1, queues.queues(artist).size());

        var main = orders.filteredList(artist, CreatorStudioCommissionDtos.Status.QUEUED, 1, 25, null, null, false, 0L).items();
        assertEquals(List.of("Já existia", "Primeiro", "Segundo"), main.stream().map(CreatorStudioCommissionDtos.Commission::title).toList());
        assertEquals(LocalDate.parse("2026-03-01"), main.get(2).requestedOn());
        var active = orders.list(artist, CreatorStudioCommissionDtos.Status.IN_PROGRESS, 1, 25).items().get(0);
        assertEquals("Lineart", active.currentStageName());
        assertEquals(Integer.valueOf(1), active.completedSteps());
        assertNull(active.startedAtUtc());
        assertNull(jdbc.queryForObject("SELECT queue_order FROM creator_studio_commissions WHERE id=?", Integer.class, foreign));

        // A new order goes to the end, and the client and the public page count the same places.
        long late = transactions.execute(t -> orders.create(artist, new CreatorStudioCommissionDtos.SaveCommission(
            "Novo", "Caio", null, null, LocalDate.parse("2026-01-01"), null, null))).id();
        var sharing = new CreatorStudioSharingService(access, jdbc);
        transactions.execute(t -> sharing.saveDefaults(artist, new CreatorStudioTrackingDtos.Visibility(true, false, true)));
        assertEquals(Integer.valueOf(4), sharing.sharing(artist, late).preview().queuePosition());
        assertEquals(Integer.valueOf(2), sharing.sharing(artist, main.get(1).id()).preview().queuePosition());
        transactions.execute(t -> queues.saveSettings(artist, new CreatorStudioPublicDtos.SavePublicQueue(true, "zyria", null)));
        assertEquals(List.of("Já existia", "Primeiro", "Segundo", "Novo"), queues.publicQueue("zyria").waiting().get(0).orders()
            .stream().map(CreatorStudioPublicDtos.PublicOrder::title).toList());

        // In another queue its old place means nothing.
        long patrons = queues.queues(artist).get(0).id();
        transactions.executeWithoutResult(t -> queues.moveOrder(artist, main.get(1).id(), new CreatorStudioPublicDtos.SetQueue(patrons)));
        assertEquals(List.of("Patrono", "Primeiro"), orders.filteredList(artist, null, 1, 25, null, null, false, patrons).items()
            .stream().map(CreatorStudioCommissionDtos.Commission::title).toList());

        // All or nothing.
        var broken = new CreatorStudioImportDtos.ImportRequest(List.of(new CreatorStudioImportDtos.ImportGroup("Nova",
            CreatorStudioCommissionDtos.Status.QUEUED, List.of(card.apply("Bom", "2026-08-02"), card.apply("x".repeat(161), "2026-08-02")))));
        assertEquals(HttpStatus.BAD_REQUEST, refusal(() -> transactions.execute(t -> imports.run(artist, broken))));
        assertEquals(1, queues.queues(artist).size());
        var delivered = new CreatorStudioImportDtos.ImportRequest(List.of(new CreatorStudioImportDtos.ImportGroup(null,
            CreatorStudioCommissionDtos.Status.COMPLETED, List.of(card.apply("Entregue", "2026-08-02")))));
        assertEquals(HttpStatus.BAD_REQUEST, refusal(() -> transactions.execute(t -> imports.run(artist, delivered))));
    }
}
