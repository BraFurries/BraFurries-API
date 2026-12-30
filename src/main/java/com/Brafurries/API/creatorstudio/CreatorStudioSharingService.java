package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioTrackingDtos.*;

import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** The artist's control over what clients see and who they are. */
@Service
public class CreatorStudioSharingService {
    private static final SecureRandom RANDOM = new SecureRandom();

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

    /** The link and the client's code. Keeps what already exists: the client may have it saved. */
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
        CreatorStudioClientCodes.ensure(jdbc, owner, orderId);
        return sharing(owner, orderId);
    }

    /** The address stops working for good, and so does the unused code sent with it. */
    @Transactional
    public Sharing cancelLink(Authentication auth, long orderId) {
        int owner = access.requirePro(auth);
        lockOrder(owner, orderId);
        jdbc.update("""
            UPDATE creator_studio_order_sharing SET link_token=NULL,link_created_at=NULL,updated_at=UTC_TIMESTAMP(6)
             WHERE commission_id=? AND owner_user_id=?
            """, orderId, owner);
        CreatorStudioClientCodes.drop(jdbc, owner, orderId);
        return sharing(owner, orderId);
    }

    /** Replaces an unused code, when it went to the wrong person. */
    @Transactional
    public Sharing newCode(Authentication auth, long orderId) {
        int owner = access.requirePro(auth);
        lockOrder(owner, orderId);
        CreatorStudioClientCodes.drop(jdbc, owner, orderId);
        CreatorStudioClientCodes.ensure(jdbc, owner, orderId);
        return sharing(owner, orderId);
    }

    /** Unlinks an account. Its code was used up, so it takes a new one to come back. */
    @Transactional
    public void remove(Authentication auth, long accountId) {
        int owner = access.requirePro(auth);
        if (jdbc.update("DELETE FROM creator_studio_client_accounts WHERE owner_user_id=? AND id=?",
                owner, accountId) != 1) throw accountNotFound();
    }

    private Sharing sharing(int owner, long orderId) {
        var rows = CreatorStudioOrderViews.where(jdbc, "c.owner_user_id=? AND c.id=?", owner, orderId);
        if (rows.isEmpty()) throw orderNotFound();
        ClientAccount account = jdbc.query("""
            SELECT a.id,u.username,COALESCE(NULLIF(TRIM(u.display_name),''),u.username) AS account_name
              FROM creator_studio_client_accounts a JOIN users u ON u.id=a.user_id
              JOIN creator_studio_commissions c ON c.owner_user_id=a.owner_user_id AND c.client_name=a.linked_client_name
             WHERE c.owner_user_id=? AND c.id=?
            """, (rs, n) -> new ClientAccount(rs.getLong("id"), rs.getString("account_name"), rs.getString("username")),
            owner, orderId).stream().findFirst().orElse(null);
        String code = CreatorStudioClientCodes.find(jdbc, owner, orderId);
        boolean shown = !jdbc.query("""
            SELECT 1 FROM creator_studio_public_queues WHERE owner_user_id=? AND enabled=1
            UNION ALL SELECT 1 FROM creator_studio_discord_notices WHERE owner_user_id=? AND enabled=1
            """, (rs, n) -> 1, owner, owner).isEmpty();
        Visibility defaults = defaultsOf(owner);
        return jdbc.query("""
            SELECT link_token,hidden_from_account,public_mode,show_steps,show_due,show_queue
              FROM creator_studio_order_sharing WHERE owner_user_id=? AND commission_id=?
            """, (rs, n) -> new Sharing(rs.getString("link_token"), code,
                new Visibility(flag(rs.getObject("show_steps"), defaults.showSteps()),
                    flag(rs.getObject("show_due"), defaults.showDue()),
                    flag(rs.getObject("show_queue"), defaults.showQueue())),
                rs.getInt("hidden_from_account") == 1, account, rows.get(0).view(),
                CreatorStudioPublicDtos.PublicMode.valueOf(rs.getString("public_mode")), shown), owner, orderId)
            .stream().findFirst().orElse(new Sharing(null, code, defaults, false, account, rows.get(0).view(),
                CreatorStudioPublicDtos.PublicMode.NAME, shown));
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
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Vínculo não encontrado");
    }
}
