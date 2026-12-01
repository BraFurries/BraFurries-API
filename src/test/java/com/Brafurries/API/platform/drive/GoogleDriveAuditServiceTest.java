package com.Brafurries.API.platform.drive;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.platform.PlatformAuthorizationService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleDriveAuditServiceTest {
    private final PlatformAuthorizationService authorization=mock(PlatformAuthorizationService.class);
    private final GoogleDriveConnectionService connection=mock(GoogleDriveConnectionService.class);
    private final GoogleDriveAuditRepository repository=mock(GoogleDriveAuditRepository.class);
    private final Authentication auth=mock(Authentication.class);
    private final GoogleDriveConnectionService.FolderScope scope=new GoogleDriveConnectionService.FolderScope("subject","root_folder");
    private final GoogleDriveAuditService service=new GoogleDriveAuditService(authorization,connection,repository,true);
    private void owner(){
        var u=new User();u.setId(1);when(authorization.requireOwner(auth)).thenReturn(u);
        when(connection.folderScope()).thenReturn(scope);
    }
    @Test void nonOwnerCannotQuery(){
        when(authorization.requireOwner(auth)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThrows(ResponseStatusException.class,()->service.list(auth,"ALL",30,0,null));
        verifyNoInteractions(connection,repository);
    }
    @Test void invalidFiltersCannotReachDatabase(){
        owner();
        assertThrows(ResponseStatusException.class,()->service.list(auth,"' OR 1=1",30,0,null));
        assertThrows(ResponseStatusException.class,()->service.list(auth,"ALL",365,0,null));
        assertThrows(ResponseStatusException.class,()->service.list(auth,"ALL",30,50,null));
        assertThrows(ResponseStatusException.class,()->service.list(auth,"ALL",30,1050,Instant.now()));
        verifyNoInteractions(repository);
    }
    @Test void paginatesWithCurrentScopeAndKeepsSnapshotTimestamp(){
        owner();
        var entry=new GoogleDriveAuditRepository.Entry("RENAME","STATE","RENAME","PENDING",8,"file_123","a → b",Instant.now());
        when(repository.list(eq(scope),eq("RENAME"),any(),any(),eq(0))).thenReturn(Collections.nCopies(51,entry));
        var result=service.list(auth,"RENAME",30,0,null);
        assertEquals(50,result.items().size());assertEquals(50,result.nextOffset());
        service.list(auth,"RENAME",30,50,result.asOf());
        verify(repository).list(scope,"RENAME",
            LocalDateTime.ofInstant(result.asOf().minusSeconds(30L*86400),java.time.ZoneOffset.UTC),
            LocalDateTime.ofInstant(result.asOf(),java.time.ZoneOffset.UTC),50);
    }
    @Test void scopeChangeDiscardsResults(){
        owner();when(connection.folderScope()).thenReturn(scope,new GoogleDriveConnectionService.FolderScope("other","root_folder"));
        assertThrows(ResponseStatusException.class,()->service.list(auth,"ALL",30,0,null));
    }
    @Test void disabledFeatureCannotQuery(){
        owner();var disabled=new GoogleDriveAuditService(authorization,connection,repository,false);
        assertFalse(disabled.available(auth));
        assertThrows(ResponseStatusException.class,()->disabled.list(auth,"ALL",30,0,null));
        verifyNoInteractions(repository);
    }
}
