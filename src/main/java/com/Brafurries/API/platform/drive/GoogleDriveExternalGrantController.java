package com.Brafurries.API.platform.drive;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user/me/platform-drive/editor/access")
public class GoogleDriveExternalGrantController {
    private final GoogleDriveExternalGrantProofService proof;
    public GoogleDriveExternalGrantController(GoogleDriveExternalGrantProofService proof){this.proof=proof;}
    public record Capability(boolean enabled){}
    public record Start(@NotBlank @Size(max=200) String anchor,@NotBlank @Size(max=200) String parent,
        @NotBlank @Size(max=200) String file,@NotBlank @Size(max=4) String mode){}
    public record Complete(@NotBlank @Size(max=43) String nonce,@NotBlank @Size(max=12000) String idToken){
        @Override public String toString(){return "Complete[redacted]";}
    }
    @GetMapping("/capability")
    public ResponseEntity<Capability> capability(){return response(new Capability(proof.available()));}
    @PostMapping("/challenge")
    public ResponseEntity<GoogleDriveExternalGrantProofService.Challenge> start(Authentication auth,@Valid @RequestBody Start r){
        return response(proof.start(auth,r.anchor(),r.parent(),r.file(),r.mode()));
    }
    @PostMapping("/complete")
    public ResponseEntity<GoogleDriveExternalGrantService.Lease> complete(Authentication auth,@Valid @RequestBody Complete r){
        return response(proof.complete(auth,r.nonce(),r.idToken()));
    }
    private static <T> ResponseEntity<T> response(T value){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy","no-referrer").body(value);
    }
}
