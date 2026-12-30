package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioTrackingDtos.*;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** The artist's control over what clients see and who they are. */
@Service
public class CreatorStudioSharingService {
    private static final int MAX_REQUESTS = 50;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final RowMapper<ClientAccount> ACCOUNT = (rs, n) -> new ClientAccount(rs.getLong("id"),
        rs.getString("account_name"), rs.getString("username"), AccountStatus.valueOf(rs.getString("status")));

    private final CreatorStudioAccessService access;
    private final JdbcTemplate jdbc;

    public CreatorStudioSharingService(CreatorStudioAccessService access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Visibility defaults(Authentication auth) {
        return defaultsOf(access.requirePro(auth));
    }

    @Transactional
    public Visibility saveDefaults(Authentication auth, Visibility input) {
        int owner = access.requirePro(auth);
        if (input == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        jdbc.update("""
            INSERT INTO creator_studio_sharing_defaults(owner_user_id,show_steps,show_due,show_queue,updated_at)
            VALUES (?,?,?,?,UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE show_steps=VALUES(show_steps),show_due=VALUES(show_due),
                show_queue=VALUES(show_queue),updated_at=UTC_TIMESTAMP(6)
            """, owner, input.showSteps(), input.showDue(), input.showQueue());
        return defaultsOf(owner);
    }

    @Transactional(readOnly = true)
    public Sharing sharing(Authentication auth, long orderId) {
        return sharing(access.requirePro(auth), orderId);
    }

    /** From here on the order keeps its own choices, whatever the defaults become. */
    @Transactional
    public Sharing save(Authentication auth, long orderId, SaveSharing input) {
        int owner = access.requirePro(auth);
        if (input == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        lockOrder(owner, orderId);
        jdbc.update("""
            INSERT INTO creator_studio_order_sharing
                (commission_id,owner_user_id,hidden_from_account,show_steps,show_due,show_queue,updated_at)
            VALUES (?,?,?,?,?,?,UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE hidden_from_account=VALUES(hidden_from_account),show_steps=VALUES(show_steps),
                show_due=VALUES(show_due),show_queue=VALUES(show_queue),updated_at=UTC_TIMESTAMP(6)
            """, orderId, owner, input.hiddenFromAccount(), input.showSteps(), input.showDue(), input.showQueue());
        return sharing(owner, orderId);
    }

    /** Keeps the link that already exists: the client may have it saved. */
    @Transactional
    public Sharing createLink(Authentication auth, long orderId) {
        int owner = access.requirePro(auth);
        lockOrder(owner, orderId);
        jdbc.update("""
            INSERT INTO creator_studio_order_sharing(commission_id,owner_user_id,link_token,link_created_at,updated_at)
            VALUES (?,?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE
                link_created_at=COALESCE(link_created_at,VALUES(link_created_at)),
                link_token=COALESCE(link_token,VALUES(link_token)),updated_at=UTC_TIMESTAMP(6)
            """, orderId, owner, newToken());
        return sharing(owner, orderId);
    }

    /** The old address stops working for good; a new link is a new address. */
    @Transactional
    public Sharing cancelLink(Authentication auth, long orderId) {
        int owner = access.requirePro(auth);
        lockOrder(owner, orderId);
        jdbc.update("""
            UPDATE creator_studio_order_sharing SET link_token=NULL,link_created_at=NULL,updated_at=UTC_TIMESTAMP(6)
             WHERE commission_id=? AND owner_user_id=?
            """, orderId, owner);
        return sharing(owner, orderId);
    }

    /** People waiting for this artist, oldest first. */
    @Transactional(readOnly = true)
    public List<AccountRequest> requests(Authentication auth) {
        int owner = access.requirePro(auth);
        return jdbc.query("""
            SELECT a.id,a.client_name,a.requested_at,u.username,
                   COALESCE(NULLIF(TRIM(u.display_name),''),u.username) AS account_name,
                   (SELECT MAX(c.id) FROM creator_studio_commissions c
                     WHERE c.owner_user_id=a.owner_user_id AND c.client_name=a.client_name) AS order_id
              FROM creator_studio_client_accounts a JOIN users u ON u.id=a.user_id
             WHERE a.owner_user_id=? AND a.status='PENDING'
            HAVING order_id IS NOT NULL
             ORDER BY a.requested_at,a.id LIMIT ?
            """, (rs, n) -> new AccountRequest(rs.getLong("id"), rs.getString("client_name"), rs.getLong("order_id"),
                rs.getString("account_name"), rs.getString("username"),
                rs.getTimestamp("requested_at").toLocalDateTime()), owner, MAX_REQUESTS);
    }

    /** From here on the account sees every order of that client the artist does not hide. */
    @Transactional
    public void accept(Authentication auth, long accountId) {
        int owner = access.requirePro(auth);
        List<String> names = jdbc.query(
            "SELECT client_name FROM creator_studio_client_accounts WHERE owner_user_id=? AND id=?",
            (rs, n) -> rs.getString("client_name"), owner, accountId);
        // Orders first, like a rename does: a client cannot lose their last order meanwhile.
        if (names.isEmpty() || jdbc.query("""
                SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND client_name=? FOR UPDATE
                """, (rs, n) -> rs.getLong("id"), owner, names.get(0)).isEmpty()) throw accountNotFound();
        try {
            jdbc.update("""
                UPDATE creator_studio_client_accounts
                   SET linked_at=COALESCE(linked_at,UTC_TIMESTAMP(6)),status='LINKED'
                 WHERE owner_user_id=? AND id=?
                """, owner, accountId);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Este cliente já está vinculado a outra conta. Desvincule antes de confirmar.");
        }
        Integer linked = jdbc.queryForObject("""
            SELECT COUNT(*) FROM creator_studio_client_accounts WHERE owner_user_id=? AND id=? AND status='LINKED'
            """, Integer.class, owner, accountId);
        if (linked == null || linked != 1) throw accountNotFound();
    }

    /** Declines a request or unlinks an account. */
    @Transactional
    public void remove(Authentication auth, long accountId) {
        int owner = access.requirePro(auth);
        if (jdbc.update("DELETE FROM creator_studio_client_accounts WHERE owner_user_id=? AND id=?",
                owner, accountId) != 1) throw accountNotFound();
    }

    private Sharing sharing(int owner, long orderId) {
        var rows = CreatorStudioOrderViews.where(jdbc, "c.owner_user_id=? AND c.id=?", owner, orderId);
        if (rows.isEmpty()) throw orderNotFound();
        List<ClientAccount> accounts = jdbc.query("""
            SELECT a.id,a.status,u.username,COALESCE(NULLIF(TRIM(u.display_name),''),u.username) AS account_name
              FROM creator_studio_client_accounts a JOIN users u ON u.id=a.user_id
              JOIN creator_studio_commissions c ON c.owner_user_id=a.owner_user_id AND c.client_name=a.client_name
             WHERE c.owner_user_id=? AND c.id=? ORDER BY CASE a.status WHEN 'LINKED' THEN 0 ELSE 1 END,a.requested_at,a.id
            """, ACCOUNT, owner, orderId);
        Visibility defaults = defaultsOf(owner);
        return jdbc.query("""
            SELECT link_token,hidden_from_account,show_steps,show_due,show_queue
              FROM creator_studio_order_sharing WHERE owner_user_id=? AND commission_id=?
            """, (rs, n) -> new Sharing(rs.getString("link_token"),
                new Visibility(flag(rs.getObject("show_steps"), defaults.showSteps()),
                    flag(rs.getObject("show_due"), defaults.showDue()),
                    flag(rs.getObject("show_queue"), defaults.showQueue())),
                rs.getInt("hidden_from_account") == 1, accounts, rows.get(0).view()), owner, orderId)
            .stream().findFirst().orElse(new Sharing(null, defaults, false, accounts, rows.get(0).view()));
    }

    private Visibility defaultsOf(int owner) {
        return jdbc.query("""
            SELECT show_steps,show_due,show_queue FROM creator_studio_sharing_defaults WHERE owner_user_id=?
            """, (rs, n) -> new Visibility(rs.getInt("show_steps") == 1, rs.getInt("show_due") == 1,
                rs.getInt("show_queue") == 1), owner)
            .stream().findFirst().orElse(new Visibility(true, false, false));
    }

    private void lockOrder(int owner, long orderId) {
        if (jdbc.query("SELECT id FROM creator_studio_commissions WHERE owner_user_id=? AND id=? FOR UPDATE",
                (rs, n) -> rs.getLong("id"), owner, orderId).isEmpty()) throw orderNotFound();
    }

    /** MariaDB returns TINYINT(1) as Boolean or as a number, depending on the driver options. */
    private static boolean flag(Object value, boolean fallback) {
        if (value == null) return fallback;
        return value instanceof Boolean bool ? bool : ((Number) value).intValue() == 1;
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static ResponseStatusException orderNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Pedido não encontrado");
    }

    private static ResponseStatusException accountNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Pedido de acompanhamento não encontrado");
    }
}
