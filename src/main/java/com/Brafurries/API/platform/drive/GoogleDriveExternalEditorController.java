package com.Brafurries.API.platform.drive;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/platform-drive/editor")
public class GoogleDriveExternalEditorController {
    private final GoogleDriveExternalEditorService service;
    public GoogleDriveExternalEditorController(GoogleDriveExternalEditorService service){this.service=service;}
    public record Request(@NotBlank @Size(max=200) String anchor,@NotBlank @Size(max=200) String parent,
        @NotBlank @Size(max=200) String file,@NotBlank @Size(max=4) String mode){}
    @PostMapping("/open")
    public ResponseEntity<GoogleDriveExternalEditorService.Launch> open(Authentication auth,@Valid @RequestBody Request r){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy","no-referrer")
            .body(service.open(auth,r.anchor(),r.parent(),r.file(),r.mode()));
    }
}
