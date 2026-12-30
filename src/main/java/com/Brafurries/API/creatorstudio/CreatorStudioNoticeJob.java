package com.Brafurries.API.creatorstudio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Clock of the Discord notices. app.creator-studio.notices.enabled=false stops them without a new version. */
@Component
@ConditionalOnProperty(prefix = "app.creator-studio.notices", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CreatorStudioNoticeJob {
    private static final Logger LOGGER = LoggerFactory.getLogger(CreatorStudioNoticeJob.class);
    private final CreatorStudioNoticeService notices;

    public CreatorStudioNoticeJob(CreatorStudioNoticeService notices) {
        this.notices = notices;
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 45_000)
    public void run() {
        try {
            notices.dispatchDue();
        } catch (RuntimeException ex) {
            LOGGER.error("Creators notices round failed", ex);
        }
    }
}
