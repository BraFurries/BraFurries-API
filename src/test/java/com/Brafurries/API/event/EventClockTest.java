package com.Brafurries.API.event;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;

class EventClockTest {

    @Test
    void followsBrazilianTimeWhateverTheServerTimeZoneIs() {
        TimeZone original = TimeZone.getDefault();
        try {
            for (String zone : new String[]{"UTC", "Asia/Tokyo"}) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                Duration drift = Duration.between(EventClock.now(), LocalDateTime.now(ZoneOffset.ofHours(-3))).abs();
                assertTrue(drift.compareTo(Duration.ofMinutes(1)) < 0, zone);
            }
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
