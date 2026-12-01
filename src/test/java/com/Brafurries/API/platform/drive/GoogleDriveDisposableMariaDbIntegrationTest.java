package com.Brafurries.API.platform.drive;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Exact Database-owned migration chain; never contacts Google or production. */
@EnabledIfEnvironmentVariable(named="BRF_DRIVE_JDBC_INTEGRATION",matches="true")
@Testcontainers
class GoogleDriveDisposableMariaDbIntegrationTest {
    @Container
    static MariaDBContainer<?> database=new MariaDBContainer<>("mariadb:10.6.28")
        .withDatabaseName("brf_drive_disposable").withUsername("brf_drive_synthetic")
        .withPassword("brf_drive_synthetic_password").withInitScript("drive_disposable_schema.sql");
    static JdbcTemplate jdbc;
    static TransactionTemplate transactions;
    static final String SUBJECT="fixture_institution";
    static final GoogleDriveConnectionService.FolderScope SCOPE=new GoogleDriveConnectionService.FolderScope(SUBJECT,"root_folder");
    static final long GIB=1024L*1024*1024;
    @BeforeAll static void seed(){
        var datasource=new DriverManagerDataSource(database.getJdbcUrl(),database.getUsername(),database.getPassword());
        jdbc=new JdbcTemplate(datasource);
        transactions=new TransactionTemplate(new DataSourceTransactionManager(datasource));
        jdbc.update("INSERT INTO users(id,username) VALUES (993001,'ci-drive-a'),(993002,'ci-drive-b'),(993003,'ci-drive-c')");
        jdbc.update("""
            INSERT INTO platform_google_drive_connection(id,google_subject,google_email,oauth_client_id,refresh_token_ciphertext,connected_by_user_id)
            VALUES (1,?,'fixture@example.invalid','fixture_client',?,993001)
            """,SUBJECT,new DriveTokenCipher(java.util.Base64.getEncoder().encodeToString(new byte[32]))
                .encrypt("disposable-fixture-only","drive:institutional-refresh:v1"));
    }
    private GoogleDriveUploadLedger.Reservation reservation(int actor,String root,long size){
        return new GoogleDriveUploadLedger.Reservation(UUID.randomUUID().toString(),actor,
            new GoogleDriveConnectionService.FolderScope(SUBJECT,root),"anchor_folder","child_folder","staging_folder",
            "file_"+UUID.randomUUID(),"fixture.png","image/png",size);
    }
    private void reserve(GoogleDriveUploadLedger.Reservation r){
        transactions.executeWithoutResult(tx->new GoogleDriveUploadLedger(jdbc).reserve(r));
    }
    @Test void realReservationAndAuditQueriesRespectScopeAndInstitutionalBudget(){
        var first=reservation(993001,"root_folder",5*GIB);
        var otherRoot=reservation(993002,"other_root",5*GIB);
        var third=reservation(993003,"root_folder",5*GIB);
        reserve(first);reserve(otherRoot);reserve(third);
        var over=reservation(993003,"root_folder",1);
        assertEquals(429,assertThrows(ResponseStatusException.class,()->reserve(over)).getStatusCode().value());
        jdbc.update("UPDATE platform_google_drive_upload_sessions SET status='CANCELED' WHERE id=?",otherRoot.id());
        assertEquals(429,assertThrows(ResponseStatusException.class,()->reserve(over)).getStatusCode().value());
        jdbc.update("UPDATE platform_google_drive_upload_sessions SET status='CLEANED' WHERE id=?",otherRoot.id());
        reserve(over);
        var repository=new GoogleDriveAuditRepository(jdbc);
        var now=LocalDateTime.now(ZoneOffset.UTC);
        var rows=repository.list(SCOPE,"ALL",now.minusDays(1),now.plusMinutes(1),0);
        assertEquals(3,rows.size());
        assertTrue(rows.stream().allMatch(e->"UPLOAD".equals(e.category())&&"RESERVED".equals(e.action())));
        assertTrue(rows.stream().noneMatch(e->otherRoot.providerId().equals(e.resourceId())));
        var other=repository.list(new GoogleDriveConnectionService.FolderScope(SUBJECT,"other_root"),"UPLOAD",now.minusDays(1),now.plusMinutes(1),0);
        assertEquals(1,other.size());assertEquals(otherRoot.providerId(),other.getFirst().resourceId());
        assertTrue(repository.list(new GoogleDriveConnectionService.FolderScope("foreign_subject","root_folder"),
            "ALL",now.minusDays(1),now.plusMinutes(1),0).isEmpty());
    }
}
