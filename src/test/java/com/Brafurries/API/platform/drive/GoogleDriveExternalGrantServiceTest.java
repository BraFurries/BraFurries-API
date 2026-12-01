package com.Brafurries.API.platform.drive;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.entity.user.UserSocialIdentity;
import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.Brafurries.API.repository.user.UserSocialIdentityRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import static com.Brafurries.API.platform.drive.GoogleDriveFolderAccessService.Permission.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleDriveExternalGrantServiceTest {
    private final GoogleDriveExternalGrantLedger ledger=mock(GoogleDriveExternalGrantLedger.class);
    private final PlatformAuthorizationService authorization=mock(PlatformAuthorizationService.class);
    private final UserSocialIdentityRepository identities=mock(UserSocialIdentityRepository.class);
    private final GoogleDriveFolderAccessService acl=mock(GoogleDriveFolderAccessService.class);
    private final GoogleDriveConnectionService connection=mock(GoogleDriveConnectionService.class);
    private final GoogleDriveBrowserService browser=mock(GoogleDriveBrowserService.class);
    private final GoogleDriveOAuthClient google=mock(GoogleDriveOAuthClient.class);
    private final Authentication auth=mock(Authentication.class);
    private final ObjectMapper json=new ObjectMapper();
    private final GoogleDriveConnectionService.FolderScope scope=new GoogleDriveConnectionService.FolderScope("institution","root_folder");
    private final GoogleDriveExternalGrantService service=new GoogleDriveExternalGrantService(ledger,authorization,identities,acl,connection,browser,google,true,true);
    private final Instant expiry=Instant.now().plusSeconds(1800).truncatedTo(ChronoUnit.SECONDS);
    private final GoogleDriveExternalGrantLedger.Grant grant=new GoogleDriveExternalGrantLedger.Grant(
        "d15410a1-af3b-4d6f-9941-f8ade811b110",scope,"anchor_folder","child_folder","file_123",8,
        "google_member","member@gmail.com","permission_id","writer",expiry,"ACTIVE");
    private ObjectNode metadata(){
        var n=json.createObjectNode().put("id","file_123").put("name","Planilha")
            .put("mimeType","application/vnd.google-apps.spreadsheet").put("ownedByMe",true)
            .put("trashed",false).put("version","12").put("writersCanShare",false);
        n.putArray("parents").add("child_folder");return n;
    }
    private ObjectNode permission(Instant expires){
        return json.createObjectNode().put("id","permission_id").put("type","user").put("role","writer")
            .put("emailAddress","member@gmail.com").put("expirationTime",expires.toString());
    }
    private ObjectNode privateAcl(){
        var n=json.createObjectNode();n.putArray("permissions").addObject().put("id","owner_id").put("type","user").put("role","owner");
        return n;
    }
    private ObjectNode sharedAcl(Instant expires){
        var n=privateAcl();((com.fasterxml.jackson.databind.node.ArrayNode)n.path("permissions")).add(permission(expires));return n;
    }
    private void setup(boolean allowed){
        var actor=new User();actor.setId(8);when(authorization.currentUser(auth)).thenReturn(actor);
        var rights=allowed?List.of(VIEW,EXTERNAL_EDIT):List.of(VIEW);
        var p=new GoogleDriveFolderAccessService.BrowsePolicy(scope,Set.of("anchor_folder"),Map.of("anchor_folder","Eventos"),
            Map.of("anchor_folder",rights));
        when(acl.browsePolicy(auth)).thenReturn(p);when(acl.browsePolicyForUser(8)).thenReturn(p);
        when(connection.browserAccessToken(scope)).thenReturn("token");
        when(connection.hiddenUploadResources(scope)).thenReturn(Set.of());
        when(browser.verifyPath("token",p,"anchor_folder","child_folder")).thenReturn(List.of("child_folder","anchor_folder"));
        var identity=new UserSocialIdentity();identity.setProviderSubject("google_member");identity.setVerifiedEmail("member@gmail.com");
        identity.setLoginEnabled(true);identity.setLastVerifiedAt(LocalDateTime.now(ZoneOffset.UTC));
        when(identities.findByUserIdAndProvider(8,"google")).thenReturn(List.of(identity));
        when(google.editorMetadata("token","file_123")).thenReturn(metadata());
        when(google.editorPermissions("token","file_123")).thenReturn(sharedAcl(expiry));
    }
    private GoogleDriveExternalGrantService.Lease issue(){
        var target=service.prepare(auth,"anchor_folder","child_folder","file_123","EDIT");
        return service.grant(auth,target,new GoogleDriveExternalGrantService.Recipient("google_member","member@gmail.com"));
    }
    @Test void rejectsDifferentProvenGoogleIdentityBeforeMutation(){
        setup(true);
        var target=service.prepare(auth,"anchor_folder","child_folder","file_123","EDIT");
        assertThrows(ResponseStatusException.class,()->service.grant(auth,target,new GoogleDriveExternalGrantService.Recipient("other","member@gmail.com")));
        verify(ledger,never()).reserve(any());
        verifyNoInteractions(google);
    }
    @Test void lostRoleRevokesOnlyExactRecordedPermission(){
        setup(false);
        when(google.editorPermissions("token","file_123")).thenReturn(sharedAcl(expiry),sharedAcl(expiry),privateAcl());
        service.reconcile(grant);
        var order=inOrder(ledger,google);
        order.verify(ledger).beginRevoke(grant);
        order.verify(google).deleteEditorPermission("token","file_123","permission_id");
        order.verify(ledger).revoked(grant);
    }
    @Test void ownerRequestEndsOnlyTheCurrentLeaseEvenWhenLocalPolicyStillAllows(){
        setup(true);
        when(ledger.revocationRequested(grant)).thenReturn(true);
        when(google.editorPermissions("token","file_123")).thenReturn(sharedAcl(expiry),sharedAcl(expiry),privateAcl());
        service.reconcile(grant);
        verify(ledger).beginRevoke(grant);
        verify(google).deleteEditorPermission("token","file_123","permission_id");
        verify(ledger).revoked(grant);
    }
    @Test void matchingActiveGrantIsRetainedWhenPolicyStillAllows(){
        setup(true);service.reconcile(grant);
        verify(ledger).defer(grant);verify(google,never()).deleteEditorPermission(anyString(),anyString(),anyString());
    }
    @Test void doesNotRemoveExternallyChangedGrant(){
        setup(false);when(google.editorPermissions("token","file_123")).thenReturn(sharedAcl(expiry.plusSeconds(60)));
        service.reconcile(grant);verify(ledger).uncertain(grant);
        verify(google,never()).deleteEditorPermission(anyString(),anyString(),anyString());
    }
    @Test void providerNotFoundDoesNotProveRevocation(){
        setup(false);when(google.editorMetadata("token","file_123")).thenThrow(new GoogleDriveOAuthClient.ProviderFailure(404));
        service.reconcile(grant);verify(ledger).defer(grant);verify(ledger,never()).revoked(any());
    }
    @Test void neverAdoptsExistingSharedPermission(){
        setup(true);
        assertThrows(ResponseStatusException.class,()->issue());
        verify(ledger,never()).reserve(any());
        verify(google,never()).createEditorPermission(anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void durableReservationPrecedesNativeCreate(){
        setup(true);
        var actualExpiry=new java.util.concurrent.atomic.AtomicReference<Instant>();
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        when(google.editorPermissions("token","file_123")).thenAnswer(inv->calls.incrementAndGet()<=2?privateAcl():sharedAcl(actualExpiry.get()));
        when(google.createEditorPermission(eq("token"),eq("file_123"),eq("member@gmail.com"),eq("writer"),any(Instant.class)))
            .thenAnswer(inv->{actualExpiry.set(inv.getArgument(4));return permission(actualExpiry.get());});
        var result=issue();
        assertEquals(actualExpiry.get(),result.expires());
        var order=inOrder(ledger,google);
        order.verify(ledger).reserve(any());order.verify(google).createEditorPermission(eq("token"),eq("file_123"),eq("member@gmail.com"),eq("writer"),any());
        order.verify(ledger).rememberPermission(any(),eq("permission_id"));
        order.verify(ledger).activate(any(),eq("permission_id"));
    }
    private GoogleDriveExternalGrantLedger.Grant otherGrant(){
        return new GoogleDriveExternalGrantLedger.Grant("other-operation",scope,"anchor_folder","child_folder",
            "file_123",9,"google_other","other@gmail.com","permission_other","reader",expiry,"ACTIVE");
    }
    private ObjectNode otherAcl(){
        var n=privateAcl();
        ((com.fasterxml.jackson.databind.node.ArrayNode)n.path("permissions")).add(
            permission(expiry).put("id","permission_other").put("emailAddress","other@gmail.com").put("role","reader"));
        return n;
    }
    @Test void secondCollaboratorCanJoinWhileFirstEdits(){
        setup(true);
        when(ledger.activeForFile(scope,"file_123")).thenReturn(List.of(otherGrant()));
        when(google.editorMetadata("token","file_123")).thenReturn(metadata(),metadata().put("version","13"),metadata().put("version","14"));
        var actualExpiry=new java.util.concurrent.atomic.AtomicReference<Instant>();
        when(google.editorPermissions("token","file_123")).thenAnswer(inv->{
            var n=otherAcl();
            if(actualExpiry.get()!=null)((com.fasterxml.jackson.databind.node.ArrayNode)n.path("permissions")).add(permission(actualExpiry.get()));
            return n;
        });
        when(google.createEditorPermission(eq("token"),eq("file_123"),eq("member@gmail.com"),eq("writer"),any(Instant.class)))
            .thenAnswer(inv->{actualExpiry.set(inv.getArgument(4));return permission(actualExpiry.get());});
        var result=issue();
        assertEquals(actualExpiry.get(),result.expires());
        verify(ledger).activate(any(),eq("permission_id"));
        verify(google,never()).deleteEditorPermission(anyString(),anyString(),anyString());
    }
    @Test void refusesUnknownOrChangedOtherCollaborator(){
        setup(true);
        when(ledger.activeForFile(scope,"file_123")).thenReturn(List.of(otherGrant()));
        var changed=otherAcl();
        ((ObjectNode)changed.path("permissions").get(1)).put("role","writer");
        when(google.editorPermissions("token","file_123")).thenReturn(changed);
        assertThrows(ResponseStatusException.class,()->issue());
        verify(ledger,never()).reserve(any());
        verify(google,never()).createEditorPermission(anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void revokingOneCollaboratorDoesNotDeleteAnother(){
        setup(false);
        var both=otherAcl();
        ((com.fasterxml.jackson.databind.node.ArrayNode)both.path("permissions")).add(permission(expiry));
        when(google.editorPermissions("token","file_123")).thenReturn(both,both,otherAcl());
        service.reconcile(grant);
        verify(google).deleteEditorPermission("token","file_123","permission_id");
        verify(google,never()).deleteEditorPermission("token","file_123","permission_other");
        verify(ledger).revoked(grant);
    }
    @Test void busyMutationSlotDefersRevocation(){
        setup(false);
        doThrow(GoogleDriveExternalGrantLedger.conflict()).when(ledger).beginRevoke(grant);
        service.reconcile(grant);
        verify(ledger).defer(grant);
        verify(google,never()).deleteEditorPermission(anyString(),anyString(),anyString());
    }
    @Test void unknownCreateOutcomeIsRecordedAndNotRepeated(){
        setup(true);when(google.editorPermissions("token","file_123")).thenReturn(privateAcl());
        when(google.createEditorPermission(anyString(),anyString(),anyString(),anyString(),any()))
            .thenThrow(new GoogleDriveOAuthClient.ProviderFailure(0));
        assertThrows(ResponseStatusException.class,()->issue());
        verify(ledger).failedGrant(any(),eq(true),isNull());
        verify(google,times(1)).createEditorPermission(anyString(),anyString(),anyString(),anyString(),any());
    }
}
