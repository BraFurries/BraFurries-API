package com.Brafurries.API.creatorstudio;

import java.sql.Date;
import java.sql.Timestamp;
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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** What the artist gets asked for, delivers, and how long it takes, over a few months. */
@Service
public class CreatorStudioPaceService {
    /** Days as the artists live them; the database keeps UTC. */
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    /** Delivered orders are kept for a year, so nothing older could be complete. */
    private static final int MAX_MONTHS = 12;
    private static final int MAX_ORDERS = 5000;

    /** Median days and how many deliveries they come from; days is null without any. */
    public record Duration(Integer days, int deliveries) {}
    /** orders: asked for in the period; deliveries: finished in the period. */
    public record TypePace(Long artTypeId, String name, int orders, int deliveries,
                           Duration sinceRequest, Duration sinceStart) {}
    public record Month(String month, int orders, int deliveries) {}
    /** of: deliveries that had an agreed date. */
    public record OnTime(int deliveries, int of) {}
    /** Clients who ordered in the period, and how many of them had ordered another time too. */
    public record Clients(int total, int returning, List<TopClient> top) {}
    /** orders: asked for in the period. orderId stands for the client in links. */
    public record TopClient(long orderId, String name, int orders) {}
    public record Pace(int orders, int deliveries, OnTime onTime, Clients clients,
                       List<TypePace> types, List<Month> months) {}

    /** completed is null while the order is open. */
    record Order(Long typeId, String typeName, LocalDate requested, LocalDate due,
                 LocalDate started, LocalDate completed) {}

    private final CreatorStudioAccessService access;
    private final JdbcTemplate jdbc;

    public CreatorStudioPaceService(CreatorStudioAccessService access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Pace pace(Authentication auth, int months) {
        int owner = access.requirePro(auth);
        if (months < 1 || months > MAX_MONTHS)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Período inválido");
        YearMonth current = YearMonth.now(ZONE);
        LocalDate start = current.minusMonths(months - 1L).atDay(1);
        LocalDateTime startUtc = start.atStartOfDay(ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        List<Order> orders = jdbc.query("""
            SELECT c.art_type_id,t.name,c.requested_on,c.due_on,c.started_at,
                   CASE WHEN c.status='COMPLETED' THEN c.completed_at END AS completed_at
              FROM creator_studio_commissions c
              LEFT JOIN creator_studio_art_types t
                ON t.owner_user_id=c.owner_user_id AND t.id=c.art_type_id
             WHERE c.owner_user_id=?
               AND (c.requested_on>=? OR (c.status='COMPLETED' AND c.completed_at>=?))
             ORDER BY c.id DESC LIMIT ?
            """, (rs, n) -> {
                long type = rs.getLong("art_type_id");
                Long typeId = rs.wasNull() ? null : type;
                var due = rs.getDate("due_on");
                return new Order(typeId, rs.getString("name"), rs.getDate("requested_on").toLocalDate(),
                    due == null ? null : due.toLocalDate(),
                    day(rs.getTimestamp("started_at")), day(rs.getTimestamp("completed_at")));
            }, owner, Date.valueOf(start), Timestamp.valueOf(startUtc), MAX_ORDERS);
        // Only people who came back within the period: a list of single orders ranks nobody.
        List<TopClient> top = jdbc.query("""
            SELECT MAX(id) AS order_id,client_name,COUNT(*) AS orders,MAX(requested_on) AS last_requested_on
              FROM creator_studio_commissions
             WHERE owner_user_id=? AND requested_on>=?
             GROUP BY client_name HAVING COUNT(*)>1
             ORDER BY orders DESC,last_requested_on DESC,order_id DESC LIMIT 5
            """, (rs, n) -> new TopClient(rs.getLong("order_id"), rs.getString("client_name"), rs.getInt("orders")),
            owner, Date.valueOf(start));
        Clients clients = jdbc.queryForObject("""
            SELECT COUNT(*) AS total,COALESCE(SUM(CASE WHEN x.orders>1 THEN 1 ELSE 0 END),0) AS returning_clients
              FROM (SELECT COUNT(*) AS orders,MAX(requested_on) AS last_requested_on
                      FROM creator_studio_commissions WHERE owner_user_id=? GROUP BY client_name) x
             WHERE x.last_requested_on>=?
            """, (rs, n) -> new Clients(rs.getInt("total"), rs.getInt("returning_clients"), top),
            owner, Date.valueOf(start));
        return summarize(orders, clients, current, months);
    }

    static Pace summarize(List<Order> orders, Clients clients, YearMonth current, int monthCount) {
        LocalDate start = current.minusMonths(monthCount - 1L).atDay(1);
        List<Order> asked = orders.stream().filter(item -> !item.requested().isBefore(start)).toList();
        List<Order> done = orders.stream()
            .filter(item -> item.completed() != null && !item.completed().isBefore(start)).toList();

        Map<Long, List<Order>> byType = new LinkedHashMap<>();
        orders.forEach(item -> byType.computeIfAbsent(item.typeId(), key -> new ArrayList<>()).add(item));
        List<TypePace> types = byType.values().stream().map(items -> {
                List<Order> finished = items.stream()
                    .filter(item -> item.completed() != null && !item.completed().isBefore(start)).toList();
                return new TypePace(items.get(0).typeId(), items.get(0).typeName(),
                    (int) items.stream().filter(item -> !item.requested().isBefore(start)).count(), finished.size(),
                    duration(finished, Order::requested), duration(finished, Order::started));
            })
            .sorted(Comparator.comparingInt(TypePace::orders).thenComparingInt(TypePace::deliveries).reversed())
            .toList();

        List<Month> months = new ArrayList<>();
        for (int back = monthCount - 1; back >= 0; back--) {
            YearMonth month = current.minusMonths(back);
            months.add(new Month(month.toString(),
                (int) asked.stream().filter(item -> YearMonth.from(item.requested()).equals(month)).count(),
                (int) done.stream().filter(item -> YearMonth.from(item.completed()).equals(month)).count()));
        }
        List<Order> dated = done.stream().filter(item -> item.due() != null).toList();
        return new Pace(asked.size(), done.size(), new OnTime((int) dated.stream()
            .filter(item -> !item.completed().isAfter(item.due())).count(), dated.size()), clients, types, months);
    }

    /** The median, so one order that sat for months does not distort the usual time. */
    private static Duration duration(List<Order> items, Function<Order, LocalDate> from) {
        List<Long> days = items.stream()
            .map(item -> from.apply(item) == null ? null : ChronoUnit.DAYS.between(from.apply(item), item.completed()))
            // A request dated after its delivery is a typing mistake, not a duration.
            .filter(Objects::nonNull).filter(value -> value >= 0).sorted().toList();
        if (days.isEmpty()) return new Duration(null, 0);
        int middle = days.size() / 2;
        double median = days.size() % 2 == 1 ? days.get(middle) : (days.get(middle - 1) + days.get(middle)) / 2.0;
        return new Duration((int) Math.ceil(median), days.size());
    }

    private static LocalDate day(Timestamp utc) {
        return utc == null ? null
            : utc.toLocalDateTime().atOffset(ZoneOffset.UTC).atZoneSameInstant(ZONE).toLocalDate();
    }
}
