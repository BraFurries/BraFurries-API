package com.Brafurries.API.user;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** weekdays is a bit mask (1=Monday ... 64=Sunday). A missing day 29-31 falls on the last day of the month. */
public record MessageRecurrence(String type, ZoneId zone, LocalDate date, LocalTime time,
                                Integer weekdays, Integer dayOfMonth) {

    /** First occurrence strictly after the instant, or null when there is none left. */
    public Instant next(Instant after) {
        if ("ONCE".equals(type)) {
            Instant only = at(date);
            return only.isAfter(after) ? only : null;
        }
        LocalDate day = ZonedDateTime.ofInstant(after, zone).toLocalDate();
        // Two months always contain an occurrence of every supported rule.
        for (int i = 0; i <= 62; i++, day = day.plusDays(1)) {
            if (matches(day) && at(day).isAfter(after)) return at(day);
        }
        throw new IllegalStateException("Recurrence without occurrences: " + type);
    }

    private boolean matches(LocalDate day) {
        return switch (type) {
            case "DAILY" -> true;
            case "WEEKLY" -> (weekdays & (1 << (day.getDayOfWeek().getValue() - 1))) != 0;
            case "MONTHLY" -> day.getDayOfMonth() == Math.min(dayOfMonth, YearMonth.from(day).lengthOfMonth());
            default -> throw new IllegalStateException("Unknown recurrence: " + type);
        };
    }

    private Instant at(LocalDate day) {
        return ZonedDateTime.of(day, time, zone).toInstant();
    }
}
