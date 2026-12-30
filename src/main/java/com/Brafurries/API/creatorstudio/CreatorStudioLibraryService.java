package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioLibraryDtos.*;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Commission;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** The artist's orders seen across: by client, by reference, and by search. */
@Service
public class CreatorStudioLibraryService {
    private static final int MAX_QUERY = 100;
    private static final int CLIENT_ORDERS = 100;

    // Grouping and joining use the column collation: "Duda" and "duda" are one client.
    private static final String CLIENTS = """
        SELECT MAX(c.id) AS order_id,c.client_name,COUNT(*) AS total_orders,
               SUM(CASE WHEN c.status<>'COMPLETED' THEN 1 ELSE 0 END) AS open_orders,
               MIN(c.requested_on) AS first_requested_on,MAX(c.requested_on) AS last_requested_on,MAX(n.notes) AS notes,
               MAX(COALESCE(NULLIF(TRIM(u.display_name),''),u.username)) AS account_name
          FROM creator_studio_commissions c
          LEFT JOIN creator_studio_client_notes n
            ON n.owner_user_id=c.owner_user_id AND n.client_name=c.client_name
          LEFT JOIN creator_studio_client_accounts a
            ON a.owner_user_id=c.owner_user_id AND a.linked_client_name=c.client_name
          LEFT JOIN users u ON u.id=a.user_id
         WHERE c.owner_user_id=?
        """;
    private static final RowMapper<Client> CLIENT = (rs, n) -> new Client(
        rs.getLong("order_id"), rs.getString("client_name"), rs.getLong("total_orders"),
        rs.getLong("open_orders"), rs.getDate("first_requested_on").toLocalDate(),
        rs.getDate("last_requested_on").toLocalDate(), rs.getString("notes"),
        rs.getString("account_name"));

    private static final String REFERENCES = """
          FROM creator_studio_reference_links r
          JOIN creator_studio_commissions c
            ON c.owner_user_id=r.owner_user_id AND c.id=r.commission_id
         WHERE r.owner_user_id=?
           AND (r.label LIKE ? ESCAPE '!' OR r.url LIKE ? ESCAPE '!'
             OR c.title LIKE ? ESCAPE '!' OR c.client_name LIKE ? ESCAPE '!')
        """;
    private static final RowMapper<ReferenceItem> REFERENCE = (rs, n) -> new ReferenceItem(
        rs.getLong("id"), rs.getLong("commission_id"), rs.getString("title"),
        rs.getString("client_name"), rs.getString("label"), rs.getString("url"));

    private final CreatorStudioAccessService access;
    private final JdbcTemplate jdbc;

    public CreatorStudioLibraryService(CreatorStudioAccessService access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public ClientPage clients(Authentication auth, String query, ClientSort sort, int page, int pageSize) {
        int owner = access.requirePro(auth);
        int offset = offset(page, pageSize);
        String like = like(query);
        Long total = jdbc.queryForObject("""
            SELECT COUNT(DISTINCT client_name) FROM creator_studio_commissions
             WHERE owner_user_id=? AND client_name LIKE ? ESCAPE '!'
            """, Long.class, owner, like);
        return new ClientPage(clientsLike(owner, query, sort, pageSize, offset), page, pageSize, total == null ? 0 : total);
    }

    @Transactional(readOnly = true)
    public ClientOrders client(Authentication auth, long orderId) {
        return client(access.requirePro(auth), orderId);
    }

    /** Blank removes the note. */
    @Transactional
    public ClientOrders saveNotes(Authentication auth, long orderId, SaveClientNotes input) {
        int owner = access.requirePro(auth);
        String notes = input == null || input.notes() == null ? "" : input.notes().trim();
        if (notes.length() > CreatorStudioClientNotes.MAX_LENGTH)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Anotação muito longa");
        // Holding the order keeps a rename or a purge from orphaning the note.
        List<String> names = jdbc.query("""
            SELECT client_name FROM creator_studio_commissions
             WHERE owner_user_id=? AND id=? FOR UPDATE
            """, (rs, n) -> rs.getString("client_name"), owner, orderId);
        if (names.isEmpty()) throw notFound();
        if (notes.isEmpty()) {
            jdbc.update("DELETE FROM creator_studio_client_notes WHERE owner_user_id=? AND client_name=?",
                owner, names.get(0));
        } else {
            jdbc.update("""
                INSERT INTO creator_studio_client_notes(owner_user_id,client_name,notes,created_at,updated_at)
                VALUES (?,?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE notes=VALUES(notes),updated_at=UTC_TIMESTAMP(6)
                """, owner, names.get(0), notes);
        }
        return client(owner, orderId);
    }

    @Transactional(readOnly = true)
    public ReferencePage references(Authentication auth, String query, int page, int pageSize) {
        int owner = access.requirePro(auth);
        int offset = offset(page, pageSize);
        String like = like(query);
        Long total = jdbc.queryForObject("SELECT COUNT(*)\n" + REFERENCES, Long.class,
            owner, like, like, like, like);
        List<ReferenceItem> items = jdbc.query("SELECT r.id,r.commission_id,c.title,c.client_name,r.label,r.url\n"
            + REFERENCES + " ORDER BY r.id DESC LIMIT ? OFFSET ?", REFERENCE,
            owner, like, like, like, like, pageSize, offset);
        return new ReferencePage(items, page, pageSize, total == null ? 0 : total);
    }

    /** Orders by title or client, open ones first, delivered ones included. */
    @Transactional(readOnly = true)
    public SearchResult search(Authentication auth, String query) {
        int owner = access.requirePro(auth);
        String like = like(query);
        if (query == null || query.isBlank()) return new SearchResult(List.of(), List.of());
        List<Commission> orders = jdbc.query(CreatorStudioCommissionService.FIELDS + """
             WHERE owner_user_id=? AND (title LIKE ? ESCAPE '!' OR client_name LIKE ? ESCAPE '!')
             ORDER BY CASE WHEN status='COMPLETED' THEN 1 ELSE 0 END,requested_on DESC,id DESC LIMIT 12
            """, CreatorStudioCommissionService.COMMISSION_MAPPER, owner, like, like);
        return new SearchResult(orders, clientsLike(owner, query, ClientSort.RECENT, 5, 0));
    }

    private ClientOrders client(int owner, long orderId) {
        List<Client> found = jdbc.query(CLIENTS + """
               AND c.client_name=(SELECT o.client_name FROM creator_studio_commissions o
                                   WHERE o.owner_user_id=? AND o.id=?)
             GROUP BY c.client_name
            """, CLIENT, owner, owner, orderId);
        if (found.isEmpty()) throw notFound();
        List<Commission> orders = jdbc.query(CreatorStudioCommissionService.FIELDS + """
             WHERE owner_user_id=? AND client_name=?
             ORDER BY CASE WHEN status='COMPLETED' THEN 1 ELSE 0 END,requested_on DESC,id DESC LIMIT ?
            """, CreatorStudioCommissionService.COMMISSION_MAPPER, owner, found.get(0).name(), CLIENT_ORDERS);
        return new ClientOrders(found.get(0), orders);
    }

    /** Someone with exactly the typed name always comes first. */
    private List<Client> clientsLike(int owner, String query, ClientSort sort, int limit, int offset) {
        String frequent = sort == ClientSort.FREQUENT ? "total_orders DESC," : "";
        return jdbc.query(CLIENTS + """
               AND c.client_name LIKE ? ESCAPE '!'
             GROUP BY c.client_name
             ORDER BY CASE WHEN c.client_name=? THEN 0 ELSE 1 END,
            """ + frequent + "last_requested_on DESC,order_id DESC LIMIT ? OFFSET ?",
            CLIENT, owner, like(query), query == null ? "" : query.trim(), limit, offset);
    }

    /** What the artist typed is always text, never a pattern. */
    private static String like(String query) {
        String text = query == null ? "" : query.trim();
        if (text.length() > MAX_QUERY)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Busca muito longa");
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static int offset(int page, int pageSize) {
        if (page < 1 || page > 100_000 || pageSize < 1 || pageSize > 100)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Paginação inválida");
        return (page - 1) * pageSize;
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Cliente não encontrado");
    }
}
