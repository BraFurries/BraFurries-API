package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioLibraryDtos.*;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/user/me/creator-studio")
public class CreatorStudioLibraryController {
    private final CreatorStudioLibraryService library;
    private final CreatorStudioPaceService pace;

    public CreatorStudioLibraryController(CreatorStudioLibraryService library, CreatorStudioPaceService pace) {
        this.library = library;
        this.pace = pace;
    }

    @GetMapping("/pace")
    public ResponseEntity<CreatorStudioPaceService.Pace> pace(Authentication auth,
            @RequestParam(defaultValue = "6") int months) {
        return answer(pace.pace(auth, months));
    }

    @GetMapping("/clients")
    public ResponseEntity<ClientPage> clients(Authentication auth,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "RECENT") ClientSort sort,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "24") int pageSize) {
        return answer(library.clients(auth, q, sort, page, pageSize));
    }

    @GetMapping("/clients/{orderId}")
    public ResponseEntity<ClientOrders> client(Authentication auth, @PathVariable long orderId) {
        return answer(library.client(auth, orderId));
    }

    @PutMapping("/clients/{orderId}/notes")
    public ResponseEntity<ClientOrders> saveNotes(Authentication auth, @PathVariable long orderId,
            @RequestBody SaveClientNotes input) {
        return answer(library.saveNotes(auth, orderId, input));
    }

    @GetMapping("/references")
    public ResponseEntity<ReferencePage> references(Authentication auth,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "24") int pageSize) {
        return answer(library.references(auth, q, page, pageSize));
    }

    @GetMapping("/search")
    public ResponseEntity<SearchResult> search(Authentication auth, @RequestParam String q) {
        return answer(library.search(auth, q));
    }

    private static <T> ResponseEntity<T> answer(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
