package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioPublicDtos.*;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Status;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** The artist's separate queues and the public page that shows them. */
@Service
public class CreatorStudioQueueService {
    private static final int MAX_QUEUES = 20;
    private static final int MAX_OPEN = 600;
    private static final int MAX_FINISHED = 12;
    private static final Pattern HANDLE = Pattern.compile("^[a-z0-9][a-z0-9-]{1,28}[a-z0-9]$");
    private static final String VISIBLE = " COALESCE(s.public_mode,'NAME')<>'HIDDEN' ";
    private static final String SHARING = " LEFT JOIN creator_studio_order_sharing s ON s.commission_id=c.id AND s.owner_user_id=c.owner_user_id ";

    // The current step is chosen like CreatorStudioCommissionService.FIELDS does.
    private static final String PUBLIC_ORDERS = """
        SELECT c.status,c.title,c.completed_at,COALESCE(s.public_mode,'NAME') AS public_mode,
               t.name AS kind,q.name AS queue_name,
               (SELECT x.name FROM creator_studio_commission_steps x WHERE x.commission_id=c.id AND x.status<>'DONE'
                 ORDER BY CASE x.status WHEN 'IN_PROGRESS' THEN 0 WHEN 'WAITING_APPROVAL' THEN 1 ELSE 2 END,x.position,x.id
                 LIMIT 1) AS step,
               (SELECT COUNT(*) FROM creator_studio_commission_steps x WHERE x.commission_id=c.id) AS steps_total,
               (SELECT COUNT(*) FROM creator_studio_commission_steps x WHERE x.commission_id=c.id AND x.status='DONE') AS steps_done
          FROM creator_studio_commissions c
          LEFT JOIN creator_studio_order_sharing s ON s.commission_id=c.id AND s.owner_user_id=c.owner_user_id
          LEFT JOIN creator_studio_art_types t ON t.id=c.art_type_id AND t.owner_user_id=c.owner_user_id
          LEFT JOIN creator_studio_queues q ON q.id=c.queue_id AND q.owner_user_id=c.owner_user_id
         WHERE c.owner_user_id=? AND
        """;

    private record Shown(Status status, PublicOrder order) {}

    private final CreatorStudioAccessService access;
    private final JdbcTemplate jdbc;

    public CreatorStudioQueueService(CreatorStudioAccessService access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    // Queues

    @Transactional(readOnly = true)
    public List<Queue> queues(Authentication auth) {
        return queues(access.requirePro(auth));
    }

    @Transactional
    public List<Queue> addQueue(Authentication auth, SaveQueue input) {
        int owner = access.requirePro(auth);
        String name = queueName(input);
        List<Integer> positions = jdbc.query(
            "SELECT position FROM creator_studio_queues WHERE owner_user_id=? ORDER BY position FOR UPDATE",
            (rs, n) -> rs.getInt("position"), owner);
        if (positions.size() >= MAX_QUEUES) throw new ResponseStatusException(HttpStatus.CONFLICT, "Limite de 20 filas");
        int next = positions.isEmpty() ? 0 : positions.get(positions.size() - 1) + 1;
        unique(() -> jdbc.update("INSERT INTO creator_studio_queues(owner_user_id,name,position,created_at) VALUES (?,?,?,UTC_TIMESTAMP(6))",
            owner, name, next));
        return queues(owner);
    }

    @Transactional
    public List<Queue> renameQueue(Authentication auth, long id, SaveQueue input) {
        int owner = access.requirePro(auth);
        String name = queueName(input);
        requireQueue(jdbc, owner, id);
        unique(() -> jdbc.update("UPDATE creator_studio_queues SET name=? WHERE owner_user_id=? AND id=?", name, owner, id));
        return queues(owner);
    }

    @Transactional
    public List<Queue> reorderQueues(Authentication auth, ReorderQueues input) {
        int owner = access.requirePro(auth);
        List<Long> current = jdbc.query("SELECT id FROM creator_studio_queues WHERE owner_user_id=? FOR UPDATE",
            (rs, n) -> rs.getLong("id"), owner);
        List<Long> wanted = input == null || input.ids() == null ? List.of() : input.ids();
        if (wanted.size() != current.size() || !new HashSet<>(wanted).equals(new HashSet<>(current)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "As filas mudaram; atualize a página");
        for (int i = 0; i < wanted.size(); i++)
            jdbc.update("UPDATE creator_studio_queues SET position=? WHERE owner_user_id=? AND id=?", i, owner, wanted.get(i));
        return queues(owner);
    }

    /** Its orders go back to the main queue. */
    @Transactional
    public List<Queue> removeQueue(Authentication auth, long id) {
        int owner = access.requirePro(auth);
        requireQueue(jdbc, owner, id);
        jdbc.update("UPDATE creator_studio_commissions SET queue_id=NULL,queue_order=NULL WHERE owner_user_id=? AND queue_id=?", owner, id);
        jdbc.update("DELETE FROM creator_studio_queues WHERE owner_user_id=? AND id=?", owner, id);
        return queues(owner);
    }

    @Transactional
    public void moveOrder(Authentication auth, long orderId, SetQueue input) {
        int owner = access.requirePro(auth);
        Long queue = input == null ? null : input.queueId();
        lockOrder(owner, orderId);
        if (queue != null) requireQueue(jdbc, owner, queue);
        jdbc.update("""
            UPDATE creator_studio_commissions SET queue_order=IF(queue_id<=>?,queue_order,NULL),queue_id=?,updated_at=UTC_TIMESTAMP(6)
             WHERE owner_user_id=? AND id=?
            """, queue, queue, owner, orderId);
    }

    /** How a queue is read: first what was arranged by hand, then by request date. */
    static final String QUEUE_ORDER = " ORDER BY queue_order IS NULL,queue_order,requested_on,id ";

    /** Writes down the current places, so that what comes next goes to the end. Answers with the last one. */
    static int arrange(JdbcTemplate jdbc, int owner, Long queue) {
        jdbc.update("""
            UPDATE creator_studio_commissions c JOIN (
                SELECT id,ROW_NUMBER() OVER (ORDER BY queue_order IS NULL,queue_order,requested_on,id) AS place
                  FROM creator_studio_commissions WHERE owner_user_id=? AND queue_id<=>? AND status<>'COMPLETED') p ON p.id=c.id
               SET c.queue_order=p.place,c.updated_at=c.updated_at
             WHERE c.owner_user_id=?
            """, owner, queue, owner);
        Integer last = jdbc.queryForObject("""
            SELECT COALESCE(MAX(queue_order),0) FROM creator_studio_commissions
             WHERE owner_user_id=? AND queue_id<=>? AND status<>'COMPLETED'
            """, Integer.class, owner, queue);
        return last == null ? 0 : last;
    }

    static void requireQueue(JdbcTemplate jdbc, int owner, long id) {
        if (jdbc.query("SELECT id FROM creator_studio_queues WHERE owner_user_id=? AND id=? FOR UPDATE",
                (rs, n) -> rs.getLong("id"), owner, id).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Fila não encontrada");
    }

    // The public page

    @Transactional
    public void setPublicMode(Authentication auth, long orderId, SavePublicMode input) {
        int owner = access.requirePro(auth);
        if (input == null || input.mode() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        lockOrder(owner, orderId);
        jdbc.update("""
            INSERT INTO creator_studio_order_sharing(commission_id,owner_user_id,public_mode,updated_at)
            VALUES (?,?,?,UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE public_mode=VALUES(public_mode),updated_at=UTC_TIMESTAMP(6)
            """, orderId, owner, input.mode().name());
        // What was waiting to be announced is about the way it appeared before.
        if (input.mode() == PublicMode.HIDDEN)
            jdbc.update("DELETE FROM creator_studio_pending_notices WHERE commission_id=? AND owner_user_id=?", orderId, owner);
    }

    @Transactional(readOnly = true)
    public PublicQueueSettings settings(Authentication auth) {
        return settings(access.requirePro(auth));
    }

    @Transactional
    public PublicQueueSettings saveSettings(Authentication auth, SavePublicQueue input) {
        int owner = access.requirePro(auth);
        String handle = input == null || input.handle() == null ? "" : input.handle().trim().toLowerCase(Locale.ROOT);
        String message = input == null || input.message() == null || input.message().isBlank() ? null : input.message().trim();
        if (!HANDLE.matcher(handle).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
            "Use de 3 a 30 letras, números ou hífens no endereço");
        if (message != null && message.length() > 300) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recado muito longo");
        List<Integer> taken = jdbc.query("SELECT owner_user_id FROM creator_studio_public_queues WHERE handle=? FOR UPDATE",
            (rs, n) -> rs.getInt("owner_user_id"), handle);
        if (!taken.isEmpty() && taken.get(0) != owner) throw handleTaken();
        try {
            jdbc.update("""
                INSERT INTO creator_studio_public_queues(owner_user_id,enabled,handle,message,updated_at)
                VALUES (?,?,?,?,UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE enabled=VALUES(enabled),handle=VALUES(handle),message=VALUES(message),
                    updated_at=UTC_TIMESTAMP(6)
                """, owner, input.enabled(), handle, message);
        } catch (DuplicateKeyException e) {
            throw handleTaken();
        }
        return settings(owner);
    }

    /** Public. Unknown, closed and suspended queues answer exactly the same. */
    @Transactional(readOnly = true)
    public PublicQueue publicQueue(String handle) {
        record Page(int owner, String artist, String message) {}
        List<Page> found = handle == null || !HANDLE.matcher(handle).matches() ? List.of() : jdbc.query("""
            SELECT c.owner_user_id,c.message,COALESCE(NULLIF(TRIM(u.display_name),''),u.username) AS artist_name
              FROM creator_studio_public_queues c JOIN users u ON u.id=c.owner_user_id
             WHERE c.handle=? AND c.enabled=1 AND
            """ + CreatorStudioOrderViews.ARTIST_IS_ACTIVE,
            (rs, n) -> new Page(rs.getInt("owner_user_id"), rs.getString("artist_name"), rs.getString("message")), handle);
        if (found.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Fila não disponível");
        Page page = found.get(0);
        List<Shown> open = jdbc.query(PUBLIC_ORDERS + " c.status<>'COMPLETED' AND" + VISIBLE
            + "ORDER BY q.position IS NOT NULL,q.position,c.queue_order IS NULL,c.queue_order,c.requested_on,c.id LIMIT " + MAX_OPEN, (rs, n) -> shown(rs), page.owner());
        List<Shown> finished = jdbc.query(PUBLIC_ORDERS + " c.status='COMPLETED' AND c.completed_at>=UTC_TIMESTAMP(6)-INTERVAL 60 DAY AND"
            + VISIBLE + "ORDER BY c.completed_at DESC,c.id DESC LIMIT " + MAX_FINISHED, (rs, n) -> shown(rs), page.owner());
        List<PublicOrder> working = new ArrayList<>();
        List<PublicOrder> paused = new ArrayList<>();
        Map<String, List<PublicOrder>> waiting = new LinkedHashMap<>();
        for (Shown item : open) switch (item.status()) {
            case QUEUED -> waiting.computeIfAbsent(item.order().queue(), name -> new ArrayList<>()).add(item.order());
            case PAUSED -> paused.add(item.order());
            default -> working.add(item.order());
        }
        return new PublicQueue(page.artist(), page.message(), working,
            waiting.entrySet().stream().map(entry -> new WaitingQueue(entry.getKey(), entry.getValue())).toList(),
            paused, finished.stream().map(Shown::order).toList());
    }

    private static Shown shown(ResultSet rs) throws SQLException {
        Status status = Status.valueOf(rs.getString("status"));
        boolean anonymous = PublicMode.valueOf(rs.getString("public_mode")) != PublicMode.NAME;
        boolean started = status != Status.QUEUED && status != Status.COMPLETED;
        int total = rs.getInt("steps_total");
        var completed = rs.getTimestamp("completed_at");
        LocalDate finishedOn = status == Status.COMPLETED && completed != null ? completed.toLocalDateTime().toLocalDate() : null;
        return new Shown(status, new PublicOrder(anonymous ? null : rs.getString("title"), anonymous ? rs.getString("kind") : null,
            rs.getString("queue_name"), started ? rs.getString("step") : null,
            started && total > 0 ? rs.getInt("steps_done") : null, started && total > 0 ? total : null, finishedOn));
    }

    private PublicQueueSettings settings(int owner) {
        Long open = jdbc.queryForObject("SELECT COUNT(*) FROM creator_studio_commissions c" + SHARING
            + "WHERE c.owner_user_id=? AND c.status<>'COMPLETED' AND" + VISIBLE, Long.class, owner);
        long orders = open == null ? 0 : open;
        return jdbc.query("SELECT enabled,handle,message FROM creator_studio_public_queues WHERE owner_user_id=?",
            (rs, n) -> new PublicQueueSettings(rs.getInt("enabled") == 1, rs.getString("handle"), rs.getString("message"), orders), owner)
            .stream().findFirst().orElseGet(() -> new PublicQueueSettings(false, suggestedHandle(owner), null, orders));
    }

    private String suggestedHandle(int owner) {
        String name = jdbc.queryForObject("SELECT COALESCE(NULLIF(TRIM(display_name),''),username) FROM users WHERE id=?", String.class, owner);
        String plain = Normalizer.normalize(name == null ? "" : name, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
            .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        plain = plain.substring(0, Math.min(30, plain.length())).replaceAll("^-+|-+$", "");
        return HANDLE.matcher(plain).matches() ? plain : "";
    }

    private List<Queue> queues(int owner) {
        return jdbc.query("""
            SELECT q.id,q.name,(SELECT COUNT(*) FROM creator_studio_commissions c
                    WHERE c.owner_user_id=q.owner_user_id AND c.queue_id=q.id AND c.status<>'COMPLETED') AS open_orders
              FROM creator_studio_queues q WHERE q.owner_user_id=? ORDER BY q.position,q.id
            """, (rs, n) -> new Queue(rs.getLong("id"), rs.getString("name"), rs.getLong("open_orders")), owner);
    }

    private void lockOrder(int owner, long orderId) {
        if (jdbc.query("SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND id=? FOR UPDATE",
                (rs, n) -> rs.getLong("id"), owner, orderId).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Pedido não encontrado");
    }

    private static String queueName(SaveQueue input) {
        String name = input == null || input.name() == null ? "" : input.name().trim();
        if (name.isEmpty() || name.length() > 60) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dê um nome de até 60 caracteres à fila");
        return name;
    }

    private static void unique(Runnable change) {
        try {
            change.run();
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Você já tem uma fila com esse nome");
        }
    }

    private static ResponseStatusException handleTaken() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Esse endereço já é de outra pessoa");
    }
}
