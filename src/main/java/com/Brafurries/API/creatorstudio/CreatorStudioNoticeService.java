package com.Brafurries.API.creatorstudio;

import static com.Brafurries.API.creatorstudio.CreatorStudioPublicDtos.*;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Status;
import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.GuildNoticeSender;
import com.Brafurries.API.user.GuildOperationException;
import com.Brafurries.API.user.GuildWebhookService;
import com.Brafurries.API.user.dto.GuildWebhookDtos.CreateWebhookRequest;
import com.Brafurries.API.user.dto.GuildWebhookDtos.Embed;
import com.Brafurries.API.user.dto.GuildWebhookDtos.Webhook;
import com.Brafurries.API.user.dto.GuildWebhookDtos.WebhookMessageRequest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Progress notices in the artist's own Discord channel. Coddy creates the webhook
 * and re-checks the artist's live permissions on every send. A notice is claimed
 * before Discord is called: a doubtful outcome is never repeated.
 */
@Service
public class CreatorStudioNoticeService {
    private static final Logger LOGGER = LoggerFactory.getLogger(CreatorStudioNoticeService.class);
    private static final String LABEL = "Avisos do Creators";
    private static final int BATCH = 50;

    private record Channel(long guildId, String guildName, long channelId, String channelName, long webhookId,
                           NoticeSettings settings, String errorCode) {}
    private record Due(long orderId, int ownerId, String dueAt, boolean stale, Status before, Set<Long> doneBefore,
                       long guildId, long webhookId, String displayName, CreatorStudioNoticeText.Options options,
                       String title, String kind, PublicMode mode, Status status) {}

    private final CreatorStudioAccessService access;
    private final JdbcTemplate jdbc;
    private final GuildWebhookService webhooks;
    private final GuildNoticeSender sender;
    private final String siteUrl;

    public CreatorStudioNoticeService(CreatorStudioAccessService access, JdbcTemplate jdbc, GuildWebhookService webhooks,
                                      GuildNoticeSender sender,
                                      @Value("${app.frontend-url:https://brafurries.com.br}") String siteUrl) {
        this.access = access;
        this.jdbc = jdbc;
        this.webhooks = webhooks;
        this.sender = sender;
        this.siteUrl = siteUrl.replaceAll("/+$", "");
    }

    public NoticeState state(Authentication auth) {
        return state(access.requirePro(auth));
    }

    /** A new channel or photo needs a new webhook; the old one is removed only after the new one works. */
    public NoticeState save(Authentication auth, SaveNotices input) {
        int owner = access.requirePro(auth);
        if (input == null || !snowflake(input.guildId()) || !snowflake(input.channelId())
            || input.guildName() == null || input.guildName().isBlank()) throw invalid("Escolha o servidor e o canal");
        String name = input.name() == null ? "" : input.name().trim();
        if (name.isEmpty() || name.length() > 80) throw invalid("Dê um nome de até 80 caracteres");
        if (!"pt".equals(input.language()) && !"en".equals(input.language())) throw invalid("Escolha o idioma");
        if (input.enabled() && !input.onStarted() && !input.onStep() && !input.onFinished())
            throw invalid("Escolha ao menos um momento para avisar");
        Channel old = channel(owner);
        long guild = Long.parseLong(input.guildId());
        boolean newWebhook = old == null || old.guildId() != guild || old.channelId() != Long.parseLong(input.channelId())
            || input.avatar() != null || old.errorCode() != null;
        long webhookId;
        String channelName;
        if (newWebhook) {
            Webhook created = webhooks.create(auth, input.guildId(), new CreateWebhookRequest(input.channelId(), name, input.avatar()));
            webhookId = Long.parseLong(created.id());
            channelName = created.channelName();
        } else {
            webhookId = old.webhookId();
            channelName = old.channelName();
        }
        String guildName = input.guildName().trim();
        jdbc.update("""
            INSERT INTO creator_studio_discord_notices
                (owner_user_id,enabled,guild_id,guild_name,channel_id,channel_name,webhook_id,display_name,language,
                 notify_started,notify_step,notify_finished,last_error_code,updated_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,NULL,UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE enabled=VALUES(enabled),guild_id=VALUES(guild_id),guild_name=VALUES(guild_name),
                channel_id=VALUES(channel_id),channel_name=VALUES(channel_name),webhook_id=VALUES(webhook_id),
                display_name=VALUES(display_name),language=VALUES(language),notify_started=VALUES(notify_started),
                notify_step=VALUES(notify_step),notify_finished=VALUES(notify_finished),last_error_code=NULL,
                updated_at=UTC_TIMESTAMP(6)
            """, owner, input.enabled(), guild, guildName.substring(0, Math.min(100, guildName.length())),
            Long.parseLong(input.channelId()), channelName, webhookId, name, input.language(),
            input.onStarted(), input.onStep(), input.onFinished());
        if (!input.enabled()) dropPending(owner);
        if (newWebhook && old != null) removeWebhook(auth, old);
        return state(owner);
    }

    public void disconnect(Authentication auth) {
        int owner = access.requirePro(auth);
        Channel old = channel(owner);
        if (old == null) return;
        jdbc.update("DELETE FROM creator_studio_discord_notices WHERE owner_user_id=?", owner);
        dropPending(owner);
        removeWebhook(auth, old);
    }

    /** One round. Orders whose change was undone, hidden or is too old leave without a notice. */
    public void dispatchDue() {
        jdbc.update("""
            DELETE p FROM creator_studio_pending_notices p
              LEFT JOIN creator_studio_discord_notices n ON n.owner_user_id=p.owner_user_id AND n.enabled=1
             WHERE n.owner_user_id IS NULL
            """);
        Map<Integer, Optional<GuildActor>> actors = new HashMap<>();
        for (Due due : due()) {
            Embed embed = due.stale() ? null : CreatorStudioNoticeText.compose(due.before(), due.doneBefore(),
                new CreatorStudioNoticeText.Order(due.title(), due.kind(), due.mode(), due.status(), steps(due.orderId())),
                due.options());
            if (embed == null) {
                claim(due);
                continue;
            }
            if (!actors.containsKey(due.ownerId())) {
                try {
                    actors.put(due.ownerId(), Optional.of(sender.ready(due.ownerId(), due.guildId())));
                } catch (GuildOperationException ex) {
                    if (!ex.rejected()) return; // Coddy is away: everything stays due for the next round.
                    stop(due.ownerId(), ex.code());
                    actors.put(due.ownerId(), Optional.empty());
                }
            }
            Optional<GuildActor> actor = actors.get(due.ownerId());
            // An order changed again since it was read is not claimed, and is compared later.
            if (actor.isEmpty() || !claim(due)) continue;
            try {
                sender.send(actor.get(), due.webhookId(), LABEL,
                    new WebhookMessageRequest(null, due.displayName(), null, false, List.of(embed)));
            } catch (GuildOperationException ex) {
                if (ex.rejected() && !"discord_rate_limited".equals(ex.code())) {
                    stop(due.ownerId(), ex.code());
                    actors.put(due.ownerId(), Optional.empty());
                }
            } catch (RuntimeException ex) {
                LOGGER.error("Creators notice for artist {} could not be sent", due.ownerId(), ex);
            }
        }
    }

    private List<Due> due() {
        return jdbc.query("""
            SELECT p.commission_id,p.owner_user_id,CAST(p.due_at AS CHAR) AS due_at,p.before_status,p.before_done,
                   p.due_at<UTC_TIMESTAMP(6)-INTERVAL 1 DAY AS stale,
                   n.guild_id,n.webhook_id,n.display_name,n.language,n.notify_started,n.notify_step,n.notify_finished,
                   COALESCE(NULLIF(TRIM(u.display_name),''),u.username) AS artist_name,
                   c.title,c.status,t.name AS kind,COALESCE(s.public_mode,'NAME') AS public_mode,k.handle
              FROM creator_studio_pending_notices p
              JOIN creator_studio_discord_notices n ON n.owner_user_id=p.owner_user_id AND n.enabled=1
              JOIN creator_studio_commissions c ON c.id=p.commission_id AND c.owner_user_id=p.owner_user_id
              JOIN users u ON u.id=p.owner_user_id
              LEFT JOIN creator_studio_order_sharing s ON s.commission_id=c.id AND s.owner_user_id=c.owner_user_id
              LEFT JOIN creator_studio_art_types t ON t.id=c.art_type_id AND t.owner_user_id=c.owner_user_id
              LEFT JOIN creator_studio_public_queues k ON k.owner_user_id=p.owner_user_id AND k.enabled=1
             WHERE p.due_at<=UTC_TIMESTAMP(6) AND
            """ + CreatorStudioOrderViews.ARTIST_IS_ACTIVE + " ORDER BY p.due_at,p.commission_id LIMIT " + BATCH,
            (rs, n) -> new Due(rs.getLong("commission_id"), rs.getInt("owner_user_id"), rs.getString("due_at"),
                rs.getInt("stale") == 1, Status.valueOf(rs.getString("before_status")), ids(rs.getString("before_done")),
                rs.getLong("guild_id"), rs.getLong("webhook_id"), rs.getString("display_name"),
                new CreatorStudioNoticeText.Options(rs.getString("artist_name"), "en".equals(rs.getString("language")),
                    rs.getInt("notify_started") == 1, rs.getInt("notify_step") == 1, rs.getInt("notify_finished") == 1,
                    rs.getString("handle") == null ? null : siteUrl + "/fila/" + rs.getString("handle")),
                rs.getString("title"), rs.getString("kind"), PublicMode.valueOf(rs.getString("public_mode")),
                Status.valueOf(rs.getString("status"))));
    }

    private List<CreatorStudioNoticeText.Step> steps(long orderId) {
        return jdbc.query("""
            SELECT x.id,x.name,x.status,x.id=(SELECT y.id FROM creator_studio_commission_steps y
                    WHERE y.commission_id=x.commission_id AND y.status<>'DONE'
                    ORDER BY CASE y.status WHEN 'IN_PROGRESS' THEN 0 WHEN 'WAITING_APPROVAL' THEN 1 ELSE 2 END,y.position,y.id
                    LIMIT 1) AS is_current
              FROM creator_studio_commission_steps x WHERE x.commission_id=? ORDER BY x.position,x.id
            """, (rs, n) -> new CreatorStudioNoticeText.Step(rs.getLong("id"), rs.getString("name"),
                "DONE".equals(rs.getString("status")), rs.getInt("is_current") == 1), orderId);
    }

    private boolean claim(Due due) {
        return jdbc.update("DELETE FROM creator_studio_pending_notices WHERE commission_id=? AND due_at=?",
            due.orderId(), due.dueAt()) == 1;
    }

    private void stop(int owner, String code) {
        LOGGER.warn("Creators notices of artist {} stopped: {}", owner, code);
        jdbc.update("""
            UPDATE creator_studio_discord_notices SET enabled=0,last_error_code=?,updated_at=UTC_TIMESTAMP(6) WHERE owner_user_id=?
            """, code, owner);
        dropPending(owner);
    }

    private void dropPending(int owner) {
        jdbc.update("DELETE FROM creator_studio_pending_notices WHERE owner_user_id=?", owner);
    }

    private void removeWebhook(Authentication auth, Channel old) {
        try {
            webhooks.delete(auth, String.valueOf(old.guildId()), String.valueOf(old.webhookId()));
        } catch (RuntimeException ex) {
            // Already gone, or the artist left that server. Nothing uses it any more.
            LOGGER.info("Previous Creators webhook could not be removed");
        }
    }

    private NoticeState state(int owner) {
        Channel channel = channel(owner);
        return new NoticeState(channel == null ? null : channel.settings());
    }

    private Channel channel(int owner) {
        return jdbc.query("SELECT * FROM creator_studio_discord_notices WHERE owner_user_id=?", (rs, n) -> {
            String code = rs.getString("last_error_code");
            return new Channel(rs.getLong("guild_id"), rs.getString("guild_name"), rs.getLong("channel_id"),
                rs.getString("channel_name"), rs.getLong("webhook_id"),
                new NoticeSettings(rs.getInt("enabled") == 1, rs.getString("guild_id"), rs.getString("guild_name"),
                    rs.getString("channel_id"), rs.getString("channel_name"), rs.getString("display_name"),
                    rs.getString("language"), rs.getInt("notify_started") == 1, rs.getInt("notify_step") == 1,
                    rs.getInt("notify_finished") == 1, problem(code)), code);
        }, owner).stream().findFirst().orElse(null);
    }

    private static String problem(String code) {
        if (code == null) return null;
        return switch (code) {
            case "owner_unavailable" -> "Sua conta não tem mais um Discord vinculado";
            case "guild_unlinked", "guild_not_found" -> "O Coddy não está mais nesse servidor";
            case "guild_access_denied" -> "Você não administra mais esse servidor";
            default -> GuildNoticeSender.describe(code);
        };
    }

    private static Set<Long> ids(String joined) {
        return joined.isEmpty() ? Set.of() : Arrays.stream(joined.split(",")).map(Long::valueOf).collect(Collectors.toSet());
    }

    private static boolean snowflake(String value) {
        return value != null && value.matches("[1-9]\\d{0,18}");
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
