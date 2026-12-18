package com.Brafurries.API.platform.invite;

import com.Brafurries.API.platform.invite.PlatformAccessInviteService.CreateInvite;
import com.Brafurries.API.platform.invite.PlatformAccessInviteService.InvitePage;
import com.Brafurries.API.platform.invite.PlatformAccessInviteService.IssuedInvite;
import com.Brafurries.API.platform.invite.PlatformAccessInviteService.Preview;
import com.Brafurries.API.platform.invite.PlatformAccessInviteService.Redemption;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Management is owner-only (enforced in the service, like platform access).
 * The token travels in request bodies, never in URLs, to keep it out of logs.
 */
@RestController
public class PlatformAccessInviteController {
    private final PlatformAccessInviteService invites;

    public PlatformAccessInviteController(PlatformAccessInviteService invites) {
        this.invites = invites;
    }

    public record TokenRequest(String token) {}

    @GetMapping("/user/me/platform-access/invites")
    public ResponseEntity<InvitePage> list(Authentication auth,
                                           @RequestParam(defaultValue = "ALL") String status,
                                           @RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "25") int pageSize) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(invites.list(auth, status, page, pageSize));
    }

    @PostMapping("/user/me/platform-access/invites")
    public ResponseEntity<IssuedInvite> create(Authentication auth, @RequestBody CreateInvite input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
            .body(invites.create(auth, input));
    }

    @PostMapping("/user/me/platform-access/invites/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(Authentication auth, @PathVariable long id) {
        invites.revoke(auth, id);
    }

    @PostMapping("/user/me/platform-access/invites/{id}/link")
    public ResponseEntity<IssuedInvite> renewLink(Authentication auth, @PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(invites.renewLink(auth, id));
    }

    /** Public: lets the link holder see what the invite grants before signing in. */
    @PostMapping("/public/access-invites/preview")
    public ResponseEntity<Preview> preview(@RequestBody TokenRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(invites.preview(request == null ? null : request.token()));
    }

    @PostMapping("/user/me/access-invites/redeem")
    public ResponseEntity<Redemption> redeem(Authentication auth, @RequestBody TokenRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(invites.redeem(auth, request == null ? null : request.token()));
    }
}
