package com.Brafurries.API.platform.drive;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GoogleDriveAuditRepositoryTest {
    @Test void everyUnionBranchUsesBoundInstitutionalScopeAndTimeRange(){
        var jdbc=mock(JdbcTemplate.class);
        var repository=new GoogleDriveAuditRepository(jdbc);
        var scope=new GoogleDriveConnectionService.FolderScope("subject","root_folder");
        var since=LocalDateTime.of(2026,11,1,0,0);var until=since.plusDays(30);
        repository.list(scope,"ALL",since,until,0);
        var sql=org.mockito.ArgumentCaptor.forClass(String.class);
        // Capture each vararg separately using a whole-array matcher.
        var args=org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(),org.mockito.ArgumentMatchers.<RowMapper<GoogleDriveAuditRepository.Entry>>any(),args.capture());
        String query=sql.getValue();
        long branches=query.split(" UNION ALL ",-1).length;
        assertEquals(12,branches);
        for(String branch:query.split(" UNION ALL ")){
            assertTrue(branch.contains(".google_subject=?"));
            assertTrue(branch.contains(".root_folder_id=?"));
            assertTrue(branch.contains(">=?")&&branch.contains("<=?"));
        }
        Object[] bound=args.getValue();
        assertEquals(branches*4+1,bound.length);
        for(int i=0;i<branches;i++){
            assertEquals("subject",bound[i*4]);assertEquals("root_folder",bound[i*4+1]);
            assertEquals(since,bound[i*4+2]);assertEquals(until,bound[i*4+3]);
        }
        assertFalse(query.contains("refresh_token"));assertFalse(query.contains("ticket_hash"));
    }
}
