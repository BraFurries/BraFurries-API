package com.Brafurries.API.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Clock of scheduled messages, themes and raffles. Every round is safe to repeat after a restart.
 * app.guild-automation.enabled=false stops it without a new version; nothing is lost, but messages
 * more than one hour late are skipped when it returns.
 */
@Component
@ConditionalOnProperty(prefix = "app.guild-automation", name = "enabled", havingValue = "true", matchIfMissing = true)
public class GuildAutomationJob {
    private static final Logger LOGGER = LoggerFactory.getLogger(GuildAutomationJob.class);
    private final GuildMessageService messages;
    private final ThemeScheduleService themes;
    private final RaffleService raffles;

    public GuildAutomationJob(GuildMessageService messages, ThemeScheduleService themes, RaffleService raffles) {
        this.messages = messages;
        this.themes = themes;
        this.raffles = raffles;
    }

    @Scheduled(fixedDelay = 20_000, initialDelay = 30_000)
    public void run() {
        guarded("messages", messages::dispatchDue);
        guarded("themes", themes::advance);
        guarded("raffles", raffles::advance);
    }

    private static void guarded(String name, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException ex) {
            LOGGER.error("Scheduled {} round failed", name, ex);
        }
    }
}
