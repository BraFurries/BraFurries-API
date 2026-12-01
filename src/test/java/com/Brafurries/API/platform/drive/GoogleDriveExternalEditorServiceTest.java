package com.Brafurries.API.platform.drive;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserSocialIdentity;
import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.Brafurries.API.repository.user.UserSocialIdentityRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import static com.Brafurries.API.platform.drive.GoogleDriveFolderAccessService.Permission.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleDriveExternalEditorServiceTest {
    private final PlatformAuthorizationService authz=mock(PlatformAuthorizationService.class);
    private final UserSocialIdentityRepository identities=mock(UserSocialIdentityRepository.class);
    private final GoogleDriveFolderAccessService acl=mock(GoogleDriveFolderAccessService.class);
    private final GoogleDriveConnectionService connection=mock(GoogleDriveConnectionService.class);
    private final GoogleDriveBrowserService browser=mock(GoogleDriveBrowserService.class);
    private final GoogleDriveOAuthClient google=mock(GoogleDriveOAuthClient.class);
    private final Authentication auth=mock(Authentication.class);
    private final ObjectMapper json=new ObjectMapper();
    private final GoogleDriveConnectionService.FolderScope scope=new GoogleDriveConnectionService.FolderScope("institution","root_folder");
    private final GoogleDriveExternalEditorService service=new GoogleDriveExternalEditorService(authz,identities,acl,connection,browser,google,true);
    private final String email="member@example.com";
    private ObjectNode document(boolean writersCanShare){
        var d=json.createObjectNode().put("id","file_123").put("name","Planilha")
            .put("mimeType","application/vnd.google-apps.spreadsheet").put("ownedByMe",true)
            .put("trashed",false).put("version","12").put("writersCanShare",writersCanShare)
            .put("webViewLink","https://untrusted.example/");
        d.putArray("parents").add("child_folder");return d;
    }
    private ObjectNode permissions(String role){
        var n=json.createObjectNode();n.putArray("permissions").addObject().put("id","permission_id")
            .put("type","user").put("role",role).put("emailAddress",email);
        return n;
    }
    private GoogleDriveFolderAccessService.BrowsePolicy setup(boolean edit,boolean view,String role){
        var actor=new User();actor.setId(8);when(authz.currentUser(auth)).thenReturn(actor);
        var rights=new java.util.ArrayList<GoogleDriveFolderAccessService.Permission>();rights.add(VIEW);
        if(edit)rights.add(EXTERNAL_EDIT);if(view)rights.add(EXTERNAL_VIEW);
        var p=new GoogleDriveFolderAccessService.BrowsePolicy(scope,Set.of("anchor_folder"),Map.of("anchor_folder","Eventos"),
            Map.of("anchor_folder",List.copyOf(rights)));
        when(acl.browsePolicy(auth)).thenReturn(p);
        when(connection.browserAccessToken(scope)).thenReturn("token");
        when(browser.verifyPath("token",p,"anchor_folder","child_folder")).thenReturn(List.of("child_folder","anchor_folder"));
        var identity=new UserSocialIdentity();identity.setProviderSubject("google_member");identity.setVerifiedEmail(email);
        identity.setLoginEnabled(true);identity.setLastVerifiedAt(LocalDateTime.now());
        when(identities.findByUserIdAndProvider(8,"google")).thenReturn(List.of(identity));
        when(google.editorMetadata("token","file_123")).thenReturn(document(false));
        when(google.editorPermissions("token","file_123")).thenReturn(permissions(role));
        return p;
    }
    private GoogleDriveExternalEditorService.Launch open(String mode){
        return service.open(auth,"anchor_folder","child_folder","file_123",mode);
    }
    @Test void launchesOnlyExactNativeDocumentWithExistingWriterAccess(){
        setup(true,false,"writer");
        var launch=open("EDIT");
        assertEquals("https://docs.google.com/spreadsheets/d/file_123/edit",launch.url());
        assertEquals(email,launch.googleEmail());assertEquals("EDIT",launch.mode());
        verify(google,times(2)).editorPermissions("token","file_123");
    }
    @Test void opensDuringContentEditsAndReturnsExistingExpiry(){
        setup(true,false,"writer");
        var expiry=java.time.Instant.now().plusSeconds(1800).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var p=permissions("writer");
        ((ObjectNode)p.path("permissions").get(0)).put("expirationTime",expiry.toString());
        when(google.editorPermissions("token","file_123")).thenReturn(p);
        when(google.editorMetadata("token","file_123")).thenReturn(document(false),document(false).put("version","13"));
        assertEquals(expiry,open("EDIT").expires());
    }
    @Test void viewCannotLaunchExistingWriterOrUpgradeReader(){
        setup(false,true,"writer");
        assertThrows(ResponseStatusException.class,()->open("VIEW"));
        setup(true,false,"reader");
        assertThrows(ResponseStatusException.class,()->open("EDIT"));
    }
    @Test void missingVerifiedIdentityFailsWithoutReadingDocument(){
        setup(true,false,"writer");
        when(identities.findByUserIdAndProvider(8,"google")).thenReturn(List.of());
        assertThrows(ResponseStatusException.class,()->open("EDIT"));
        verify(google,never()).editorMetadata(anyString(),anyString());
    }
    @Test void localPermissionAndHiddenResourceAreEnforced(){
        setup(false,false,"writer");
        assertThrows(ResponseStatusException.class,()->open("EDIT"));
        setup(true,false,"writer");
        when(connection.hiddenUploadResources(scope)).thenReturn(Set.of("file_123"));
        assertThrows(ResponseStatusException.class,()->open("EDIT"));
        verify(google,never()).editorMetadata(anyString(),anyString());
    }
    @Test void refusesPublicOrReshareableDocuments(){
        setup(true,false,"writer");
        var acl=permissions("writer");
        ((com.fasterxml.jackson.databind.node.ArrayNode)acl.path("permissions")).addObject().put("type","anyone").put("role","reader");
        when(google.editorPermissions("token","file_123")).thenReturn(acl);
        assertThrows(ResponseStatusException.class,()->open("EDIT"));
        when(google.editorPermissions("token","file_123")).thenReturn(permissions("writer"));
        when(google.editorMetadata("token","file_123")).thenReturn(document(true));
        assertThrows(ResponseStatusException.class,()->open("EDIT"));
    }
    @Test void rechecksLocalAclAndProviderGrantBeforeReturningLink(){
        var before=setup(true,false,"writer");
        var after=new GoogleDriveFolderAccessService.BrowsePolicy(scope,before.registered(),Map.of());
        when(acl.browsePolicy(auth)).thenReturn(before,after);
        assertThrows(ResponseStatusException.class,()->open("EDIT"));
        setup(true,false,"writer");
        when(google.editorPermissions("token","file_123")).thenReturn(permissions("writer"),permissions("reader"));
        assertThrows(ResponseStatusException.class,()->open("EDIT"));
    }
}
