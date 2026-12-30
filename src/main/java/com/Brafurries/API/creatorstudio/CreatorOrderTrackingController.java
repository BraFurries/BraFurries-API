package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioTrackingDtos.*;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The link's secret travels in the body, never in a path or query that ends up in access logs. */
@RestController
public class CreatorOrderTrackingController {
    private final CreatorOrderTrackingService tracking;

    public CreatorOrderTrackingController(CreatorOrderTrackingService tracking) {
        this.tracking = tracking;
    }

    @PostMapping("/public/creator-orders/view")
    public ResponseEntity<OrderView> view(@RequestBody LinkRequest input) {
        return answer(tracking.byLink(input.token()));
    }

    @PostMapping("/user/me/creator-orders/follow-state")
    public ResponseEntity<Follow> followState(Authentication auth, @RequestBody LinkRequest input) {
        return answer(tracking.follow(auth, input.token()));
    }

    @PostMapping("/user/me/creator-orders/follow")
    public ResponseEntity<Follow> follow(Authentication auth, @RequestBody LinkRequest input) {
        return answer(tracking.request(auth, input.token()));
    }

    @GetMapping("/user/me/creator-orders")
    public ResponseEntity<FollowedOrders> mine(Authentication auth) {
        return answer(tracking.mine(auth));
    }

    @DeleteMapping("/user/me/creator-orders/follows/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(Authentication auth, @PathVariable long id) {
        tracking.leave(auth, id);
    }

    private static <T> ResponseEntity<T> answer(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
