package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioPublicDtos.*;

import java.time.Duration;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CreatorStudioPublicController {
    private static final String STUDIO = "/user/me/creator-studio";
    private final CreatorStudioQueueService queues;
    private final CreatorStudioNoticeService notices;
    private final CreatorStudioImportService imports;

    public CreatorStudioPublicController(CreatorStudioQueueService queues, CreatorStudioNoticeService notices,
                                         CreatorStudioImportService imports) {
        this.queues = queues;
        this.notices = notices;
        this.imports = imports;
    }

    /** Short cache: a link posted in a busy server is opened by many people at once. */
    @GetMapping("/public/creator-queues/{handle}")
    public ResponseEntity<PublicQueue> queue(@PathVariable String handle) {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofSeconds(30))).body(queues.publicQueue(handle));
    }

    @GetMapping(STUDIO + "/queues")
    public ResponseEntity<List<Queue>> queues(Authentication auth) {
        return answer(queues.queues(auth));
    }

    @PostMapping(STUDIO + "/queues")
    public ResponseEntity<List<Queue>> addQueue(Authentication auth, @RequestBody SaveQueue input) {
        return answer(queues.addQueue(auth, input));
    }

    @PutMapping(STUDIO + "/queues/order")
    public ResponseEntity<List<Queue>> reorder(Authentication auth, @RequestBody ReorderQueues input) {
        return answer(queues.reorderQueues(auth, input));
    }

    @PutMapping(STUDIO + "/queues/{id}")
    public ResponseEntity<List<Queue>> rename(Authentication auth, @PathVariable long id, @RequestBody SaveQueue input) {
        return answer(queues.renameQueue(auth, id, input));
    }

    @DeleteMapping(STUDIO + "/queues/{id}")
    public ResponseEntity<List<Queue>> remove(Authentication auth, @PathVariable long id) {
        return answer(queues.removeQueue(auth, id));
    }

    @PutMapping(STUDIO + "/commissions/{id}/queue")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void move(Authentication auth, @PathVariable long id, @RequestBody SetQueue input) {
        queues.moveOrder(auth, id, input);
    }

    @PutMapping(STUDIO + "/commissions/{id}/public-mode")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void publicMode(Authentication auth, @PathVariable long id, @RequestBody SavePublicMode input) {
        queues.setPublicMode(auth, id, input);
    }

    @PostMapping(STUDIO + "/imports")
    public ResponseEntity<CreatorStudioImportDtos.ImportResult> bring(Authentication auth,
                                                                      @RequestBody CreatorStudioImportDtos.ImportRequest input) {
        return answer(imports.run(auth, input));
    }

    @GetMapping(STUDIO + "/public-queue")
    public ResponseEntity<PublicQueueSettings> settings(Authentication auth) {
        return answer(queues.settings(auth));
    }

    @PutMapping(STUDIO + "/public-queue")
    public ResponseEntity<PublicQueueSettings> saveSettings(Authentication auth, @RequestBody SavePublicQueue input) {
        return answer(queues.saveSettings(auth, input));
    }

    @GetMapping(STUDIO + "/discord-notices")
    public ResponseEntity<NoticeState> notices(Authentication auth) {
        return answer(notices.state(auth));
    }

    @PutMapping(STUDIO + "/discord-notices")
    public ResponseEntity<NoticeState> saveNotices(Authentication auth, @RequestBody SaveNotices input) {
        return answer(notices.save(auth, input));
    }

    @DeleteMapping(STUDIO + "/discord-notices")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disconnect(Authentication auth) {
        notices.disconnect(auth);
    }

    private static <T> ResponseEntity<T> answer(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
