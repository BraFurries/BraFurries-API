package com.Brafurries.API.user;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class MessageRecurrenceTest {
    private static final ZoneId SP = ZoneId.of("America/Sao_Paulo");
    private static final LocalTime TEN = LocalTime.of(10, 0);

    private static Instant utc(String value) {
        return Instant.parse(value);
    }

    @Test void onceHappensOnlyInTheFuture() {
        var rule = new MessageRecurrence("ONCE", SP, LocalDate.of(2026, 12, 24), TEN, null, null);
        assertEquals(utc("2026-12-24T13:00:00Z"), rule.next(utc("2026-12-22T00:00:00Z")));
        assertNull(rule.next(utc("2026-12-24T13:00:00Z")));
    }

    @Test void dailyIsStrictlyAfterTheGivenInstant() {
        var rule = new MessageRecurrence("DAILY", SP, null, TEN, null, null);
        assertEquals(utc("2026-12-22T13:00:00Z"), rule.next(utc("2026-12-22T12:59:59Z")));
        assertEquals(utc("2026-12-23T13:00:00Z"), rule.next(utc("2026-12-22T13:00:00Z")));
        // 23:30 in Sao Paulo is already the next day in UTC.
        var late = new MessageRecurrence("DAILY", SP, null, LocalTime.of(23, 30), null, null);
        assertEquals(utc("2026-12-23T02:30:00Z"), late.next(utc("2026-12-23T01:00:00Z")));
    }

    @Test void weeklyUsesTheLocalWeekday() {
        // 2026-12-22 is a Tuesday. Monday and Friday.
        var rule = new MessageRecurrence("WEEKLY", SP, null, TEN, 1 | 16, null);
        assertEquals(utc("2026-12-25T13:00:00Z"), rule.next(utc("2026-12-22T14:00:00Z")));
        assertEquals(utc("2026-12-28T13:00:00Z"), rule.next(utc("2026-12-25T13:00:00Z")));
        var onlyTuesday = new MessageRecurrence("WEEKLY", SP, null, TEN, 2, null);
        assertEquals(utc("2026-12-29T13:00:00Z"), onlyTuesday.next(utc("2026-12-22T13:00:00Z")));
    }

    @Test void monthlyFallsOnTheLastDayOfShortMonths() {
        var rule = new MessageRecurrence("MONTHLY", SP, null, TEN, null, 31);
        assertEquals(utc("2027-01-31T13:00:00Z"), rule.next(utc("2026-12-31T13:00:00Z")));
        assertEquals(utc("2027-02-28T13:00:00Z"), rule.next(utc("2027-01-31T13:00:00Z")));
        assertEquals(utc("2028-02-29T13:00:00Z"), rule.next(utc("2028-01-31T13:00:00Z")));
        assertEquals(utc("2027-04-30T13:00:00Z"), rule.next(utc("2027-03-31T13:00:00Z")));
    }
}
