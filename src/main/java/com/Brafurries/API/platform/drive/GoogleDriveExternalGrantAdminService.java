package com.Brafurries.API.platform.drive;

import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static com.Brafurries.API.platform.drive.GoogleDriveBrowserService.inaccessible;
import static com.Brafurries.API.platform.drive.GoogleDriveExternalGrantLedger.conflict;

@Service
public class GoogleDriveExternalGrantAdminService {
    private final PlatformAuthorizationService authorization;
    private final GoogleDriveConnectionService connection;
    private final GoogleDriveExternalGrantLedger ledger;
    private final GoogleDriveOAuthClient google;
    private final boolean enabled;
    private final boolean workerEnabled;
    private final Semaphore verificationSlots=new Semaphore(2);

    public GoogleDriveExternalGrantAdminService(PlatformAuthorizationService authorization,
            GoogleDriveConnectionService connection,GoogleDriveExternalGrantLedger ledger,GoogleDriveOAuthClient google,
            @Value("${GOOGLE_DRIVE_EXTERNAL_ADMIN_ENABLED:false}") boolean enabled,
            @Value("${GOOGLE_DRIVE_EXTERNAL_RECONCILE_ENABLED:false}") boolean workerEnabled){
        this.authorization=authorization;this.connection=connection;this.ledger=ledger;this.google=google;
        this.enabled=enabled;this.workerEnabled=workerEnabled;
    }

    public record Capability(boolean enabled){}
    public record Item(String id,String fileId,int userId,String googleEmail,String role,String status,
        Instant expires,boolean revocationRequested,boolean canRequestRevocation,boolean canVerifyAbsence){}
    public record Page(List<Item> items,String nextCursor){}
    public record Result(String status){}

    public Capability capability(Authentication auth){
        authorization.requireOwner(auth);
        return new Capability(enabled);
    }
    public Page list(Authentication auth,String cursor){
        requireOwner(auth);
        if(cursor!=null&&!GoogleDriveUploadPolicy.validSessionId(cursor))throw inaccessible();
        var scope=connection.folderScope();
        var rows=ledger.adminPage(scope,cursor);
        var items=rows.stream().limit(20).map(g->{
            boolean requested=ledger.revocationRequested(g);
            return new Item(g.id(),g.file(),g.actor(),g.email(),g.role(),g.status(),g.expires(),requested,
                workerEnabled&&GoogleDriveOAuthClient.validPermissionId(g.permission())&&
                    (("ACTIVE".equals(g.status())&&!requested)||"RECONCILE_REQUIRED".equals(g.status())),
                canVerify(g,Instant.now()));
        }).toList();
        requireOwner(auth);
        if(!scope.equals(connection.folderScope()))throw inaccessible();
        return new Page(items,rows.size()>20?rows.get(19).id():null);
    }

    public Result requestRevocation(Authentication auth,String id){
        int owner=requireOwner(auth);
        if(!workerEnabled)throw unavailable();
        var g=load(id);
        if(owner!=requireOwner(auth)||!g.scope().equals(connection.folderScope()))throw inaccessible();
        ledger.requestRevocation(g,owner);
        return new Result("REVOCATION_REQUESTED");
    }

    public Result verifyAbsence(Authentication auth,String id){
        int owner=requireOwner(auth);
        var g=load(id);
        if(!canVerify(g,Instant.now()))throw conflict();
        if(!verificationSlots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Verificações em andamento");
        try{
            // Unknown permission IDs are never guessed, adopted or deleted.
            // Require two complete ACL reads and the same institutional resource.
            String token=connection.browserAccessToken(g.scope());
            verifyResource(google.editorMetadata(token,g.file()),g);
            requireAbsent(google.editorPermissions(token,g.file()),g.email());
            verifyResource(google.editorMetadata(token,g.file()),g);
            requireAbsent(google.editorPermissions(token,g.file()),g.email());
            if(owner!=requireOwner(auth)||!g.scope().equals(connection.folderScope()))throw inaccessible();
            ledger.resolveAbsent(g,owner);
            return new Result("ABSENCE_CONFIRMED");
        }catch(GoogleDriveOAuthClient.ProviderFailure ex){
            // No access/404 is not proof of absence.
            throw unavailable();
        }finally{verificationSlots.release();}
    }
    private GoogleDriveExternalGrantLedger.Grant load(String id){
        if(!GoogleDriveUploadPolicy.validSessionId(id))throw inaccessible();
        var scope=connection.folderScope();
        var g=ledger.find(id);
        if(g==null||!scope.equals(g.scope()))throw inaccessible();
        return g;
    }
    static boolean canVerify(GoogleDriveExternalGrantLedger.Grant g,Instant now){
        return "RECONCILE_REQUIRED".equals(g.status())&&g.permission()==null&&
            !g.expires().plusSeconds(600).isAfter(now);
    }
    private static void verifyResource(JsonNode n,GoogleDriveExternalGrantLedger.Grant g){
        if(n==null||!g.file().equals(n.path("id").asText())||
            !n.path("ownedByMe").asBoolean(false)||n.hasNonNull("driveId")||
            !GoogleDriveExternalEditorService.nativeDocument(n.path("mimeType").asText("")))throw conflict();
    }
    static void requireAbsent(JsonNode acl,String email){
        if(acl==null||!acl.path("permissions").isArray()||acl.path("permissions").size()>100||
            !acl.path("nextPageToken").asText("").isBlank())throw conflict();
        int owners=0;
        var ids=new java.util.HashSet<String>();
        for(var p:acl.path("permissions")){
            String id=p.path("id").asText("");
            if(!GoogleDriveOAuthClient.validPermissionId(id)||!ids.add(id)||!"user".equals(p.path("type").asText())||
                p.path("deleted").asBoolean(false)||p.path("pendingOwner").asBoolean(false))throw conflict();
            String address=p.path("emailAddress").asText("");
            if(!address.matches("[^\\s@]+@[^\\s@]+")||canonicalEmail(email).equals(canonicalEmail(address)))throw conflict();
            if("owner".equals(p.path("role").asText()))owners++;
        }
        if(owners!=1)throw conflict();
    }
    private static String canonicalEmail(String value){
        String email=value.toLowerCase(java.util.Locale.ROOT);
        int at=email.lastIndexOf('@');
        if(at>0&&(email.endsWith("@gmail.com")||email.endsWith("@googlemail.com"))){
            String local=email.substring(0,at);
            int plus=local.indexOf('+');
            if(plus>=0)local=local.substring(0,plus);
            return local.replace(".","")+"@gmail.com";
        }
        return email;
    }
    private int requireOwner(Authentication auth){
        int owner=authorization.requireOwner(auth).getId();
        if(!enabled)throw unavailable();
        return owner;
    }
    private static ResponseStatusException unavailable(){
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Reconciliação indisponível; nenhuma ausência confirmada");
    }
}
