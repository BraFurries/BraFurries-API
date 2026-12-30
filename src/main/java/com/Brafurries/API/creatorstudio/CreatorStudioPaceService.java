package com.Brafurries.API.creatorstudio;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** How long the artist's own work takes, from what they delivered in the last year. */
@Service
public class CreatorStudioPaceService {
    /** Days as the artists live them; the database keeps UTC. */
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final int MONTHS_SHOWN = 6;
    private static final int MAX_ORDERS = 5000;

    /** Median days and how many deliveries they come from; days is null without any. */
    public record Duration(Integer days, int deliveries) {}
    public record TypePace(Long artTypeId, String name, int deliveries, Duration sinceRequest, Duration sinceStart) {}
    public record MonthDeliveries(String month, int deliveries) {}
    public record Pace(List<TypePace> types, List<MonthDeliveries> months) {}

    record Delivery(Long typeId, String typeName, LocalDate requested, LocalDate started, LocalDate completed) {}

    private final CreatorStudioAccessService access;
    private final JdbcTemplate jdbc;

    public CreatorStudioPaceService(CreatorStudioAccessService access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Pace pace(Authentication auth) {
        int owner = access.requirePro(auth);
        List<Delivery> deliveries = jdbc.query("""
            SELECT c.art_type_id,t.name,c.requested_on,c.started_at,c.completed_at
              FROM creator_studio_commissions c
              LEFT JOIN creator_studio_art_types t
                ON t.owner_user_id=c.owner_user_id AND t.id=c.art_type_id
             WHERE c.owner_user_id=? AND c.status='COMPLETED'
               AND c.completed_at>=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 YEAR)
             ORDER BY c.completed_at DESC LIMIT ?
            """, (rs, n) -> {
                long type = rs.getLong("art_type_id");
                Long typeId = rs.wasNull() ? null : type;
                var started = rs.getTimestamp("started_at");
                return new Delivery(typeId, rs.getString("name"), rs.getDate("requested_on").toLocalDate(),
                    started == null ? null : day(started.toLocalDateTime()),
                    day(rs.getTimestamp("completed_at").toLocalDateTime()));
            }, owner, MAX_ORDERS);
        return summarize(deliveries, YearMonth.now(ZONE));
    }

    static Pace summarize(List<Delivery> deliveries, YearMonth current) {
        Map<Long, List<Delivery>> byType = new LinkedHashMap<>();
        deliveries.forEach(item -> byType.computeIfAbsent(item.typeId(), key -> new ArrayList<>()).add(item));
        List<TypePace> types = byType.values().stream()
            .map(items -> new TypePace(items.get(0).typeId(), items.get(0).typeName(), items.size(),
                duration(items, Delivery::requested), duration(items, Delivery::started)))
            .sorted(Comparator.comparingInt(TypePace::deliveries).reversed())
            .toList();
        List<MonthDeliveries> months = new ArrayList<>();
        for (int back = MONTHS_SHOWN - 1; back >= 0; back--) {
            YearMonth month = current.minusMonths(back);
            months.add(new MonthDeliveries(month.toString(), (int) deliveries.stream()
                .filter(item -> YearMonth.from(item.completed()).equals(month)).count()));
        }
        return new Pace(types, months);
    }

    /** The median, so one order that sat for months does not distort the usual time. */
    private static Duration duration(List<Delivery> items, Function<Delivery, LocalDate> from) {
        List<Long> days = items.stream()
            .map(item -> from.apply(item) == null ? null : ChronoUnit.DAYS.between(from.apply(item), item.completed()))
            // A request dated after its delivery is a typing mistake, not a duration.
            .filter(Objects::nonNull).filter(value -> value >= 0).sorted().toList();
        if (days.isEmpty()) return new Duration(null, 0);
        int middle = days.size() / 2;
        double median = days.size() % 2 == 1 ? days.get(middle) : (days.get(middle - 1) + days.get(middle)) / 2.0;
        return new Duration((int) Math.ceil(median), days.size());
    }

    private static LocalDate day(LocalDateTime utc) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZONE).toLocalDate();
    }
}
