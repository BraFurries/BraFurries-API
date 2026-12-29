package com.Brafurries.API.event;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Event schedules are stored as Brazilian wall-clock time, while the server may
 * run in UTC. Compare them with this clock, never with LocalDateTime.now().
 */
public final class EventClock {
    private static final ZoneId BRAZIL = ZoneId.of("America/Sao_Paulo");

    private EventClock() {}

    public static LocalDateTime now() {
        return LocalDateTime.now(BRAZIL);
    }
}
