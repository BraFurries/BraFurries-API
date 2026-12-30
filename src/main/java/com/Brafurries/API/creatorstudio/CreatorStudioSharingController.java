package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioTrackingDtos.*;

import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/user/me/creator-studio")
public class CreatorStudioSharingController {
    private final CreatorStudioSharingService sharing;

    public CreatorStudioSharingController(CreatorStudioSharingService sharing) {
        this.sharing = sharing;
    }

    @GetMapping("/sharing-defaults")
    public ResponseEntity<Visibility> defaults(Authentication auth) {
        return answer(sharing.defaults(auth));
    }

    @PutMapping("/sharing-defaults")
    public ResponseEntity<Visibility> saveDefaults(Authentication auth, @RequestBody Visibility input) {
        return answer(sharing.saveDefaults(auth, input));
    }

    @GetMapping("/commissions/{id}/sharing")
    public ResponseEntity<Sharing> sharing(Authentication auth, @PathVariable long id) {
        return answer(sharing.sharing(auth, id));
    }

    @PutMapping("/commissions/{id}/sharing")
    public ResponseEntity<Sharing> save(Authentication auth, @PathVariable long id, @RequestBody SaveSharing input) {
        return answer(sharing.save(auth, id, input));
    }

    @PostMapping("/commissions/{id}/sharing/link")
    public ResponseEntity<Sharing> createLink(Authentication auth, @PathVariable long id) {
        return answer(sharing.createLink(auth, id));
    }

    @DeleteMapping("/commissions/{id}/sharing/link")
    public ResponseEntity<Sharing> cancelLink(Authentication auth, @PathVariable long id) {
        return answer(sharing.cancelLink(auth, id));
    }

    @GetMapping("/client-accounts/requests")
    public ResponseEntity<List<AccountRequest>> requests(Authentication auth) {
        return answer(sharing.requests(auth));
    }

    @PostMapping("/client-accounts/{id}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void accept(Authentication auth, @PathVariable long id) {
        sharing.accept(auth, id);
    }

    @DeleteMapping("/client-accounts/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Authentication auth, @PathVariable long id) {
        sharing.remove(auth, id);
    }

    private static <T> ResponseEntity<T> answer(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
