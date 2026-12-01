package com.Brafurries.API.platform.drive;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class GoogleDriveAuditRepository {
    private final JdbcTemplate jdbc;
    public GoogleDriveAuditRepository(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public record Entry(String category,String kind,String action,String status,Integer actorUserId,
        String resourceId,String detail,Instant occurredAt){}
    private record Source(String category,String kind,String action,String status,String actor,String resource,String detail,
        String from,String scope,String time){}
    // Fixed projections. STATE denotes a current operation snapshot, not a historical event.
    private static final List<Source> SOURCES=List.of(
        new Source("ACCESS","EVENT","a.action","NULL","a.actor_user_id","a.folder_id","CONCAT(CONVERT(a.principal_type USING utf8mb4) COLLATE utf8mb4_bin,CONVERT(' #' USING utf8mb4) COLLATE utf8mb4_bin,CONVERT(a.principal_id USING utf8mb4) COLLATE utf8mb4_bin,CONVERT(' · ' USING utf8mb4) COLLATE utf8mb4_bin,CONVERT(a.permission_code USING utf8mb4) COLLATE utf8mb4_bin)",
            "platform_google_drive_folder_access_audit a","a","a.occurred_at"),
        new Source("FOLDER","STATE","'VERIFY_FOLDER'","NULL","a.verified_by_user_id","a.folder_id","a.folder_name",
            "platform_google_drive_managed_folders a","a","a.verified_at"),
        new Source("UPLOAD","EVENT","a.action","NULL","a.actor_user_id","s.provider_file_id","s.file_name",
            "platform_google_drive_upload_audit a JOIN platform_google_drive_upload_sessions s ON s.id=a.session_id","s","a.occurred_at"),
        new Source("FOLDER","STATE","'CREATE_FOLDER'","a.status","a.actor_user_id","a.provider_folder_id","a.folder_name",
            "platform_google_drive_folder_operations a","a","a.updated_at"),
        new Source("RENAME","STATE","'RENAME'","a.status","a.actor_user_id","a.file_id","CONCAT(CONVERT(a.old_name USING utf8mb4) COLLATE utf8mb4_bin,CONVERT(' → ' USING utf8mb4) COLLATE utf8mb4_bin,CONVERT(a.new_name USING utf8mb4) COLLATE utf8mb4_bin)",
            "platform_google_drive_rename_operations a","a","a.updated_at"),
        new Source("REPLACE","STATE","'REPLACE'","a.status","s.actor_user_id","a.target_file_id","s.file_name",
            "platform_google_drive_replacement_commits a JOIN platform_google_drive_upload_sessions s ON s.id=a.session_id AND s.google_subject=a.google_subject","s","a.updated_at"),
        new Source("TRANSFER","STATE","a.operation","a.status","a.actor_user_id","a.source_file_id","CONCAT(CONVERT('Destino: ' USING utf8mb4) COLLATE utf8mb4_bin,CONVERT(a.destination_folder_id USING utf8mb4) COLLATE utf8mb4_bin)",
            "platform_google_drive_transfer_operations a","a","a.updated_at"),
        new Source("TRASH","EVENT","'TRASHED'","NULL","a.trashed_by_user_id","a.file_id","a.file_name",
            "platform_google_drive_trash_operations a","a","a.trashed_at"),
        new Source("TRASH","EVENT","'RESTORED'","NULL","a.restored_by_user_id","a.file_id","a.file_name",
            "platform_google_drive_trash_operations a","a","a.restored_at"),
        new Source("TRASH","STATE","'TRASH_OPERATION'","a.status","a.trashed_by_user_id","a.file_id","a.file_name",
            "platform_google_drive_trash_operations a","a","a.updated_at"),
        new Source("EXTERNAL","STATE","'EXTERNAL_ACCESS'","a.status","a.actor_user_id","a.file_id","a.google_role",
            "platform_google_drive_external_grants a","a","a.updated_at"),
        new Source("EXTERNAL","EVENT","a.action","NULL","a.actor_user_id","g.file_id","g.google_role",
            "platform_google_drive_external_admin_audit a JOIN platform_google_drive_external_grants g ON g.id=a.grant_id","g","a.created_at")
    );
    public static final java.util.Set<String> CATEGORIES=java.util.Set.of("ALL","ACCESS","FOLDER","UPLOAD","RENAME","REPLACE","TRANSFER","TRASH","EXTERNAL");

    private static String normalized(String expression,String alias){
        return "CONVERT("+expression+" USING utf8mb4) COLLATE utf8mb4_bin AS "+alias;
    }
    public List<Entry> list(GoogleDriveConnectionService.FolderScope scope,String category,LocalDateTime since,LocalDateTime until,int offset){
        if(!CATEGORIES.contains(category)||offset<0||offset>1000||since==null||until==null||!since.isBefore(until))
            throw new IllegalArgumentException("Invalid audit filters");
        var args=new ArrayList<Object>();
        var queries=new ArrayList<String>();
        for(var source:SOURCES){
            if(!"ALL".equals(category)&&!category.equals(source.category()))continue;
            queries.add("SELECT '"+source.category()+"' AS category,'"+source.kind()+"' AS kind,"+
                normalized(source.action(),"action")+","+normalized(source.status(),"status")+","+source.actor()+" AS actor_user_id,"+
                normalized(source.resource(),"resource_id")+","+normalized(source.detail(),"detail")+","+source.time()+" AS occurred_at FROM "+source.from()+
                " WHERE "+source.scope()+".google_subject=? AND "+source.scope()+".root_folder_id=? AND "+
                source.time()+">=? AND "+source.time()+"<=?");
            args.add(scope.subject());args.add(scope.rootId());args.add(since);args.add(until);
        }
        String sql="SELECT * FROM ("+String.join(" UNION ALL ",queries)+
            ") AS audit_rows ORDER BY occurred_at DESC,category,kind,action,resource_id,actor_user_id,detail,status LIMIT 51 OFFSET ?";
        args.add(offset);
        return jdbc.query(sql,(rs,i)->new Entry(rs.getString("category"),rs.getString("kind"),rs.getString("action"),
            rs.getString("status"),rs.getObject("actor_user_id",Integer.class),rs.getString("resource_id"),
            rs.getString("detail"),rs.getObject("occurred_at",LocalDateTime.class).toInstant(ZoneOffset.UTC)),args.toArray());
    }
}
