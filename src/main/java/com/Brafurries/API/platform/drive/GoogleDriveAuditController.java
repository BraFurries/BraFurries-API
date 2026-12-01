package com.Brafurries.API.platform.drive;

import java.time.Instant;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/platform-drive/admin/audit")
public class GoogleDriveAuditController {
    private final GoogleDriveAuditService service;
    public GoogleDriveAuditController(GoogleDriveAuditService service){this.service=service;}
    public record Capability(boolean enabled){}
    @GetMapping("/capability")
    public ResponseEntity<Capability> capability(Authentication auth){return response(new Capability(service.available(auth)));}
    @GetMapping
    public ResponseEntity<GoogleDriveAuditService.Page> list(Authentication auth,
            @RequestParam(defaultValue="ALL") String category,@RequestParam(defaultValue="30") int days,
            @RequestParam(defaultValue="0") int offset,@RequestParam(required=false) Instant asOf){
        return response(service.list(auth,category,days,offset,asOf));
    }
    private static <T> ResponseEntity<T> response(T body){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
