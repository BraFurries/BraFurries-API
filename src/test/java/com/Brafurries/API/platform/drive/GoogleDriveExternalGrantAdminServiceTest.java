package com.Brafurries.API.platform.drive;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleDriveExternalGrantAdminServiceTest {
    private final PlatformAuthorizationService authz=mock(PlatformAuthorizationService.class);
    private final GoogleDriveConnectionService connection=mock(GoogleDriveConnectionService.class);
    private final GoogleDriveExternalGrantLedger ledger=mock(GoogleDriveExternalGrantLedger.class);
    private final GoogleDriveOAuthClient google=mock(GoogleDriveOAuthClient.class);
    private final Authentication auth=mock(Authentication.class);
    private final ObjectMapper json=new ObjectMapper();
    private final GoogleDriveConnectionService.FolderScope scope=new GoogleDriveConnectionService.FolderScope("institution","root_folder");
    private final String id="d15410a1-af3b-4d6f-9941-f8ade811b110";
    private final GoogleDriveExternalGrantAdminService service=new GoogleDriveExternalGrantAdminService(authz,connection,ledger,google,true,true);
    private GoogleDriveExternalGrantLedger.Grant grant(String permission,String status,Instant expiry){
        return new GoogleDriveExternalGrantLedger.Grant(id,scope,"anchor_folder","child_folder","file_123",8,
            "google_member","member@gmail.com",permission,"writer",expiry,status);
    }
    private void owner(){
        var u=new User();u.setId(1);when(authz.requireOwner(auth)).thenReturn(u);
        when(connection.folderScope()).thenReturn(scope);when(connection.browserAccessToken(scope)).thenReturn("access");
    }
    private ObjectNode acl(){
        var n=json.createObjectNode();n.putArray("permissions").addObject().put("id","owner_id")
            .put("type","user").put("role","owner").put("emailAddress","institution@gmail.com");return n;
    }
    private ObjectNode metadata(){
        return json.createObjectNode().put("id","file_123").put("ownedByMe",true)
            .put("mimeType","application/vnd.google-apps.spreadsheet");
    }
    @Test void nonOwnerCannotReadOrMutate(){
        when(authz.requireOwner(auth)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThrows(ResponseStatusException.class,()->service.list(auth,null));
        assertThrows(ResponseStatusException.class,()->service.requestRevocation(auth,id));
        assertThrows(ResponseStatusException.class,()->service.verifyAbsence(auth,id));
        verifyNoInteractions(ledger,google,connection);
    }
    @Test void revocationIsRequestedNotClaimedComplete(){
        owner();var g=grant("permission_id","ACTIVE",Instant.now().plusSeconds(600));when(ledger.find(id)).thenReturn(g);
        assertEquals("REVOCATION_REQUESTED",service.requestRevocation(auth,id).status());
        verify(ledger).requestRevocation(g,1);verifyNoInteractions(google);
    }
    @Test void scopeMismatchCannotRequestRevocation(){
        owner();when(ledger.find(id)).thenReturn(grant("permission_id","ACTIVE",Instant.now().plusSeconds(600)));
        when(connection.folderScope()).thenReturn(new GoogleDriveConnectionService.FolderScope("different","root_folder"));
        assertThrows(ResponseStatusException.class,()->service.requestRevocation(auth,id));
        verify(ledger,never()).requestRevocation(any(),anyInt());verifyNoInteractions(google);
    }
    @Test void unknownPermissionCanOnlyBeClosedAfterExpiryAndTwoCompleteReads(){
        owner();var g=grant(null,"RECONCILE_REQUIRED",Instant.now().minusSeconds(700));when(ledger.find(id)).thenReturn(g);
        when(google.editorMetadata("access","file_123")).thenReturn(metadata());
        when(google.editorPermissions("access","file_123")).thenReturn(acl());
        assertEquals("ABSENCE_CONFIRMED",service.verifyAbsence(auth,id).status());
        verify(google,times(2)).editorPermissions("access","file_123");verify(ledger).resolveAbsent(g,1);
        verify(google,never()).deleteEditorPermission(anyString(),anyString(),anyString());
    }
    @Test void refusesGmailAliasOrIncompleteAclAndNeverDeletesUnknownPermission(){
        owner();var g=grant(null,"RECONCILE_REQUIRED",Instant.now().minusSeconds(700));when(ledger.find(id)).thenReturn(g);
        when(google.editorMetadata("access","file_123")).thenReturn(metadata());
        var other=acl();((com.fasterxml.jackson.databind.node.ArrayNode)other.path("permissions")).addObject()
            .put("id","other_id").put("type","user").put("role","reader").put("emailAddress","mem.ber+test@googlemail.com");
        when(google.editorPermissions("access","file_123")).thenReturn(acl(),other);
        assertThrows(ResponseStatusException.class,()->service.verifyAbsence(auth,id));
        when(google.editorPermissions("access","file_123")).thenReturn(acl().put("nextPageToken","more"));
        assertThrows(ResponseStatusException.class,()->service.verifyAbsence(auth,id));
        verify(ledger,never()).resolveAbsent(any(),anyInt());verify(google,never()).deleteEditorPermission(anyString(),anyString(),anyString());
    }
    @Test void refusesPrematureAbsenceAndProviderNotFound(){
        owner();when(ledger.find(id)).thenReturn(grant(null,"RECONCILE_REQUIRED",Instant.now().minusSeconds(100)));
        assertThrows(ResponseStatusException.class,()->service.verifyAbsence(auth,id));verifyNoInteractions(google);
        when(ledger.find(id)).thenReturn(grant(null,"RECONCILE_REQUIRED",Instant.now().minusSeconds(700)));
        when(google.editorMetadata("access","file_123")).thenThrow(new GoogleDriveOAuthClient.ProviderFailure(404));
        assertThrows(ResponseStatusException.class,()->service.verifyAbsence(auth,id));verify(ledger,never()).resolveAbsent(any(),anyInt());
    }
    @Test void listReturnsOnlyCurrentScopeAndActionHints(){
        owner();var g=grant("permission_id","ACTIVE",Instant.now().plusSeconds(600));
        when(ledger.adminPage(scope,null)).thenReturn(List.of(g));when(ledger.revocationRequested(g)).thenReturn(true);
        var item=service.list(auth,null).items().getFirst();
        assertTrue(item.revocationRequested());assertFalse(item.canRequestRevocation());assertFalse(item.canVerifyAbsence());
    }
}
