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
 * orders needs an account that the artist confirmed: a link can be forwarded.
 */
@Service
public class CreatorOrderTrackingService {
    private static final int MAX_ORDERS = 200;
    private static final Pattern TOKEN = Pattern.compile("^[0-9a-f]{64}$");
    private static final String MINE = " user_id IN (SELECT id FROM users WHERE id=? OR merged_into_user_id=?) ";

    private record Target(long orderId, int ownerId, String clientName) {}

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
        return stateOf(user, target(token, false));
    }

    /** Asks the artist to confirm. Until then nothing more is shown. */
    @Transactional
    public Follow request(Authentication auth, String token) {
        int user = access.actorId(auth);
        Target target = target(token, true);
        Follow current = stateOf(user, target);
        if (current.state() != FollowState.NONE) return current;
        jdbc.update("""
            INSERT INTO creator_studio_client_accounts(owner_user_id,client_name,user_id,status,requested_at)
            VALUES (?,?,?,'PENDING',UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE id=id
            """, target.ownerId(), target.clientName(), user);
        return stateOf(user, target);
    }

    @Transactional(readOnly = true)
    public FollowedOrders mine(Authentication auth) {
        int user = access.actorId(auth);
        List<FollowedArtist> artists = jdbc.query("""
            SELECT a.id,a.status,COALESCE(NULLIF(TRIM(u.display_name),''),u.username) AS artist_name
              FROM creator_studio_client_accounts a JOIN users u ON u.id=a.owner_user_id
             WHERE a.""" + MINE.stripLeading() + "ORDER BY artist_name,a.id",
            (rs, n) -> new FollowedArtist(rs.getLong("id"), rs.getString("artist_name"),
                AccountStatus.valueOf(rs.getString("status"))), user, user);
        List<FollowedOrder> orders = CreatorStudioOrderViews.followedBy(jdbc, user, MAX_ORDERS).stream()
            .map(row -> new FollowedOrder(row.id(), row.followId(), row.view())).toList();
        return new FollowedOrders(artists, orders);
    }

    /** The client leaves, or gives up on asking. The artist's records do not change. */
    @Transactional
    public void leave(Authentication auth, long followId) {
        int user = access.actorId(auth);
        if (jdbc.update("DELETE FROM creator_studio_client_accounts WHERE id=? AND" + MINE, followId, user, user) != 1)
            throw notFound();
    }

    private Follow stateOf(int user, Target target) {
        if (target.ownerId() == user) return new Follow(FollowState.OWN_ORDER);
        List<String> states = jdbc.query("SELECT status FROM creator_studio_client_accounts"
            + " WHERE owner_user_id=? AND client_name=? AND" + MINE + "ORDER BY CASE status WHEN 'LINKED' THEN 0 ELSE 1 END",
            (rs, n) -> rs.getString("status"), target.ownerId(), target.clientName(), user, user);
        return new Follow(states.isEmpty() ? FollowState.NONE : FollowState.valueOf(states.get(0)));
    }

    private Target target(String token, boolean lock) {
        List<Target> found = jdbc.query("""
            SELECT c.id,c.owner_user_id,c.client_name FROM creator_studio_commissions c
              JOIN creator_studio_order_sharing s ON s.commission_id=c.id AND s.owner_user_id=c.owner_user_id
             WHERE s.link_token=? AND
            """ + CreatorStudioOrderViews.ARTIST_IS_ACTIVE + (lock ? " FOR UPDATE" : ""),
            (rs, n) -> new Target(rs.getLong("id"), rs.getInt("owner_user_id"), rs.getString("client_name")),
            checked(token));
        if (found.isEmpty()) throw notFound();
        return found.get(0);
    }

    private static String checked(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) throw notFound();
        return token;
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Acompanhamento não disponível");
    }
}
