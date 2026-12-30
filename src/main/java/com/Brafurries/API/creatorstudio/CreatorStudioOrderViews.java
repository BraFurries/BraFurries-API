package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioTrackingDtos.*;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Status;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The only place that turns an order into what its client sees, so the link, the
 * client's account and the artist's preview can never disagree.
 */
final class CreatorStudioOrderViews {
    /** Sharing stops with the artist's access: they could no longer manage it. */
    static final String ARTIST_IS_ACTIVE = """
        EXISTS (SELECT 1 FROM creator_studio_subscriptions p
                 JOIN users o ON o.id=p.user_id AND o.merged_into_user_id IS NULL
                 WHERE p.user_id=c.owner_user_id AND p.status='ACTIVE' AND p.tier='PRO'
                   AND p.starts_at<=UTC_TIMESTAMP(6)
                   AND (p.expires_at IS NULL OR p.expires_at>UTC_TIMESTAMP(6)))
        """;

    private static final String SELECT = """
        SELECT c.id,c.title,c.status,c.requested_on,c.due_on,c.completed_at,
               COALESCE(NULLIF(TRIM(u.display_name),''),u.username) AS artist_name,
               COALESCE(s.show_steps,d.show_steps,1) AS show_steps,
               COALESCE(s.show_due,d.show_due,0) AS show_due,
               COALESCE(s.show_queue,d.show_queue,0) AS show_queue,
               CASE WHEN c.status='QUEUED' AND COALESCE(s.show_queue,d.show_queue,0)=1 THEN
                   (SELECT COUNT(*)+1 FROM creator_studio_commissions q
                     WHERE q.owner_user_id=c.owner_user_id AND q.status='QUEUED' AND q.queue_id<=>c.queue_id
                       AND (q.queue_order IS NULL,COALESCE(q.queue_order,0),q.requested_on,q.id)
                          <(c.queue_order IS NULL,COALESCE(c.queue_order,0),c.requested_on,c.id))
               END AS queue_position
        """;
    private static final String FROM = """
          FROM creator_studio_commissions c
          JOIN users u ON u.id=c.owner_user_id
          LEFT JOIN creator_studio_order_sharing s ON s.commission_id=c.id AND s.owner_user_id=c.owner_user_id
          LEFT JOIN creator_studio_sharing_defaults d ON d.owner_user_id=c.owner_user_id
        """;

    record Row(long id, long followId, OrderView view) {}

    private record Raw(long id, long followId, boolean showSteps, String title, String artistName, Status status,
                       LocalDate requestedOn, LocalDateTime deliveredAtUtc, LocalDate dueOn, Integer queuePosition) {}
    private record Step(String name, String status) {}

    private CreatorStudioOrderViews() {}

    /** One order, whoever is asking; callers have already checked that they may. */
    static List<Row> where(JdbcTemplate jdbc, String condition, Object... params) {
        return read(jdbc, SELECT + ",0 AS follow_id\n" + FROM + " WHERE " + condition, params);
    }

    /** Orders of confirmed clients, open ones first. */
    static List<Row> followedBy(JdbcTemplate jdbc, int userId, int limit) {
        return read(jdbc, SELECT + ",a.id AS follow_id\n" + FROM + """
              JOIN creator_studio_client_accounts a
                ON a.owner_user_id=c.owner_user_id AND a.linked_client_name=c.client_name
             WHERE a.user_id IN (SELECT id FROM users WHERE id=? OR merged_into_user_id=?)
               AND COALESCE(s.hidden_from_account,0)=0 AND
            """ + ARTIST_IS_ACTIVE + """
             ORDER BY CASE WHEN c.status='COMPLETED' THEN 1 ELSE 0 END,c.requested_on DESC,c.id DESC LIMIT ?
            """, userId, userId, limit);
    }

    private static List<Row> read(JdbcTemplate jdbc, String sql, Object... params) {
        List<Raw> found = jdbc.query(sql, (rs, n) -> raw(rs), params);
        if (found.isEmpty()) return List.of();
        Map<Long, List<Step>> steps = new HashMap<>();
        String marks = found.stream().map(row -> "?").collect(Collectors.joining(","));
        jdbc.query("SELECT commission_id,name,status FROM creator_studio_commission_steps"
                + " WHERE commission_id IN (" + marks + ") ORDER BY commission_id,position,id",
            rs -> { steps.computeIfAbsent(rs.getLong("commission_id"), id -> new ArrayList<>())
                .add(new Step(rs.getString("name"), rs.getString("status"))); },
            found.stream().map(row -> (Object) row.id()).toArray());
        return found.stream().map(row -> new Row(row.id(), row.followId(),
            view(row, steps.getOrDefault(row.id(), List.of())))).toList();
    }

    private static Raw raw(ResultSet rs) throws SQLException {
        Status status = Status.valueOf(rs.getString("status"));
        boolean delivered = status == Status.COMPLETED;
        var due = rs.getDate("due_on");
        var completed = rs.getTimestamp("completed_at");
        int position = rs.getInt("queue_position");
        Integer queue = rs.wasNull() ? null : position;
        return new Raw(rs.getLong("id"), rs.getLong("follow_id"), rs.getInt("show_steps") == 1,
            rs.getString("title"), rs.getString("artist_name"), status, rs.getDate("requested_on").toLocalDate(),
            delivered && completed != null ? completed.toLocalDateTime() : null,
            rs.getInt("show_due") == 1 && !delivered && due != null ? due.toLocalDate() : null, queue);
    }

    private static OrderView view(Raw row, List<Step> steps) {
        boolean delivered = row.status() == Status.COMPLETED;
        int current = delivered ? -1 : current(steps);
        List<TrackedStep> shown = null;
        if (row.showSteps() && !steps.isEmpty()) {
            shown = new ArrayList<>();
            for (int i = 0; i < steps.size(); i++) {
                // A delivered order has nothing left to do, whatever the artist left unticked.
                boolean done = delivered || "DONE".equals(steps.get(i).status());
                // In the queue no step is being worked on yet.
                boolean now = i == current && row.status() != Status.QUEUED;
                shown.add(new TrackedStep(steps.get(i).name(),
                    done ? StepState.DONE : now ? StepState.CURRENT : StepState.NEXT));
            }
        }
        String now = current < 0 || row.status() == Status.QUEUED ? null : steps.get(current).name();
        return new OrderView(row.title(), row.artistName(), row.status(), row.requestedOn(),
            row.deliveredAtUtc(), now, shown, row.dueOn(), row.queuePosition());
    }

    /** Same choice as CreatorStudioCommissionService.FIELDS. */
    private static int current(List<Step> steps) {
        for (String wanted : List.of("IN_PROGRESS", "WAITING_APPROVAL", "PENDING"))
            for (int i = 0; i < steps.size(); i++) if (wanted.equals(steps.get(i).status())) return i;
        return -1;
    }
}
