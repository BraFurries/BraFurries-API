package com.Brafurries.API.user;

import static com.Brafurries.API.user.GuildInput.*;
import static com.Brafurries.API.user.dto.AntiSpamDtos.*;

import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Anti-spam configured from the site. The API stores settings and exemptions; Coddy detects
 * spam in memory, deletes the messages, applies a Discord timeout and records incidents.
 */
@Service
public class AntiSpamService {
    static final int MAX_EXEMPTIONS = 50;
    static final int INCIDENTS_SHOWN = 20;
    static final AntiSpamSettings DEFAULTS = new AntiSpamSettings(false, true, 6, 5, true, 3, 60, true, 6, false,
        10, true, List.of(), List.of(), List.of());
    private static final Pattern INVITE_LINK = Pattern.compile(
        "^(?:https?://)?(?:www\\.)?(?:discord\\.gg|discord(?:app)?\\.com/invite)/([A-Za-z0-9-]+)/?$",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern INVITE_CODE = Pattern.compile("[A-Za-z0-9-]{2,32}");

    private final GuildManagementAccessService access;
    private final GuildActorService actors;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public AntiSpamService(GuildManagementAccessService access, GuildActorService actors, JdbcTemplate jdbc,
                           PlatformTransactionManager transactionManager) {
        this.access = access;
        this.actors = actors;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public AntiSpam get(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        return read(Long.parseLong(guildId));
    }

    public AntiSpam update(Authentication auth, String guildId, AntiSpamSettings request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        long guild = Long.parseLong(guildId);
        AntiSpamSettings wanted = validate(request, authorized, guild);
        transactions.executeWithoutResult(status -> {
            jdbc.queryForList("SELECT guild_id FROM community_discord WHERE guild_id = ? FOR UPDATE", guild);
            AntiSpam before = read(guild);
            jdbc.update("""
                INSERT INTO discord_antispam_settings (community_id, guild_id, enabled, flood_enabled, flood_messages,
                  flood_seconds, repeat_enabled, repeat_messages, repeat_seconds, mentions_enabled, mentions_max,
                  invites_enabled, timeout_minutes, escalate, updated_by_user_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE enabled = VALUES(enabled), flood_enabled = VALUES(flood_enabled),
                  flood_messages = VALUES(flood_messages), flood_seconds = VALUES(flood_seconds),
                  repeat_enabled = VALUES(repeat_enabled), repeat_messages = VALUES(repeat_messages),
                  repeat_seconds = VALUES(repeat_seconds), mentions_enabled = VALUES(mentions_enabled),
                  mentions_max = VALUES(mentions_max), invites_enabled = VALUES(invites_enabled),
                  timeout_minutes = VALUES(timeout_minutes), escalate = VALUES(escalate),
                  updated_by_user_id = VALUES(updated_by_user_id), updated_at = UTC_TIMESTAMP(6)
                """, actor.link().getCommunity().getId(), guild, wanted.enabled(), wanted.floodEnabled(),
                wanted.floodMessages(), wanted.floodSeconds(), wanted.repeatEnabled(), wanted.repeatMessages(),
                wanted.repeatSeconds(), wanted.mentionsEnabled(), wanted.mentionsMax(), wanted.invitesEnabled(),
                wanted.timeoutMinutes(), wanted.escalate(), actor.user().getId());
            long settings = jdbc.queryForObject(
                "SELECT id FROM discord_antispam_settings WHERE guild_id = ?", Long.class, guild);
            jdbc.update("DELETE FROM discord_antispam_exemptions WHERE settings_id = ?", settings);
            exempt(settings, "ROLE", wanted.exemptRoleIds());
            exempt(settings, "CHANNEL", wanted.exemptChannelIds());
            exempt(settings, "INVITE", wanted.allowedInvites());
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("guildId", guildId);
            metadata.put("enabled", wanted.enabled());
            metadata.put("changedFields", changed(before.settings(), wanted));
            actors.audit(actor, "ANTISPAM_UPDATED", "DISCORD_ANTISPAM", guildId, metadata);
        });
        return read(guild);
    }

    AntiSpamSettings validate(AntiSpamSettings r, AuthorizedGuild authorized, long guild) {
        if (r == null) throw invalid("Envie a configuração do anti-spam");
        int floodMessages = range(r.floodMessages(), 3, 30, "No flood, use de 3 a 30 mensagens");
        int floodSeconds = range(r.floodSeconds(), 2, 60, "No flood, use de 2 a 60 segundos");
        int repeatMessages = range(r.repeatMessages(), 2, 10, "Na repetição, use de 2 a 10 mensagens iguais");
        int repeatSeconds = range(r.repeatSeconds(), 5, 600, "Na repetição, use de 5 a 600 segundos");
        int mentionsMax = range(r.mentionsMax(), 3, 50, "Nas menções, use de 3 a 50 por mensagem");
        int timeout = range(r.timeoutMinutes(), 1, 40320, "O castigo deve durar de 1 minuto a 28 dias");
        if (r.enabled() && !r.floodEnabled() && !r.repeatEnabled() && !r.mentionsEnabled() && !r.invitesEnabled()) {
            throw invalid("Ligue pelo menos uma detecção para ativar o anti-spam");
        }

        List<String> roles = distinct(r.exemptRoleIds(), "cargos");
        for (String id : roles) {
            if (id.equals(String.valueOf(guild))) throw invalid("O cargo @everyone não pode ser exceção");
            role(authorized, id);
        }
        List<String> channels = distinct(r.exemptChannelIds(), "canais");
        // A category counts too: its channels are skipped.
        Set<String> known = new java.util.HashSet<>();
        Optional.ofNullable(authorized.resources().channels()).orElse(List.of()).forEach(c -> known.add(c.id()));
        Optional.ofNullable(authorized.resources().categories()).orElse(List.of()).forEach(c -> known.add(c.id()));
        for (String id : channels) {
            if (!known.contains(id)) throw invalid("Canal não encontrado no servidor");
        }
        List<String> invites = new ArrayList<>();
        for (String raw : distinct(r.allowedInvites(), "convites")) {
            String code = inviteCode(raw);
            if (!invites.contains(code)) invites.add(code);
        }
        return new AntiSpamSettings(r.enabled(), r.floodEnabled(), floodMessages, floodSeconds, r.repeatEnabled(),
            repeatMessages, repeatSeconds, r.mentionsEnabled(), mentionsMax, r.invitesEnabled(), timeout,
            r.escalate(), roles, channels, invites);
    }

    /** Accepts a pasted link (discord.gg/abc, discord.com/invite/abc) or the bare code. */
    static String inviteCode(String raw) {
        String value = raw == null ? "" : raw.trim();
        Matcher link = INVITE_LINK.matcher(value);
        if (link.matches()) value = link.group(1);
        if (!INVITE_CODE.matcher(value).matches()) {
            throw invalid("Use um convite do Discord, como discord.gg/brafurries");
        }
        return value;
    }

    private static List<String> distinct(List<String> raw, String what) {
        Set<String> values = new LinkedHashSet<>();
        for (String value : raw == null ? List.<String>of() : raw) {
            if (value != null && !value.isBlank()) values.add(value.trim());
        }
        if (values.size() > MAX_EXEMPTIONS) throw invalid("Use até " + MAX_EXEMPTIONS + " " + what + " nas exceções");
        return List.copyOf(values);
    }

    private void exempt(long settings, String kind, List<String> values) {
        for (String value : values) {
            jdbc.update("INSERT INTO discord_antispam_exemptions (settings_id, kind, value) VALUES (?, ?, ?)",
                settings, kind, value);
        }
    }

    AntiSpam read(long guild) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT * FROM discord_antispam_settings WHERE guild_id = ?", guild);
        List<AntiSpamIncident> incidents = jdbc.query("""
            SELECT id, user_id, user_name, kind, channel_id, deleted_count, timeout_minutes, action_error, created_at
            FROM discord_antispam_incidents WHERE guild_id = ? ORDER BY created_at DESC, id DESC LIMIT ?
            """, (rs, i) -> new AntiSpamIncident(rs.getLong("id"), String.valueOf(rs.getLong("user_id")),
                rs.getString("user_name"), AntiSpamKind.valueOf(rs.getString("kind")),
                String.valueOf(rs.getLong("channel_id")), rs.getInt("deleted_count"),
                rs.getObject("timeout_minutes", Integer.class), rs.getString("action_error"),
                utc(rs.getTimestamp("created_at"))), guild, INCIDENTS_SHOWN);
        if (rows.isEmpty()) return new AntiSpam(false, DEFAULTS, incidents, null);
        Map<String, Object> row = rows.get(0);
        long settings = ((Number) row.get("id")).longValue();
        Map<String, List<String>> exemptions = new LinkedHashMap<>();
        jdbc.query("SELECT kind, value FROM discord_antispam_exemptions WHERE settings_id = ? ORDER BY id",
            (org.springframework.jdbc.core.RowCallbackHandler) rs -> exemptions
                .computeIfAbsent(rs.getString("kind"), key -> new ArrayList<>()).add(rs.getString("value")),
            settings);
        AntiSpamSettings stored = new AntiSpamSettings(flag(row, "enabled"), flag(row, "flood_enabled"),
            number(row, "flood_messages"), number(row, "flood_seconds"), flag(row, "repeat_enabled"),
            number(row, "repeat_messages"), number(row, "repeat_seconds"), flag(row, "mentions_enabled"),
            number(row, "mentions_max"), flag(row, "invites_enabled"), number(row, "timeout_minutes"),
            flag(row, "escalate"), exemptions.getOrDefault("ROLE", List.of()),
            exemptions.getOrDefault("CHANNEL", List.of()), exemptions.getOrDefault("INVITE", List.of()));
        Object updated = row.get("updated_at");
        return new AntiSpam(true, stored, incidents, updated instanceof Timestamp ts ? utc(ts)
            : updated instanceof java.time.LocalDateTime local ? local.toInstant(ZoneOffset.UTC) : null);
    }

    private static boolean flag(Map<String, Object> row, String column) {
        Object value = row.get(column);
        if (value instanceof Boolean bool) return bool;
        return value instanceof Number number && number.intValue() != 0;
    }

    private static int number(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).intValue();
    }

    private static Instant utc(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private static List<String> changed(AntiSpamSettings before, AntiSpamSettings after) {
        List<String> fields = new ArrayList<>();
        for (var component : AntiSpamSettings.class.getRecordComponents()) {
            try {
                Object a = component.getAccessor().invoke(before);
                Object b = component.getAccessor().invoke(after);
                if (!java.util.Objects.equals(a, b)) fields.add(component.getName());
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        return fields;
    }
}
