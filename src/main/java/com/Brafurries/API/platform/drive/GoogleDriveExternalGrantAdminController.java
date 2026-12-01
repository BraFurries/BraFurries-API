package com.Brafurries.API.platform.drive;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/platform-drive/admin/external-grants")
public class GoogleDriveExternalGrantAdminController {
    private final GoogleDriveExternalGrantAdminService service;
    public GoogleDriveExternalGrantAdminController(GoogleDriveExternalGrantAdminService service){this.service=service;}
    @GetMapping("/capability")
    public ResponseEntity<GoogleDriveExternalGrantAdminService.Capability> capability(Authentication auth){
        return response(service.capability(auth));
    }
    @GetMapping
    public ResponseEntity<GoogleDriveExternalGrantAdminService.Page> list(Authentication auth,@RequestParam(required=false) String cursor){
        return response(service.list(auth,cursor));
    }
    @PostMapping("/{id}/revoke")
    public ResponseEntity<GoogleDriveExternalGrantAdminService.Result> revoke(Authentication auth,@PathVariable String id){
        return response(service.requestRevocation(auth,id));
    }
    @PostMapping("/{id}/verify-absence")
    public ResponseEntity<GoogleDriveExternalGrantAdminService.Result> verify(Authentication auth,@PathVariable String id){
        return response(service.verifyAbsence(auth,id));
    }
    private static <T> ResponseEntity<T> response(T value){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
