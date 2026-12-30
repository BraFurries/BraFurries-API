package com.Brafurries.API.creatorstudio;

import static org.junit.jupiter.api.Assertions.*;

import com.Brafurries.API.creatorstudio.CreatorStudioPaceService.*;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;

class CreatorStudioPaceServiceTest {
    private static final YearMonth JANUARY = YearMonth.of(2027, 1);
    private static final LocalDate DONE = LocalDate.of(2027, 1, 20);
    private static final Clients NOBODY = new Clients(0, 0, List.of());

    private static Order delivered(Long type, int requestedAgo, Integer startedAgo) {
        return new Order(type, type == null ? null : "Tipo " + type, DONE.minusDays(requestedAgo), null,
            startedAgo == null ? null : DONE.minusDays(startedAgo), DONE);
    }

    private static Order open(Long type, LocalDate requested) {
        return new Order(type, "Tipo " + type, requested, null, null, null);
    }

    @Test
    void usesTheMedianAndCountsOnlyWhatIsKnown() {
        var pace = CreatorStudioPaceService.summarize(List.of(
            delivered(1L, 10, 4), delivered(1L, 200, null), delivered(1L, 12, 5),
            delivered(null, 3, 0)), NOBODY, JANUARY, 6);
        var first = pace.types().get(0);
        assertEquals(1L, first.artTypeId());
        assertEquals(new Duration(12, 3), first.sinceRequest());
        assertEquals(new Duration(5, 2), first.sinceStart());
        assertNull(pace.types().get(1).name());
        assertEquals(new Duration(0, 1), pace.types().get(1).sinceStart());
    }

    @Test
    void demandAndDeliveriesAreCountedEachInItsOwnMonth() {
        var pace = CreatorStudioPaceService.summarize(List.of(
            // Asked for before the period, delivered in it.
            delivered(1L, 60, null),
            open(2L, LocalDate.of(2026, 12, 1)), open(2L, LocalDate.of(2027, 1, 5))), NOBODY, JANUARY, 2);
        assertEquals(2, pace.orders());
        assertEquals(1, pace.deliveries());
        assertEquals(List.of(new Month("2026-12", 1, 0), new Month("2027-01", 1, 1)), pace.months());
        assertEquals("Tipo 2", pace.types().get(0).name());
        assertEquals(2, pace.types().get(0).orders());
        assertEquals(new Duration(null, 0), pace.types().get(0).sinceRequest());
        assertEquals(0, pace.types().get(1).orders());
        assertEquals(1, pace.types().get(1).deliveries());
    }

    @Test
    void onTimeOnlyLooksAtDeliveriesThatHadADate() {
        var late = new Order(1L, "Tipo 1", DONE.minusDays(5), DONE.minusDays(1), null, DONE);
        var sameDay = new Order(1L, "Tipo 1", DONE.minusDays(5), DONE, null, DONE);
        var pace = CreatorStudioPaceService.summarize(
            List.of(late, sameDay, delivered(1L, 2, null)), NOBODY, JANUARY, 6);
        assertEquals(new OnTime(1, 2), pace.onTime());
    }

    @Test
    void ignoresRequestsDatedAfterDelivery() {
        var pace = CreatorStudioPaceService.summarize(List.of(delivered(1L, -3, null)), NOBODY, JANUARY, 6);
        assertEquals(new Duration(null, 0), pace.types().get(0).sinceRequest());
        assertEquals(1, pace.types().get(0).deliveries());
    }
}
