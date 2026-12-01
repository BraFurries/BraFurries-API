package com.Brafurries.API.platform.drive;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Service
public class GoogleDriveExternalGrantLedger {
    private final JdbcTemplate jdbc;
    public GoogleDriveExternalGrantLedger(JdbcTemplate jdbc){this.jdbc=jdbc;}
    record Grant(String id,GoogleDriveConnectionService.FolderScope scope,String anchor,String parent,String file,
        int actor,String subject,String email,String permission,String role,Instant expires,String status){}
    private static final String SELECT="""
        SELECT id,google_subject,root_folder_id,anchor_folder_id,parent_folder_id,file_id,actor_user_id,
            recipient_subject,recipient_email,permission_id,google_role,expires_at,status
        FROM platform_google_drive_external_grants
        """;
    private static Grant map(java.sql.ResultSet rs,int row)throws java.sql.SQLException {
        return new Grant(rs.getString(1),new GoogleDriveConnectionService.FolderScope(rs.getString(2),rs.getString(3)),
            rs.getString(4),rs.getString(5),rs.getString(6),rs.getInt(7),rs.getString(8),rs.getString(9),
            rs.getString(10),rs.getString(11),rs.getObject(12,LocalDateTime.class).toInstant(ZoneOffset.UTC),rs.getString(13));
    }
    @Transactional(readOnly=true,propagation=Propagation.REQUIRES_NEW)
    public List<Grant> adminPage(GoogleDriveConnectionService.FolderScope scope,String after){
        return jdbc.query(SELECT+"""
            WHERE google_subject=? AND root_folder_id=? AND status IN ('GRANTING','ACTIVE','REVOKING','RECONCILE_REQUIRED')
                AND id>?
            ORDER BY id LIMIT 21
            """,GoogleDriveExternalGrantLedger::map,scope.subject(),scope.rootId(),after==null?"":after);
    }
    @Transactional(readOnly=true,propagation=Propagation.REQUIRES_NEW)
    public Grant find(String id){
        var rows=jdbc.query(SELECT+" WHERE id=?",GoogleDriveExternalGrantLedger::map,id);
        return rows.isEmpty()?null:rows.getFirst();
    }
    @Transactional(readOnly=true,propagation=Propagation.REQUIRES_NEW)
    public boolean revocationRequested(Grant g){
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM platform_google_drive_external_admin_audit
                WHERE grant_id=? AND action='REVOCATION_REQUESTED')
            """,Boolean.class,g.id()));
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void requestRevocation(Grant g,int owner){
        var rows=jdbc.query(SELECT+" WHERE id=? FOR UPDATE",GoogleDriveExternalGrantLedger::map,g.id());
        if(rows.size()!=1||!rows.getFirst().equals(g))throw conflict();
        if(!GoogleDriveOAuthClient.validPermissionId(g.permission()))throw conflict();
        if("RECONCILE_REQUIRED".equals(g.status())){
            try{
                requireOne(jdbc.update("""
                    UPDATE platform_google_drive_external_grants SET status='REVOKING',next_check_at=UTC_TIMESTAMP(6),
                        updated_at=UTC_TIMESTAMP(6) WHERE id=? AND status='RECONCILE_REQUIRED'
                    """,g.id()));
            }catch(org.springframework.dao.DuplicateKeyException ex){throw conflict();}
        }else if(!"ACTIVE".equals(g.status()))throw conflict();
        // Do not shorten a worker's outstanding claim or mutate its state.
        // The durable request is consumed on its next check.
        if("RECONCILE_REQUIRED".equals(g.status())||!Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM platform_google_drive_external_admin_audit
                WHERE grant_id=? AND action='REVOCATION_REQUESTED')
            """,Boolean.class,g.id())))audit(g.id(),owner,"REVOCATION_REQUESTED");
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void resolveAbsent(Grant g,int owner){
        var rows=jdbc.query(SELECT+" WHERE id=? FOR UPDATE",GoogleDriveExternalGrantLedger::map,g.id());
        if(rows.size()!=1||!rows.getFirst().equals(g)||g.permission()!=null||
            !"RECONCILE_REQUIRED".equals(g.status()))throw conflict();
        requireOne(jdbc.update("""
            UPDATE platform_google_drive_external_grants SET status='ABORTED',next_check_at=NULL,updated_at=UTC_TIMESTAMP(6)
            WHERE id=? AND status='RECONCILE_REQUIRED' AND permission_id IS NULL
                AND expires_at<=UTC_TIMESTAMP(6)-INTERVAL 10 MINUTE
            """,g.id()));
        audit(g.id(),owner,"ABSENCE_CONFIRMED");
    }
    private void audit(String id,int owner,String action){
        jdbc.update("""
            INSERT INTO platform_google_drive_external_admin_audit(grant_id,actor_user_id,action,created_at)
            VALUES (?,?,?,UTC_TIMESTAMP(6))
            """,id,owner,action);
    }

    @Transactional(readOnly=true,propagation=Propagation.REQUIRES_NEW)
    public List<Grant> due(){
        return jdbc.query(SELECT+"""
            WHERE status IN ('ACTIVE','REVOKING') AND next_check_at<=UTC_TIMESTAMP(6)
            ORDER BY next_check_at,id LIMIT 10
            """,GoogleDriveExternalGrantLedger::map);
    }
    @Transactional(readOnly=true,propagation=Propagation.REQUIRES_NEW)
    public List<Grant> activeForFile(GoogleDriveConnectionService.FolderScope scope,String file){
        return jdbc.query(SELECT+"""
            WHERE google_subject=? AND root_folder_id=? AND file_id=? AND status='ACTIVE'
            ORDER BY id LIMIT 11
            """,GoogleDriveExternalGrantLedger::map,scope.subject(),scope.rootId(),file);
    }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void reserve(Grant g){
        jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE",Integer.class,g.actor());
        var subjects=jdbc.queryForList("SELECT google_subject FROM platform_google_drive_connection WHERE id=1 FOR UPDATE",String.class);
        if(subjects.size()!=1||!g.scope().subject().equals(subjects.getFirst()))throw conflict();
        var subject=g.scope().subject();var file=g.file();
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM platform_google_drive_rename_operations WHERE google_subject=? AND active_file_id=?)
                OR EXISTS(SELECT 1 FROM platform_google_drive_replacement_commits WHERE google_subject=? AND active_file_id=?)
                OR EXISTS(SELECT 1 FROM platform_google_drive_transfer_operations WHERE google_subject=? AND active_file_id=?)
                OR EXISTS(SELECT 1 FROM platform_google_drive_trash_operations WHERE google_subject=? AND active_file_id=?)
            """,Boolean.class,subject,file,subject,file,subject,file,subject,file)))throw conflict();
        var active=jdbc.query(SELECT+"""
            WHERE google_subject=? AND active_file_id=? FOR UPDATE
            """,GoogleDriveExternalGrantLedger::map,subject,file);
        if(active.stream().anyMatch(existing->!"ACTIVE".equals(existing.status())||
            !g.scope().equals(existing.scope())||!g.parent().equals(existing.parent())||
            g.subject().equals(existing.subject())||g.email().equalsIgnoreCase(existing.email())))throw conflict();
        if(active.size()>=10)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Limite de colaboradores temporários por documento");
        var recent=jdbc.queryForList("""
            SELECT id FROM platform_google_drive_external_grants WHERE actor_user_id=?
            AND created_at>=UTC_TIMESTAMP(6)-INTERVAL 1 HOUR LIMIT 10 FOR UPDATE
            """,String.class,g.actor());
        if(recent.size()>=10)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Muitos acessos externos");
        jdbc.update("""
            INSERT INTO platform_google_drive_external_grants
            (id,google_subject,root_folder_id,anchor_folder_id,parent_folder_id,file_id,actor_user_id,
             recipient_subject,recipient_email,google_role,status,expires_at,created_at,updated_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,'GRANTING',?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
            """,g.id(),subject,g.scope().rootId(),g.anchor(),g.parent(),file,g.actor(),g.subject(),g.email(),
            g.role(),LocalDateTime.ofInstant(g.expires(),ZoneOffset.UTC));
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void rememberPermission(Grant g,String permission){
        requireOne(jdbc.update("""
            UPDATE platform_google_drive_external_grants SET permission_id=?,updated_at=UTC_TIMESTAMP(6)
            WHERE id=? AND status='GRANTING' AND permission_id IS NULL
            """,permission,g.id()));
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void activate(Grant g,String permission){
        requireOne(jdbc.update("""
            UPDATE platform_google_drive_external_grants SET permission_id=?,status='ACTIVE',
              next_check_at=UTC_TIMESTAMP(6),updated_at=UTC_TIMESTAMP(6)
            WHERE id=? AND status='GRANTING'
            """,permission,g.id()));
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void failedGrant(Grant g,boolean attempted,String permission){
        // Unknown create outcome is never silently adopted or retried.
        String state=attempted?(permission==null?"RECONCILE_REQUIRED":"REVOKING"):"ABORTED";
        requireOne(jdbc.update("""
            UPDATE platform_google_drive_external_grants SET permission_id=?,status=?,
              next_check_at=CASE WHEN ?='REVOKING' THEN UTC_TIMESTAMP(6) ELSE NULL END,updated_at=UTC_TIMESTAMP(6)
            WHERE id=? AND status='GRANTING'
            """,permission,state,state,g.id()));
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public boolean claim(Grant g){
        return jdbc.update("""
            UPDATE platform_google_drive_external_grants SET next_check_at=UTC_TIMESTAMP(6)+INTERVAL 15 MINUTE
            WHERE id=? AND status=? AND next_check_at<=UTC_TIMESTAMP(6)
            """,g.id(),g.status())==1;
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void beginRevoke(Grant g){
        // Same per-file unique mutation slot as GRANTING; no external I/O inside this transaction.
        try{
            requireOne(jdbc.update("""
                UPDATE platform_google_drive_external_grants SET status='REVOKING',updated_at=UTC_TIMESTAMP(6)
                WHERE id=? AND status='ACTIVE'
                """,g.id()));
        }catch(org.springframework.dao.DuplicateKeyException ex){throw conflict();}
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void revoked(Grant g){
        requireOne(jdbc.update("""
            UPDATE platform_google_drive_external_grants SET status='REVOKED',revoked_at=UTC_TIMESTAMP(6),
              next_check_at=NULL,updated_at=UTC_TIMESTAMP(6)
            WHERE id=? AND status IN ('ACTIVE','REVOKING')
            """,g.id()));
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void defer(Grant g){
        requireOne(jdbc.update("""
            UPDATE platform_google_drive_external_grants SET next_check_at=UTC_TIMESTAMP(6)+INTERVAL 1 MINUTE
            WHERE id=? AND status IN ('ACTIVE','REVOKING')
            """,g.id()));
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void uncertain(Grant g){
        requireOne(jdbc.update("""
            UPDATE platform_google_drive_external_grants SET status='RECONCILE_REQUIRED',next_check_at=NULL,updated_at=UTC_TIMESTAMP(6)
            WHERE id=? AND status IN ('ACTIVE','REVOKING')
            """,g.id()));
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void markStaleGrants(){
        jdbc.update("""
            UPDATE platform_google_drive_external_grants
            SET status=CASE WHEN permission_id IS NULL THEN 'RECONCILE_REQUIRED' ELSE 'REVOKING' END,
                next_check_at=CASE WHEN permission_id IS NULL THEN NULL ELSE UTC_TIMESTAMP(6) END,
                updated_at=UTC_TIMESTAMP(6)
            WHERE status='GRANTING' AND created_at<UTC_TIMESTAMP(6)-INTERVAL 10 MINUTE
            LIMIT 10
            """);
    }
    private static void requireOne(int count){if(count!=1)throw conflict();}
    static ResponseStatusException conflict(){return new ResponseStatusException(HttpStatus.CONFLICT,"Acesso externo pendente ou alterado");}
}
