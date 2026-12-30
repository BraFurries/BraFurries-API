package com.Brafurries.API.creatorstudio;

import static org.junit.jupiter.api.Assertions.*;

import com.Brafurries.API.creatorstudio.CreatorStudioPaceService.Delivery;
import com.Brafurries.API.creatorstudio.CreatorStudioPaceService.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;

class CreatorStudioPaceServiceTest {
    private static final LocalDate DONE = LocalDate.of(2027, 1, 20);

    private static Delivery delivery(Long type, int requestedAgo, Integer startedAgo) {
        return new Delivery(type, type == null ? null : "Tipo " + type, DONE.minusDays(requestedAgo),
            startedAgo == null ? null : DONE.minusDays(startedAgo), DONE);
    }

    @Test
    void usesTheMedianAndCountsOnlyWhatIsKnown() {
        var pace = CreatorStudioPaceService.summarize(List.of(
            delivery(1L, 10, 4), delivery(1L, 200, null), delivery(1L, 12, 5),
            delivery(null, 3, 0)), YearMonth.of(2027, 1));
        var first = pace.types().get(0);
        assertEquals(1L, first.artTypeId());
        assertEquals(3, first.deliveries());
        assertEquals(new Duration(12, 3), first.sinceRequest());
        assertEquals(new Duration(5, 2), first.sinceStart());
        assertNull(pace.types().get(1).name());
        assertEquals(new Duration(0, 1), pace.types().get(1).sinceStart());
    }

    @Test
    void ignoresRequestsDatedAfterDelivery() {
        var pace = CreatorStudioPaceService.summarize(List.of(delivery(1L, -3, null)), YearMonth.of(2027, 1));
        assertEquals(new Duration(null, 0), pace.types().get(0).sinceRequest());
        assertEquals(1, pace.types().get(0).deliveries());
    }

    @Test
    void showsSixMonthsAcrossTheYearIncludingEmptyOnes() {
        var pace = CreatorStudioPaceService.summarize(List.of(delivery(1L, 2, 1)), YearMonth.of(2027, 1));
        assertEquals(List.of("2026-08", "2026-09", "2026-10", "2026-11", "2026-12", "2027-01"),
            pace.months().stream().map(CreatorStudioPaceService.MonthDeliveries::month).toList());
        assertEquals(1, pace.months().get(5).deliveries());
        assertEquals(0, pace.months().get(0).deliveries());
    }
}
