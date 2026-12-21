package com.Brafurries.API.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * Converges desired Discord roles after changes made outside the API's own writers:
 * membership state written by Coddy (leave/return, ban), Discord account links and
 * identity merges. One short transaction per member, so a sweep never holds many
 * member locks at once. Idempotent: an unchanged member writes nothing.
 */
@Service
public class TeamRoleDiscordSyncJob {
    private static final Logger log = LoggerFactory.getLogger(TeamRoleDiscordSyncJob.class);

    private final TeamRoleDiscordSyncService sync;
    private final TransactionTemplate tx;

    public TeamRoleDiscordSyncJob(TeamRoleDiscordSyncService sync, TransactionTemplate tx) {
        this.sync = sync;
        this.tx = tx;
    }

    @Scheduled(fixedDelay = 300_000, initialDelay = 60_000)
    public void sweep() {
        List<Integer> communities;
        try {
            communities = sync.communitiesWithLinks();
        } catch (RuntimeException ex) {
            log.warn("Team role Discord sweep could not list communities", ex);
            return;
        }
        for (Integer communityId : communities) {
            try {
                for (Integer userId : sync.sweepUsers(communityId)) {
                    try {
                        tx.executeWithoutResult(status ->
                            sync.recomputeUsers(communityId, List.of(userId)));
                    } catch (RuntimeException ex) {
                        log.warn("Team role Discord sweep failed community={} user={}", communityId, userId, ex);
                    }
                }
                sync.deactivateOrphans(communityId);
            } catch (RuntimeException ex) {
                log.warn("Team role Discord sweep failed community={}", communityId, ex);
            }
        }
    }
}
