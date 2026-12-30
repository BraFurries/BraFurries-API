package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioTrackingDtos.*;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The client's side. A link opens one order for whoever has it. Seeing the other
 * orders takes the artist's single-use code: a link can be forwarded.
 */
@Service
public class CreatorOrderTrackingService {
    private static final int MAX_ORDERS = 200;
    private static final Pattern TOKEN = Pattern.compile("^[0-9a-f]{64}$");
    private static final String MINE = " user_id IN (SELECT id FROM users WHERE id=? OR merged_into_user_id=?) ";

    private record Target(int ownerId, String clientName) {}

    private final CreatorStudioAccessService access;
    private final JdbcTemplate jdbc;

    public CreatorOrderTrackingService(CreatorStudioAccessService access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    /** Public. Unknown, cancelled and paused links answer exactly the same. */
    @Transactional(readOnly = true)
    public OrderView byLink(String token) {
        var rows = CreatorStudioOrderViews.where(jdbc,
            "s.link_token=? AND " + CreatorStudioOrderViews.ARTIST_IS_ACTIVE, checked(token));
        if (rows.isEmpty()) throw notFound();
        return rows.get(0).view();
    }

    @Transactional(readOnly = true)
    public Follow follow(Authentication auth, String token) {
        int user = access.actorId(auth);
        return stateOf(user, target(token));
    }

    /** Links the account at once and uses up the code. Wrong and used codes answer the same. */
    @Transactional
    public Redeemed redeem(Authentication auth, String typed) {
        int user = access.actorId(auth);
        String code = CreatorStudioClientCodes.normalize(typed);
        if (code == null) throw badCode();
        List<Target> found = jdbc.query("SELECT owner_user_id,client_name FROM creator_studio_client_codes WHERE code=?",
            (rs, n) -> new Target(rs.getInt("owner_user_id"), rs.getString("client_name")), code);
        if (found.isEmpty()) throw badCode();
        Target target = found.get(0);
        if (target.ownerId() == user) throw new ResponseStatusException(HttpStatus.CONFLICT,
            "Este código é para o seu cliente usar na conta dele.");
        // Orders first, like a rename does. Then only one person can delete the code.
        boolean active = !jdbc.query("SELECT c.id FROM creator_studio_commissions c WHERE c.owner_user_id=? AND c.client_name=? AND "
            + CreatorStudioOrderViews.ARTIST_IS_ACTIVE + " FOR UPDATE",
            (rs, n) -> rs.getLong("id"), target.ownerId(), target.clientName()).isEmpty();
        if (!active || jdbc.update("DELETE FROM creator_studio_client_codes WHERE code=? AND owner_user_id=? AND client_name=?",
                code, target.ownerId(), target.clientName()) != 1) throw badCode();
        // The same person may have an old unanswered request. Another person's row is left as it is.
        jdbc.update("""
            INSERT INTO creator_studio_client_accounts(owner_user_id,client_name,user_id,status,requested_at,linked_at)
            VALUES (?,?,?,'LINKED',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE linked_at=IF(user_id=VALUES(user_id),UTC_TIMESTAMP(6),linked_at),
                status=IF(user_id=VALUES(user_id),'LINKED',status)
            """, target.ownerId(), target.clientName(), user);
        if (stateOf(user, target).state() != FollowState.LINKED) throw badCode();
        return new Redeemed(jdbc.queryForObject(
            "SELECT COALESCE(NULLIF(TRIM(display_name),''),username) FROM users WHERE id=?", String.class, target.ownerId()));
    }

    @Transactional(readOnly = true)
    public FollowedOrders mine(Authentication auth) {
        int user = access.actorId(auth);
        List<FollowedArtist> artists = jdbc.query("""
            SELECT a.id,COALESCE(NULLIF(TRIM(u.display_name),''),u.username) AS artist_name
              FROM creator_studio_client_accounts a JOIN users u ON u.id=a.owner_user_id
             WHERE a.status='LINKED' AND a.""" + MINE.stripLeading() + "ORDER BY artist_name,a.id",
            (rs, n) -> new FollowedArtist(rs.getLong("id"), rs.getString("artist_name")), user, user);
        List<FollowedOrder> orders = CreatorStudioOrderViews.followedBy(jdbc, user, MAX_ORDERS).stream()
            .map(row -> new FollowedOrder(row.id(), row.followId(), row.view())).toList();
        return new FollowedOrders(artists, orders);
    }

    /** The client leaves. The artist's records do not change. */
    @Transactional
    public void leave(Authentication auth, long followId) {
        int user = access.actorId(auth);
        if (jdbc.update("DELETE FROM creator_studio_client_accounts WHERE id=? AND" + MINE, followId, user, user) != 1)
            throw notFound();
    }

    private Follow stateOf(int user, Target target) {
        if (target.ownerId() == user) return new Follow(FollowState.OWN_ORDER);
        List<Long> linked = jdbc.query("SELECT id FROM creator_studio_client_accounts"
            + " WHERE owner_user_id=? AND client_name=? AND" + MINE + "AND status='LINKED'",
            (rs, n) -> rs.getLong("id"), target.ownerId(), target.clientName(), user, user);
        return new Follow(linked.isEmpty() ? FollowState.NONE : FollowState.LINKED);
    }

    private Target target(String token) {
        List<Target> found = jdbc.query("""
            SELECT c.owner_user_id,c.client_name FROM creator_studio_commissions c
              JOIN creator_studio_order_sharing s ON s.commission_id=c.id AND s.owner_user_id=c.owner_user_id
             WHERE s.link_token=? AND
            """ + CreatorStudioOrderViews.ARTIST_IS_ACTIVE,
            (rs, n) -> new Target(rs.getInt("owner_user_id"), rs.getString("client_name")),
            checked(token));
        if (found.isEmpty()) throw notFound();
        return found.get(0);
    }

    private static String checked(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) throw notFound();
        return token;
    }

    private static ResponseStatusException badCode() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Código inválido ou já usado");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Acompanhamento não disponível");
    }
}
