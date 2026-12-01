package com.Brafurries.API.platform.drive;

import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.Brafurries.API.repository.user.UserSocialIdentityRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static com.Brafurries.API.platform.drive.GoogleDriveBrowserService.*;
import static com.Brafurries.API.platform.drive.GoogleDriveFolderAccessService.Permission.*;

/** Launch only: never creates, upgrades or revokes Google permissions. */
@Service
public class GoogleDriveExternalEditorService {
    private final PlatformAuthorizationService authorization;
    private final UserSocialIdentityRepository identities;
    private final GoogleDriveFolderAccessService acl;
    private final GoogleDriveConnectionService connection;
    private final GoogleDriveBrowserService browser;
    private final GoogleDriveOAuthClient google;
    private final boolean enabled;
    public GoogleDriveExternalEditorService(PlatformAuthorizationService authorization,
            UserSocialIdentityRepository identities,GoogleDriveFolderAccessService acl,
            GoogleDriveConnectionService connection,GoogleDriveBrowserService browser,GoogleDriveOAuthClient google,
            @Value("${GOOGLE_DRIVE_EXTERNAL_EDITOR_ENABLED:false}") boolean enabled){
        this.authorization=authorization;this.identities=identities;this.acl=acl;this.connection=connection;
        this.browser=browser;this.google=google;this.enabled=enabled;
    }
    public record Launch(String url,String googleEmail,String mode,Instant expires){}
    record Identity(String subject,String email){}
    record Document(String mime,String version,boolean writersCanShare){}
    record Permission(String id,String role,Instant expires){}

    public Launch open(Authentication auth,String anchor,String parent,String file,String mode){
        if(!enabled)throw unavailable();
        if(!GoogleDriveConnectionService.validFolderId(anchor)||!GoogleDriveConnectionService.validFolderId(parent)||
            !GoogleDriveConnectionService.validFolderId(file)||file.equals(parent)||
            mode==null||!List.of("VIEW","EDIT").contains(mode))throw inaccessible();
        boolean edit="EDIT".equals(mode);
        int actor=authorization.currentUser(auth).getId();
        var policy=acl.browsePolicy(auth);
        requireAnchor(policy,anchor);
        requireResource(policy,anchor,parent,file);
        try{
            String token=connection.browserAccessToken(policy.scope());
            var path=browser.verifyPath(token,policy,anchor,parent);
            requirePermission(policy,path,edit);
            var identity=identity(actor);
            var document=verifyDocument(google.editorMetadata(token,file),file,parent);
            var permission=permission(google.editorPermissions(token,file),identity,policy,document,edit);
            if(!path.equals(browser.verifyPath(token,policy,anchor,parent)))throw inaccessible();
            var fresh=verifyDocument(google.editorMetadata(token,file),file,parent);
            if(!document.mime().equals(fresh.mime())||document.writersCanShare()!=fresh.writersCanShare())throw inaccessible();
            if(!permission.equals(permission(google.editorPermissions(token,file),identity,policy,document,edit)))throw inaccessible();
            var after=acl.browsePolicy(auth);
            if(!policy.equals(after)||authorization.currentUser(auth).getId()!=actor||!identity.equals(identity(actor)))throw inaccessible();
            requireResource(after,anchor,parent,file);requirePermission(after,path,edit);
            if(path.stream().anyMatch(connection.hiddenUploadResources(after.scope())::contains))throw inaccessible();
            // Construct only a first-party editor URL for this validated resource ID.
            // The browser still signs into Google with its own account.
            return new Launch(editorUrl(document.mime(),file),identity.email(),mode,permission.expires());
        }catch(GoogleDriveOAuthClient.ProviderFailure ex){
            if(ex.status==403||ex.status==404)throw inaccessible();
            throw unavailable();
        }
    }
    private Identity identity(int actor){
        var rows=identities.findByUserIdAndProvider(actor,"google");
        if(rows.size()!=1)throw linkRequired();
        var row=rows.getFirst();
        String subject=row.getProviderSubject(),email=row.getVerifiedEmail();
        if(subject==null||!subject.matches("[A-Za-z0-9_-]{1,128}")||email==null||email.length()>255||
            !email.matches("[^\\s@]+@[^\\s@]+")||!Boolean.TRUE.equals(row.getLoginEnabled())||row.getLastVerifiedAt()==null)
            throw linkRequired();
        return new Identity(subject,email.toLowerCase(Locale.ROOT));
    }
    private void requireResource(GoogleDriveFolderAccessService.BrowsePolicy p,String anchor,String parent,String file){
        requireAnchor(p,anchor);
        var hidden=connection.hiddenUploadResources(p.scope());
        if(file.equals(p.scope().rootId())||parent.equals(p.scope().rootId())||p.registered().contains(file)||
            hidden.contains(file)||hidden.contains(parent))throw inaccessible();
    }
    private static void requirePermission(GoogleDriveFolderAccessService.BrowsePolicy policy,List<String> path,boolean edit){
        if(path.isEmpty()||!operationAllowed(policy,path,edit?EXTERNAL_EDIT:EXTERNAL_VIEW)||
            path.stream().anyMatch(id->policy.registered().contains(id)&&!policy.canView(id)))throw inaccessible();
    }
    static Document verifyDocument(JsonNode n,String file,String parent){
        if(n==null||!file.equals(n.path("id").asText())||!parent.equals(singleParent(n))||!isOwnedLive(n)||
            n.hasNonNull("driveId")||!nativeDocument(n.path("mimeType").asText(""))||
            !GoogleDriveRenameService.validVersion(n.path("version").asText(""))||!n.path("writersCanShare").isBoolean())throw inaccessible();
        return new Document(n.path("mimeType").asText(),n.path("version").asText(),n.path("writersCanShare").asBoolean());
    }
    static Permission permission(JsonNode response,Identity identity,GoogleDriveFolderAccessService.BrowsePolicy policy,
            Document document,boolean edit){
        // Only a fully inspected small ACL is supported. Do not infer a grant via groups,
        // domain, link sharing, pending ownership, or unknown/expired roles.
        if(response==null||!response.path("permissions").isArray()||response.path("permissions").size()>100||
            !response.path("nextPageToken").asText("").isBlank())throw sharingRequired();
        Permission found=null;
        for(var p:response.path("permissions")){
            if(p.path("deleted").asBoolean(false))continue;
            if(!"user".equals(p.path("type").asText()))throw sharingRequired();
            if(!identity.email().equalsIgnoreCase(p.path("emailAddress").asText("")))continue;
            if(found!=null||p.path("pendingOwner").asBoolean(false))throw sharingRequired();
            String expiration=p.path("expirationTime").asText("");
            Instant expires=null;
            if(!expiration.isBlank()){
                try{expires=Instant.parse(expiration);if(!expires.isAfter(Instant.now()))throw sharingRequired();}
                catch(java.time.format.DateTimeParseException ex){throw sharingRequired();}
            }
            String role=p.path("role").asText(""),id=p.path("id").asText("");
            boolean institutionalOwner="owner".equals(role)&&policy.owner()&&identity.subject().equals(policy.scope().subject());
            boolean allowed=edit?(institutionalOwner||("writer".equals(role)&&!document.writersCanShare())):"reader".equals(role);
            if(!allowed||id.isBlank()||id.length()>255)throw sharingRequired();
            found=new Permission(id,role,expires);
        }
        if(found==null)throw sharingRequired();
        return found;
    }
    static boolean nativeDocument(String mime){
        return List.of("application/vnd.google-apps.document","application/vnd.google-apps.spreadsheet",
            "application/vnd.google-apps.presentation").contains(mime);
    }
    static String editorUrl(String mime,String id){
        if(!GoogleDriveConnectionService.validFolderId(id))throw inaccessible();
        String type=switch(mime){
            case "application/vnd.google-apps.document" -> "document";
            case "application/vnd.google-apps.spreadsheet" -> "spreadsheets";
            case "application/vnd.google-apps.presentation" -> "presentation";
            default -> throw inaccessible();
        };
        return "https://docs.google.com/"+type+"/d/"+id+"/edit";
    }
    private static ResponseStatusException linkRequired(){return new ResponseStatusException(HttpStatus.CONFLICT,"GOOGLE_LINK_REQUIRED");}
    private static ResponseStatusException sharingRequired(){return new ResponseStatusException(HttpStatus.CONFLICT,"GOOGLE_EDITOR_ACCESS_REQUIRED");}
    private static ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Editor Google indisponível");}
}
