package com.Brafurries.API.platform.drive;

import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.Brafurries.API.repository.user.UserSocialIdentityRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static com.Brafurries.API.platform.drive.GoogleDriveBrowserService.*;
import static com.Brafurries.API.platform.drive.GoogleDriveFolderAccessService.Permission.*;
import static com.Brafurries.API.platform.drive.GoogleDriveExternalGrantLedger.conflict;

@Service
public class GoogleDriveExternalGrantService {
    private final GoogleDriveExternalGrantLedger ledger;
    private final PlatformAuthorizationService authorization;
    private final UserSocialIdentityRepository identities;
    private final GoogleDriveFolderAccessService acl;
    private final GoogleDriveConnectionService connection;
    private final GoogleDriveBrowserService browser;
    private final GoogleDriveOAuthClient google;
    private final boolean enabled;

    public GoogleDriveExternalGrantService(GoogleDriveExternalGrantLedger ledger,PlatformAuthorizationService authorization,
            UserSocialIdentityRepository identities,GoogleDriveFolderAccessService acl,GoogleDriveConnectionService connection,
            GoogleDriveBrowserService browser,GoogleDriveOAuthClient google,
            @Value("${GOOGLE_DRIVE_EXTERNAL_GRANT_ENABLED:false}") boolean enabled,
            @Value("${GOOGLE_DRIVE_EXTERNAL_RECONCILE_ENABLED:false}") boolean reconcileEnabled){
        this.ledger=ledger;this.authorization=authorization;this.identities=identities;this.acl=acl;
        this.connection=connection;this.browser=browser;this.google=google;this.enabled=enabled&&reconcileEnabled;
    }

    record Recipient(String subject,String email){}
    public record Lease(String id,Instant expires,String url,String googleEmail,String mode){}
    boolean available(){return enabled;}
    record Target(int actor,GoogleDriveConnectionService.FolderScope scope,String anchor,String parent,String file,String mode,Recipient recipient){}

    Target prepare(Authentication auth,String anchor,String parent,String file,String mode){
        if(!enabled)throw unavailable();
        if(!GoogleDriveConnectionService.validFolderId(anchor)||!GoogleDriveConnectionService.validFolderId(parent)||
            !GoogleDriveConnectionService.validFolderId(file)||file.equals(parent)||mode==null||!List.of("VIEW","EDIT").contains(mode))
            throw inaccessible();
        int actor=authorization.currentUser(auth).getId();
        var policy=acl.browsePolicy(auth);
        // The institutional owner needs no additional Google ACL.
        if(policy.owner())throw inaccessible();
        var recipient=recipient(actor,false);
        if(recipient.subject().equals(policy.scope().subject()))throw inaccessible();
        requireAnchor(policy,anchor);
        var hidden=connection.hiddenUploadResources(policy.scope());
        if(policy.registered().contains(file)||file.equals(policy.scope().rootId())||
            parent.equals(policy.scope().rootId())||hidden.contains(file)||hidden.contains(parent))throw inaccessible();
        return new Target(actor,policy.scope(),anchor,parent,file,mode,recipient);
    }

    // A one-time Google proof must match the exact prepared target and linked identity.
    Lease grant(Authentication auth,Target target,Recipient proven){
        if(target==null||!target.recipient().equals(proven)||
            !target.equals(prepare(auth,target.anchor(),target.parent(),target.file(),target.mode())))throw inaccessible();
        int actor=target.actor();
        String anchor=target.anchor(),parent=target.parent(),file=target.file(),mode=target.mode();
        var recipient=target.recipient();
        var policy=acl.browsePolicy(auth);
        if(!target.scope().equals(policy.scope()))throw inaccessible();
        String role="EDIT".equals(mode)?"writer":"reader";
        var expiry=Instant.now().plusSeconds(1800).truncatedTo(ChronoUnit.SECONDS);
        var g=new GoogleDriveExternalGrantLedger.Grant(UUID.randomUUID().toString(),policy.scope(),anchor,parent,file,
            actor,recipient.subject(),recipient.email(),null,role,expiry,"GRANTING");
        boolean reserved=false,attempted=false;String permission=null;
        try{
            String token=connection.browserAccessToken(g.scope());
            var first=eligible(g,policy,token);
            requireManagedAcl(google.editorPermissions(token,file),g,ledger.activeForFile(g.scope(),file),null);
            try{ledger.reserve(g);}catch(DuplicateKeyException ex){throw conflict();}
            reserved=true;
            var current=acl.browsePolicy(auth);
            if(!policy.equals(current)||authorization.currentUser(auth).getId()!=actor||
                !recipient.equals(recipient(actor,false))||!first.mime().equals(eligible(g,current,token).mime()))throw inaccessible();
            // Other collaborators may edit content (and advance its version) while
            // we hold the ACL mutation slot. Validate scope, type and sharing policy,
            // not the document's content version.
            var existing=ledger.activeForFile(g.scope(),file);
            requireManagedAcl(google.editorPermissions(token,file),g,existing,null);
            // Only our own new, expiring individual permission may be created.
            attempted=true;
            var response=google.createEditorPermission(token,file,g.email(),g.role(),g.expires());
            if(response!=null&&GoogleDriveOAuthClient.validPermissionId(response.path("id").asText(""))&&
                "user".equals(response.path("type").asText())&&g.email().equalsIgnoreCase(response.path("emailAddress").asText(""))&&
                g.role().equals(response.path("role").asText()))permission=response.path("id").asText();
            if(permission!=null)ledger.rememberPermission(g,permission);
            if(permission==null||!matches(response,g,permission))throw conflict();
            var confirmed=requireManagedAcl(google.editorPermissions(token,file),g,existing,permission);
            if(confirmed==null||!matches(confirmed,g,permission))throw conflict();
            var after=acl.browsePolicy(auth);
            if(!policy.equals(after)||authorization.currentUser(auth).getId()!=actor||
                !recipient.equals(recipient(actor,false)))throw inaccessible();
            var finalDocument=eligible(g,after,token);
            if(!first.mime().equals(finalDocument.mime())||!g.expires().isAfter(Instant.now())||!matches(requireManagedAcl(google.editorPermissions(token,file),g,existing,permission),g,permission))throw conflict();
            ledger.activate(g,permission);
            return new Lease(g.id(),g.expires(),GoogleDriveExternalEditorService.editorUrl(finalDocument.mime(),file),recipient.email(),mode);
        }catch(RuntimeException ex){
            if(reserved)ledger.failedGrant(g,attempted,permission);
            if(ex instanceof GoogleDriveOAuthClient.ProviderFailure)throw unavailable();
            throw ex;
        }
    }

    // Reconcile a previously claimed durable record. A removed user/role is
    // evaluated through the same policy, never by inventing Authentication.
    void reconcile(GoogleDriveExternalGrantLedger.Grant g){
        if(!GoogleDriveOAuthClient.validPermissionId(g.permission())){ledger.uncertain(g);return;}
        try{
            String token=connection.browserAccessToken(g.scope());
            var metadata=google.editorMetadata(token,g.file());
            if(metadata==null||!g.file().equals(metadata.path("id").asText())||
                !metadata.path("ownedByMe").asBoolean(false)||metadata.hasNonNull("driveId")||
                !GoogleDriveExternalEditorService.nativeDocument(metadata.path("mimeType").asText(""))){
                ledger.uncertain(g);return;
            }
            var p=lookup(google.editorPermissions(token,g.file()),g,g.permission());
            if(p==null){
                // A transient list during another collaborator's ACL write is not
                // proof of removal. Acquire the same mutation slot and re-list.
                if("ACTIVE".equals(g.status()))ledger.beginRevoke(g);
                var confirmed=lookup(google.editorPermissions(token,g.file()),g,g.permission());
                if(confirmed==null)ledger.revoked(g);
                else if(!matches(confirmed,g,g.permission()))ledger.uncertain(g);
                else ledger.defer(g);
                return;
            }
            if(!matches(p,g,g.permission())){ledger.uncertain(g);return;}
            boolean revoke="REVOKING".equals(g.status())||!g.expires().isAfter(Instant.now())||ledger.revocationRequested(g);
            if(!revoke){
                try{
                    var identity=recipient(g.actor(),false);
                    if(!g.subject().equals(identity.subject())||!g.email().equals(identity.email()))revoke=true;
                    else eligible(g,acl.browsePolicyForUser(g.actor()),token);
                }catch(ResponseStatusException ex){
                    if(ex.getStatusCode()==HttpStatus.FORBIDDEN||ex.getStatusCode()==HttpStatus.NOT_FOUND||
                        ex.getStatusCode()==HttpStatus.UNAUTHORIZED||ex.getStatusCode()==HttpStatus.CONFLICT)revoke=true;
                    else throw ex;
                }catch(GoogleDriveOAuthClient.ProviderFailure ex){
                    if(ex.status==403||ex.status==404)revoke=true;else throw ex;
                }
            }
            if(!revoke){ledger.defer(g);return;}
            if("ACTIVE".equals(g.status()))ledger.beginRevoke(g);
            // Re-list before delete. Never delete a different/replaced permission,
            // nor infer ownership of an ambiguous permission from email alone.
            var fresh=lookup(google.editorPermissions(token,g.file()),g,g.permission());
            if(fresh!=null){
                if(!matches(fresh,g,g.permission())){ledger.uncertain(g);return;}
                google.deleteEditorPermission(token,g.file(),g.permission());
            }
            if(lookup(google.editorPermissions(token,g.file()),g,g.permission())!=null){ledger.defer(g);return;}
            ledger.revoked(g);
        }catch(GoogleDriveOAuthClient.ProviderFailure ex){
            // A 404 may mean inaccessible, not deleted. Retry without claiming success.
            ledger.defer(g);
        }catch(ResponseStatusException ex){
            // Scope/config/network loss cannot prove provider revocation.
            ledger.defer(g);
        }
    }

    private GoogleDriveExternalEditorService.Document eligible(GoogleDriveExternalGrantLedger.Grant g,
            GoogleDriveFolderAccessService.BrowsePolicy policy,String token){
        if(!g.scope().equals(policy.scope())||policy.owner()||policy.registered().contains(g.file())||
            g.file().equals(policy.scope().rootId())||g.parent().equals(policy.scope().rootId()))throw inaccessible();
        requireAnchor(policy,g.anchor());
        var hidden=connection.hiddenUploadResources(policy.scope());
        if(hidden.contains(g.file())||hidden.contains(g.parent()))throw inaccessible();
        var path=browser.verifyPath(token,policy,g.anchor(),g.parent());
        if(path.isEmpty()||!operationAllowed(policy,path,"writer".equals(g.role())?EXTERNAL_EDIT:EXTERNAL_VIEW)||
            path.stream().anyMatch(id->hidden.contains(id)||(policy.registered().contains(id)&&!policy.canView(id))))throw inaccessible();
        var doc=GoogleDriveExternalEditorService.verifyDocument(google.editorMetadata(token,g.file()),g.file(),g.parent());
        if(doc.writersCanShare())throw inaccessible();
        return doc;
    }

    Recipient recipient(int actor,boolean fresh){
        var rows=identities.findByUserIdAndProvider(actor,"google");
        if(rows.size()!=1)throw inaccessible();
        var row=rows.getFirst();
        String sub=row.getProviderSubject(),email=row.getVerifiedEmail();
        // Pilot restricts to verified consumer Gmail identities; Workspace
        // account reassignment needs stronger fresh identity proof.
        if(sub==null||!sub.matches("[A-Za-z0-9_-]{1,128}")||email==null||email.length()>255||
            !email.toLowerCase(Locale.ROOT).matches("[a-z0-9.]+@gmail\\.com")||
            !Boolean.TRUE.equals(row.getLoginEnabled())||row.getLastVerifiedAt()==null)throw inaccessible();
        if(fresh){
            var now=LocalDateTime.now(ZoneOffset.UTC);
            if(row.getLastVerifiedAt().isBefore(now.minusMinutes(15))||row.getLastVerifiedAt().isAfter(now.plusMinutes(1)))throw inaccessible();
        }
        return new Recipient(sub,email.toLowerCase(Locale.ROOT));
    }
    /** Only the institutional owner and exactly the recorded direct leases
     * may be present. No preexisting/manual grants are adopted. */
    static JsonNode requireManagedAcl(JsonNode response,GoogleDriveExternalGrantLedger.Grant next,
            List<GoogleDriveExternalGrantLedger.Grant> existing,String newPermission){
        if(response==null||!response.path("permissions").isArray()||
            !response.path("nextPageToken").asText("").isBlank()||existing.size()>=10)throw conflict();
        var expected=new HashMap<String,GoogleDriveExternalGrantLedger.Grant>();
        var subjects=new HashSet<String>();
        var emails=new HashSet<String>();
        subjects.add(next.subject());emails.add(next.email().toLowerCase(Locale.ROOT));
        Instant now=Instant.now();
        for(var g:existing){
            if(!"ACTIVE".equals(g.status())||!g.scope().equals(next.scope())||!g.file().equals(next.file())||
                !g.parent().equals(next.parent())||!g.expires().isAfter(now)||
                !GoogleDriveOAuthClient.validPermissionId(g.permission())||!subjects.add(g.subject())||
                !emails.add(g.email().toLowerCase(Locale.ROOT))||expected.put(g.permission(),g)!=null)throw conflict();
        }
        if(newPermission!=null&&(!GoogleDriveOAuthClient.validPermissionId(newPermission)||
            expected.put(newPermission,next)!=null||!next.expires().isAfter(now)))throw conflict();
        if(response.path("permissions").size()!=expected.size()+1)throw conflict();
        int owners=0;
        JsonNode added=null;
        for(var p:response.path("permissions")){
            if(!"user".equals(p.path("type").asText())||p.path("deleted").asBoolean(false)||
                p.path("pendingOwner").asBoolean(false)||p.path("permissionDetails").isArray()&&
                java.util.stream.StreamSupport.stream(p.path("permissionDetails").spliterator(),false)
                    .anyMatch(detail->detail.path("inherited").asBoolean(false)))throw conflict();
            if("owner".equals(p.path("role").asText())){
                if(++owners!=1||emails.contains(p.path("emailAddress").asText("").toLowerCase(Locale.ROOT)))throw conflict();
                continue;
            }
            String id=p.path("id").asText("");
            var g=expected.remove(id);
            if(g==null||!matches(p,g,id))throw conflict();
            if(id.equals(newPermission))added=p;
        }
        if(owners!=1||!expected.isEmpty()||(newPermission!=null&&added==null))throw conflict();
        return added;
    }
    static JsonNode lookup(JsonNode response,GoogleDriveExternalGrantLedger.Grant g,String id){
        if(response==null||!response.path("permissions").isArray()||response.path("permissions").size()>100||
            !response.path("nextPageToken").asText("").isBlank())throw unavailable();
        JsonNode result=null;
        for(var p:response.path("permissions")){
            if(id.equals(p.path("id").asText())){
                if(result!=null)throw conflict();
                result=p;
            }else if(g.email().equalsIgnoreCase(p.path("emailAddress").asText(""))&&!p.path("deleted").asBoolean(false)){
                throw conflict();
            }
        }
        return result;
    }
    static boolean matches(JsonNode p,GoogleDriveExternalGrantLedger.Grant g,String id){
        if(p==null||!id.equals(p.path("id").asText())||!"user".equals(p.path("type").asText())||
            !g.email().equalsIgnoreCase(p.path("emailAddress").asText(""))||!g.role().equals(p.path("role").asText())||
            p.path("deleted").asBoolean(false)||p.path("pendingOwner").asBoolean(false)||
            p.path("permissionDetails").isArray()&&java.util.stream.StreamSupport.stream(p.path("permissionDetails").spliterator(),false)
                .anyMatch(detail->detail.path("inherited").asBoolean(false)))return false;
        try{return g.expires().equals(Instant.parse(p.path("expirationTime").asText("")));}
        catch(java.time.format.DateTimeParseException ex){return false;}
    }
    private static ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Acesso externo indisponível");}
}
