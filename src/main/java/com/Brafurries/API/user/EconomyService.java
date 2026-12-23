package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.EconomyDtos.*;

import com.Brafurries.API.auth.common.AccountActor;
import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.entity.community.CommunityDiscord;
import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.repository.community.CommunityAuditLogRepository;
import com.Brafurries.API.repository.community.CommunityDiscordRepository;
import com.Brafurries.API.repository.user.UserRepository;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.dto.GuildManagementDtos.GuildRole;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Coddy economy managed from the site. The API is the control plane: it
 * validates and writes config_economy, community_store and user_economy; Coddy
 * reads them at runtime (no reconciliation call is needed). Authorization is the
 * same as every Coddy screen: the caller must manage the guild on Discord.
 *
 * Settings are per guild; the store belongs to the Community that owns the
 * guild; balances are per guild and platform user.
 */
@Service
public class EconomyService {

    static final String DEFAULT_CURRENCY_NAME = "moedas";
    static final String DEFAULT_CURRENCY_SYMBOL = "🪙";
    static final int DEFAULT_COOLDOWN_SECONDS = 60;
    static final int MAX_STORE_ITEMS = 200;
    static final long MIN_SERVICE_SECONDS = 60;
    static final long MAX_SERVICE_SECONDS = 365L * 24 * 3600;
    static final int MAX_BALANCE = 2_000_000_000;
    static final int PAGE_SIZE = 25;

    private final GuildManagementAccessService access;
    private final CommunityDiscordRepository discordLinks;
    private final CommunityAuditLogRepository auditLogs;
    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;

    public EconomyService(
        GuildManagementAccessService access,
        CommunityDiscordRepository discordLinks,
        CommunityAuditLogRepository auditLogs,
        UserRepository users,
        JdbcTemplate jdbc,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager
    ) {
        this.access = access;
        this.discordLinks = discordLinks;
        this.auditLogs = auditLogs;
        this.users = users;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    // ---------------------------------------------------------------- settings

    public EconomyConfig getConfig(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        return readConfig(parseGuildId(guildId));
    }

    public EconomyConfig updateConfig(Authentication auth, String guildId, EconomyConfigUpdateRequest request) {
        access.authorize(auth, guildId);
        long guild = parseGuildId(guildId);
        EconomyConfig validated = validateConfig(request);
        CommunityDiscord link = linkedDiscord(guild);
        User actor = actor(auth);
        return transactions.execute(status -> {
            EconomyConfig current = readConfig(guild);
            EconomyConfig next = validated.dailyReward() != null ? validated
                : withDailyReward(validated, current.dailyReward());
            List<String> changed = changedConfigFields(current, next);
            if (changed.isEmpty()) {
                return current;
            }
            jdbc.update("""
                INSERT INTO config_economy
                  (server_guild_id, currency_name, currency_prefix, birthday_points, transfer_tax,
                   bet_odds_3x, bet_odds_2x, bet_odds_1x, message_points, daily_max_points,
                   message_cooldown_seconds, economy_enabled,
                   daily_reward_coins, daily_streak_bonus, daily_streak_max_days)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                  currency_name=VALUES(currency_name), currency_prefix=VALUES(currency_prefix),
                  birthday_points=VALUES(birthday_points), transfer_tax=VALUES(transfer_tax),
                  bet_odds_3x=VALUES(bet_odds_3x), bet_odds_2x=VALUES(bet_odds_2x),
                  bet_odds_1x=VALUES(bet_odds_1x), message_points=VALUES(message_points),
                  daily_max_points=VALUES(daily_max_points),
                  message_cooldown_seconds=VALUES(message_cooldown_seconds),
                  economy_enabled=VALUES(economy_enabled),
                  daily_reward_coins=VALUES(daily_reward_coins), daily_streak_bonus=VALUES(daily_streak_bonus),
                  daily_streak_max_days=VALUES(daily_streak_max_days)
                """,
                guild, next.currencyName(), next.currencySymbol(), next.birthdayCoins(), next.transferTaxPercent(),
                next.betOdds().triple(), next.betOdds().doubled(), next.betOdds().single(),
                next.messageRewards().coinsPerMessage(), next.messageRewards().dailyCap(),
                next.messageRewards().cooldownSeconds(), next.enabled(),
                next.dailyReward().coins(), next.dailyReward().streakBonus(), next.dailyReward().streakMaxDays());
            audit(link, actor, "ECONOMY_CONFIG_UPDATED", "DISCORD_GUILD", String.valueOf(guild),
                Map.of("guildId", String.valueOf(guild), "changedFields", changed));
            return readConfig(guild);
        });
    }

    EconomyConfig readConfig(long guild) {
        List<EconomyConfig> rows = jdbc.query("""
            SELECT economy_enabled, currency_name, currency_prefix, birthday_points, transfer_tax,
                   bet_odds_3x, bet_odds_2x, bet_odds_1x, message_points, daily_max_points,
                   message_cooldown_seconds, daily_reward_coins, daily_streak_bonus, daily_streak_max_days
            FROM config_economy WHERE server_guild_id = ?
            """, (rs, i) -> new EconomyConfig(
                rs.getBoolean("economy_enabled"),
                blankTo(rs.getString("currency_name"), DEFAULT_CURRENCY_NAME),
                rs.getString("currency_prefix") == null ? DEFAULT_CURRENCY_SYMBOL : rs.getString("currency_prefix").trim(),
                nonNegative(rs.getObject("birthday_points", Integer.class), 0),
                clamp(rs.getObject("transfer_tax", Double.class), 0, 50, 0),
                new BetOdds(
                    clamp(rs.getObject("bet_odds_3x", Double.class), 0, 100, 5),
                    clamp(rs.getObject("bet_odds_2x", Double.class), 0, 100, 15),
                    clamp(rs.getObject("bet_odds_1x", Double.class), 0, 100, 30)),
                new MessageRewards(
                    nonNegative(rs.getObject("message_points", Integer.class), 0),
                    nonNegative(rs.getObject("daily_max_points", Integer.class), 0),
                    nonNegative(rs.getObject("message_cooldown_seconds", Integer.class), DEFAULT_COOLDOWN_SECONDS)),
                new DailyReward(
                    nonNegative(rs.getObject("daily_reward_coins", Integer.class), 0),
                    nonNegative(rs.getObject("daily_streak_bonus", Integer.class), 0),
                    Math.max(1, nonNegative(rs.getObject("daily_streak_max_days", Integer.class), 7)))),
            guild);
        return rows.isEmpty() ? defaultConfig() : rows.get(0);
    }

    static EconomyConfig defaultConfig() {
        return new EconomyConfig(true, DEFAULT_CURRENCY_NAME, DEFAULT_CURRENCY_SYMBOL, 0, 0,
            new BetOdds(5.0, 15.0, 30.0), new MessageRewards(0, 0, DEFAULT_COOLDOWN_SECONDS), new DailyReward(0, 0, 7));
    }

    static EconomyConfig validateConfig(EconomyConfigUpdateRequest r) {
        String name = r.currencyName() == null ? "" : r.currencyName().trim();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 16) {
            throw invalid("O nome da moeda deve ter de 1 a 16 caracteres");
        }
        String symbol = r.currencySymbol() == null ? "" : r.currencySymbol().trim();
        if (symbol.codePointCount(0, symbol.length()) > 8) {
            throw invalid("O símbolo da moeda deve ter no máximo 8 caracteres");
        }
        requireRange(r.birthdayCoins(), 0, 1_000_000, "As moedas de aniversário devem ficar entre 0 e 1.000.000");
        double tax = round2(r.transferTaxPercent());
        if (tax < 0 || tax > 50) {
            throw invalid("A taxa de transferência deve ficar entre 0% e 50%");
        }
        BetOdds odds = new BetOdds(round2(r.betOdds().triple()), round2(r.betOdds().doubled()), round2(r.betOdds().single()));
        for (double chance : List.of(odds.triple(), odds.doubled(), odds.single())) {
            if (chance < 0 || chance > 100) {
                throw invalid("Cada chance da roleta deve ficar entre 0% e 100%");
            }
        }
        if (odds.triple() + odds.doubled() + odds.single() > 100.0001) {
            throw invalid("A soma das chances da roleta não pode passar de 100%");
        }
        MessageRewards messages = r.messageRewards();
        requireRange(messages.coinsPerMessage(), 0, 1_000, "As moedas por mensagem devem ficar entre 0 e 1.000");
        requireRange(messages.cooldownSeconds(), 0, 3_600, "O intervalo entre mensagens deve ficar entre 0 e 3.600 segundos");
        if (messages.coinsPerMessage() > 0) {
            requireRange(messages.dailyCap(), messages.coinsPerMessage(), 1_000_000,
                "O limite diário deve ser de pelo menos uma mensagem e no máximo 1.000.000");
        } else {
            requireRange(messages.dailyCap(), 0, 1_000_000, "O limite diário deve ficar entre 0 e 1.000.000");
        }
        DailyReward daily = r.dailyReward();
        if (daily != null) {
            requireRange(daily.coins(), 0, 1_000_000, "A recompensa diária deve ficar entre 0 e 1.000.000");
            requireRange(daily.streakBonus(), 0, 100_000, "O bônus por dia seguido deve ficar entre 0 e 100.000");
            requireRange(daily.streakMaxDays(), 1, 365, "A sequência máxima deve ficar entre 1 e 365 dias");
        }
        return new EconomyConfig(r.enabled(), name, symbol, r.birthdayCoins(), tax, odds,
            new MessageRewards(messages.coinsPerMessage(), messages.dailyCap(), messages.cooldownSeconds()),
            daily == null ? null : new DailyReward(daily.coins(), daily.streakBonus(), daily.streakMaxDays()));
    }

    private static EconomyConfig withDailyReward(EconomyConfig c, DailyReward daily) {
        return new EconomyConfig(c.enabled(), c.currencyName(), c.currencySymbol(), c.birthdayCoins(),
            c.transferTaxPercent(), c.betOdds(), c.messageRewards(), daily);
    }

    static List<String> changedConfigFields(EconomyConfig a, EconomyConfig b) {
        List<String> changed = new ArrayList<>();
        if (a.enabled() != b.enabled()) changed.add("enabled");
        if (!a.currencyName().equals(b.currencyName()) || !a.currencySymbol().equals(b.currencySymbol())) changed.add("currency");
        if (a.birthdayCoins() != b.birthdayCoins()) changed.add("birthdayCoins");
        if (Double.compare(a.transferTaxPercent(), b.transferTaxPercent()) != 0) changed.add("transferTax");
        if (!a.betOdds().equals(b.betOdds())) changed.add("betOdds");
        if (!a.messageRewards().equals(b.messageRewards())) changed.add("messageRewards");
        if (!java.util.Objects.equals(a.dailyReward(), b.dailyReward())) changed.add("dailyReward");
        return changed;
    }

    // ------------------------------------------------------------------- store

    public StoreItemsResponse listStore(Authentication auth, String guildId, boolean includeArchived) {
        access.authorize(auth, guildId);
        int community = linkedDiscord(parseGuildId(guildId)).getCommunity().getId();
        return new StoreItemsResponse(readItems(community, includeArchived, null));
    }

    public StoreItem createItem(Authentication auth, String guildId, StoreItemRequest request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        long guild = parseGuildId(guildId);
        CommunityDiscord link = linkedDiscord(guild);
        int community = link.getCommunity().getId();
        ValidItem item = validateItem(request, authorized, guild, null);
        User actor = actor(auth);
        return transactions.execute(status -> {
            Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM community_store WHERE community_id = ? AND archived_at IS NULL",
                Integer.class, community);
            if (count != null && count >= MAX_STORE_ITEMS) {
                throw invalid("A loja já tem o máximo de " + MAX_STORE_ITEMS + " itens");
            }
            jdbc.update("""
                INSERT INTO community_store
                  (community_id, owner_user_id, item_name, item_price, item_image_url, item_description,
                   quantity_available, quantity_total, allow_multiple, is_service, duration,
                   service_type, service_guild_id, service_role_id, active,
                   required_min_level, required_role_guild_id, required_role_id, required_role_name,
                   created_at, updated_at)
                VALUES (?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """,
                community, item.name(), item.price(), item.imageUrl(), item.description(),
                // Integer on both sides: unlimited stock stays NULL instead of unboxing.
                item.service() ? Integer.valueOf(0) : item.stockTotal(),
                item.service() ? Integer.valueOf(0) : item.stockTotal(),
                item.allowMultiple(), item.service(), item.durationSeconds(),
                item.serviceType(), item.roleId() == null ? null : guild,
                item.roleId(), item.active(),
                item.requirements().minLevel(), item.requirements().roleGuildId(),
                item.requirements().roleId(), item.requirements().roleName());
            Integer id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class);
            audit(link, actor, "ECONOMY_STORE_ITEM_CREATED", "ECONOMY_STORE_ITEM", String.valueOf(id),
                Map.of("guildId", String.valueOf(guild), "itemName", item.name()));
            return readItems(community, true, id).get(0);
        });
    }

    public StoreItem updateItem(Authentication auth, String guildId, int itemId, StoreItemRequest request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        long guild = parseGuildId(guildId);
        CommunityDiscord link = linkedDiscord(guild);
        int community = link.getCommunity().getId();
        User actor = actor(auth);
        return transactions.execute(status -> {
            StoredItem current = lockItem(community, itemId);
            if (current.archived()) {
                throw invalid("Este item foi removido da loja");
            }
            StoreItemKind currentKind = current.kind();
            if (request.kind() != currentKind && !(currentKind == StoreItemKind.LEGACY_SERVICE)) {
                throw invalid("O tipo do item não pode ser alterado depois de criado");
            }
            ValidItem item = validateItem(request, authorized, guild, current);
            if (currentKind == StoreItemKind.LEGACY_SERVICE) {
                // Code-registered services: only the store presentation is editable.
                jdbc.update("""
                    UPDATE community_store SET item_name=?, item_price=?, item_image_url=?, item_description=?,
                      active=?, updated_at=UTC_TIMESTAMP(6)
                    WHERE id=? AND community_id=?
                    """, item.name(), item.price(), item.imageUrl(), item.description(), item.active(),
                    itemId, community);
            } else if (currentKind == StoreItemKind.TEMPORARY_ROLE) {
                jdbc.update("""
                    UPDATE community_store SET item_name=?, item_price=?, item_image_url=?, item_description=?,
                      allow_multiple=?, duration=?, service_guild_id=?, service_role_id=?, active=?,
                      updated_at=UTC_TIMESTAMP(6)
                    WHERE id=? AND community_id=?
                    """, item.name(), item.price(), item.imageUrl(), item.description(), item.allowMultiple(),
                    item.durationSeconds(), guild, item.roleId(), item.active(), itemId, community);
            } else if (currentKind == StoreItemKind.EQUIPPABLE_ROLE) {
                // The role is fixed once created: owners keep the role they bought.
                Integer total = item.stockTotal();
                Integer available = total == null ? null
                    : current.stockTotal() == null ? total
                    : Math.max(0, nz(current.stockAvailable()) + (total - current.stockTotal()));
                jdbc.update("""
                    UPDATE community_store SET item_name=?, item_price=?, item_image_url=?, item_description=?,
                      quantity_total=?, quantity_available=?, active=?, updated_at=UTC_TIMESTAMP(6)
                    WHERE id=? AND community_id=?
                    """, item.name(), item.price(), item.imageUrl(), item.description(), total, available,
                    item.active(), itemId, community);
            } else {
                Integer total = item.stockTotal();
                Integer available = total == null ? null
                    : current.stockTotal() == null ? total
                    : Math.max(0, nz(current.stockAvailable()) + (total - current.stockTotal()));
                jdbc.update("""
                    UPDATE community_store SET item_name=?, item_price=?, item_image_url=?, item_description=?,
                      quantity_total=?, quantity_available=?, allow_multiple=?, active=?, updated_at=UTC_TIMESTAMP(6)
                    WHERE id=? AND community_id=?
                    """, item.name(), item.price(), item.imageUrl(), item.description(), total, available,
                    item.allowMultiple(), item.active(), itemId, community);
            }
            jdbc.update("""
                UPDATE community_store SET required_min_level=?, required_role_guild_id=?, required_role_id=?,
                  required_role_name=? WHERE id=? AND community_id=?
                """, item.requirements().minLevel(), item.requirements().roleGuildId(), item.requirements().roleId(),
                item.requirements().roleName(), itemId, community);
            audit(link, actor, "ECONOMY_STORE_ITEM_UPDATED", "ECONOMY_STORE_ITEM", String.valueOf(itemId),
                Map.of("guildId", String.valueOf(guild), "itemName", item.name()));
            return readItems(community, true, itemId).get(0);
        });
    }

    /** Soft removal: the item leaves the store; owners keep it in their inventory. */
    public void archiveItem(Authentication auth, String guildId, int itemId) {
        access.authorize(auth, guildId);
        long guild = parseGuildId(guildId);
        CommunityDiscord link = linkedDiscord(guild);
        int community = link.getCommunity().getId();
        User actor = actor(auth);
        transactions.executeWithoutResult(status -> {
            StoredItem current = lockItem(community, itemId);
            if (current.archived()) {
                return;
            }
            jdbc.update("""
                UPDATE community_store SET archived_at=UTC_TIMESTAMP(6), active=0, updated_at=UTC_TIMESTAMP(6)
                WHERE id=? AND community_id=?
                """, itemId, community);
            audit(link, actor, "ECONOMY_STORE_ITEM_ARCHIVED", "ECONOMY_STORE_ITEM", String.valueOf(itemId),
                Map.of("guildId", String.valueOf(guild), "itemName", current.name()));
        });
    }

    ValidItem validateItem(StoreItemRequest r, AuthorizedGuild authorized, long guild, StoredItem current) {
        return validateItemShape(r, authorized, guild, current).with(requirements(r, authorized, guild, current));
    }

    /** Level 1..1000; the role must exist in this server (any role but @everyone, managed ones included). */
    static Requirements requirements(StoreItemRequest r, AuthorizedGuild authorized, long guild, StoredItem current) {
        Integer level = r.requiredMinLevel();
        if (level != null) {
            requireRange(level, 1, 1000, "O nível mínimo deve ficar entre 1 e 1000");
        }
        String roleId = r.requiredRoleId() == null || r.requiredRoleId().isBlank() ? null : r.requiredRoleId().trim();
        if (roleId == null) {
            return new Requirements(level, null, null, null);
        }
        Requirements stored = current == null ? Requirements.NONE : current.requirements();
        if (stored.roleId() != null && roleId.equals(String.valueOf(stored.roleId()))) {
            // Unchanged, possibly configured from another server of the community.
            return new Requirements(level, stored.roleGuildId(), stored.roleId(), stored.roleName());
        }
        if (!roleId.matches("[1-9]\\d{0,19}") || roleId.equals(String.valueOf(guild))) {
            throw invalid("Escolha um cargo do servidor para o requisito");
        }
        GuildRole role = authorized.resources().roles().stream()
            .filter(candidate -> roleId.equals(candidate.id()))
            .findFirst()
            .orElseThrow(() -> invalid("Cargo do requisito não encontrado no servidor"));
        String name = role.name() == null ? null : role.name().substring(0, Math.min(100, role.name().length()));
        return new Requirements(level, guild, Long.parseLong(roleId), name);
    }

    private ValidItem validateItemShape(StoreItemRequest r, AuthorizedGuild authorized, long guild, StoredItem current) {
        String name = r.name() == null ? "" : r.name().trim();
        if (name.isEmpty() || name.length() > 50) {
            throw invalid("O nome do item deve ter de 1 a 50 caracteres");
        }
        String description = r.description() == null || r.description().isBlank() ? null : r.description().trim();
        if (description != null && description.length() > 200) {
            throw invalid("A descrição deve ter no máximo 200 caracteres");
        }
        requireRange(r.price(), 1, 1_000_000_000, "O preço deve ficar entre 1 e 1.000.000.000");
        String imageUrl = r.imageUrl() == null || r.imageUrl().isBlank() ? null : r.imageUrl().trim();
        if (imageUrl != null && !isHttpsUrl(imageUrl)) {
            throw invalid("A imagem deve ser um link https de até 256 caracteres");
        }
        StoreItemKind kind = current == null ? r.kind() : current.kind();
        if (current == null && kind == StoreItemKind.LEGACY_SERVICE) {
            throw invalid("Escolha um item comum, um cargo temporário ou um cargo equipável");
        }
        if (kind == StoreItemKind.TEMPORARY_ROLE) {
            long duration = r.durationSeconds() == null ? 0 : r.durationSeconds();
            if (duration < MIN_SERVICE_SECONDS || duration > MAX_SERVICE_SECONDS) {
                throw invalid("A duração do cargo deve ficar entre 1 minuto e 365 dias");
            }
            String roleId = requireSellableRole(authorized, guild, r.roleId());
            requireNoEquippableUse(guild, Long.parseLong(roleId), current == null ? null : current.id());
            return new ValidItem(name, description, r.price(), imageUrl, null, r.allowMultiple(), r.active(),
                true, Long.parseLong(roleId), duration, "TEMPORARY_ROLE", Requirements.NONE);
        }
        if (kind == StoreItemKind.EQUIPPABLE_ROLE) {
            Integer stock = r.stockTotal();
            if (stock != null) {
                requireRange(stock, 1, 1_000_000, "O estoque deve ficar entre 1 e 1.000.000 (ou ilimitado)");
            }
            long roleId;
            if (current == null) {
                roleId = Long.parseLong(requireSellableRole(authorized, guild, r.roleId()));
                String conflict = roleManagedElsewhere(guild, roleId, null);
                if (conflict != null) {
                    throw invalid("Esse cargo já é usado por " + conflict
                        + ". Use um cargo exclusivo da loja, porque desequipar remove o cargo do membro");
                }
            } else {
                roleId = current.roleId();
            }
            return new ValidItem(name, description, r.price(), imageUrl, stock, false, r.active(),
                false, roleId, null, "EQUIPPABLE_ROLE", Requirements.NONE);
        }
        if (kind == StoreItemKind.LEGACY_SERVICE) {
            return new ValidItem(name, description, r.price(), imageUrl, null, current.allowMultiple(), r.active(),
                true, null, null, null, Requirements.NONE);
        }
        Integer stock = r.stockTotal();
        if (stock != null) {
            requireRange(stock, 1, 1_000_000, "O estoque deve ficar entre 1 e 1.000.000 (ou ilimitado)");
        }
        return new ValidItem(name, description, r.price(), imageUrl, stock, r.allowMultiple(), r.active(),
            false, null, null, null, Requirements.NONE);
    }

    /**
     * Unequipping removes the role, so an equippable role must belong to the store alone:
     * returns who else uses {@code roleId} in this server, or null when it is free.
     */
    String roleManagedElsewhere(long guild, long roleId, Integer exceptItemId) {
        String id = String.valueOf(roleId);
        String listed = "(^|[^0-9])" + id + "([^0-9]|$)";
        Integer portaria = jdbc.queryForObject("""
            SELECT COUNT(*) FROM portaria_base_config WHERE server_guild_id = ?
              AND ? IN (IFNULL(visitante_role_id,0), IFNULL(acesso_provisorio_role_id,0),
                        IFNULL(maior_18_role_id,0), IFNULL(menor_18_role_id,0))
            """, Integer.class, guild, roleId);
        if (portaria != null && portaria > 0) {
            return "a Portaria";
        }
        List<String> settings = jdbc.query("""
            SELECT CASE
                     WHEN auto_join_role_ids REGEXP ? THEN 'os cargos automáticos'
                     WHEN staff_roles REGEXP ? THEN 'os cargos da staff'
                     WHEN vip_roles REGEXP ? THEN 'o VIP'
                     WHEN ? IN (IFNULL(bump_reward_temp_role_id,0), IFNULL(bump_monthly_reward_role_id,0)) THEN 'as recompensas do Bump'
                   END AS used_by
            FROM config_server_settings WHERE server_guild_id = ?
            """, (rs, i) -> rs.getString("used_by"), listed, listed, listed, roleId, guild);
        if (!settings.isEmpty() && settings.get(0) != null) {
            return settings.get(0);
        }
        Integer team = jdbc.queryForObject(
            "SELECT COUNT(*) FROM community_team_role_discord_roles WHERE guild_id = ? AND discord_role_id = ?",
            Integer.class, guild, roleId);
        if (team != null && team > 0) {
            return "um cargo interno sincronizado com o Discord";
        }
        Integer store = jdbc.queryForObject("""
            SELECT COUNT(*) FROM community_store
            WHERE service_guild_id = ? AND service_role_id = ? AND archived_at IS NULL AND (? IS NULL OR id <> ?)
            """, Integer.class, guild, roleId, exceptItemId, exceptItemId);
        if (store != null && store > 0) {
            return "outro item da loja";
        }
        return null;
    }

    private void requireNoEquippableUse(long guild, long roleId, Integer exceptItemId) {
        Integer equippable = jdbc.queryForObject("""
            SELECT COUNT(*) FROM community_store
            WHERE service_guild_id = ? AND service_role_id = ? AND service_type = 'EQUIPPABLE_ROLE'
              AND archived_at IS NULL AND (? IS NULL OR id <> ?)
            """, Integer.class, guild, roleId, exceptItemId, exceptItemId);
        if (equippable != null && equippable > 0) {
            throw invalid("Esse cargo já é vendido como cargo equipável");
        }
    }

    /** Roles sold in the store or given as raffle prizes: grantable by Coddy, not administrative, below the actor. */
    static String requireSellableRole(AuthorizedGuild authorized, long guild, String roleId) {
        if (roleId == null || !roleId.matches("[1-9]\\d{0,19}") || roleId.equals(String.valueOf(guild))) {
            throw invalid("Escolha um cargo do servidor");
        }
        if (!authorized.resources().botCapabilities().canManageRoles()) {
            throw invalid("O Coddy precisa da permissão Gerenciar Cargos para entregar cargos");
        }
        GuildRole role = authorized.resources().roles().stream()
            .filter(candidate -> roleId.equals(candidate.id()))
            .findFirst()
            .orElseThrow(() -> invalid("Cargo não encontrado no servidor"));
        if (role.managed() || !role.editableByBot()) {
            throw invalid("O Coddy não consegue dar o cargo " + role.name() + " (gerenciado ou acima do cargo do Coddy)");
        }
        // Unknown sensitivity is treated as sensitive.
        if (!Boolean.FALSE.equals(role.sensitive())) {
            throw invalid("Cargos com permissões administrativas não podem ser entregues automaticamente");
        }
        if (Boolean.FALSE.equals(role.editableByActor())) {
            throw invalid("Você só pode oferecer cargos abaixo do seu cargo mais alto no Discord");
        }
        return roleId;
    }

    private List<StoreItem> readItems(int community, boolean includeArchived, Integer onlyId) {
        StringBuilder sql = new StringBuilder("""
            SELECT cs.id, cs.item_name, cs.item_description, cs.item_price, cs.item_image_url,
                   cs.quantity_total, cs.quantity_available, cs.allow_multiple + 0 AS allow_multiple,
                   cs.is_service + 0 AS is_service, cs.duration, cs.service_type, cs.service_role_id,
                   cs.active, cs.archived_at, cs.required_min_level, cs.required_role_id, cs.required_role_name,
                   (SELECT COUNT(DISTINCT ui.owner_user_id) FROM user_inventory ui
                     WHERE ui.store_item_id = cs.id AND ui.community_id = cs.community_id AND ui.quantity > 0)
                   + (SELECT COUNT(*) FROM economy_owned_roles eor
                     WHERE eor.store_item_id = cs.id AND eor.community_id = cs.community_id) AS owners
            FROM community_store cs
            WHERE cs.community_id = ?
            """);
        List<Object> args = new ArrayList<>(List.of(community));
        if (!includeArchived) {
            sql.append(" AND cs.archived_at IS NULL");
        }
        if (onlyId != null) {
            sql.append(" AND cs.id = ?");
            args.add(onlyId);
        }
        sql.append(" ORDER BY cs.archived_at IS NOT NULL, cs.id");
        return jdbc.query(sql.toString(), (rs, i) -> {
            boolean service = rs.getInt("is_service") == 1;
            StoreItemKind kind = kindOf(rs.getString("service_type"), service);
            Long role = rs.getObject("service_role_id", Long.class);
            return new StoreItem(
                rs.getInt("id"),
                rs.getString("item_name") == null ? "" : rs.getString("item_name").trim(),
                rs.getString("item_description"),
                rs.getInt("item_price"),
                rs.getString("item_image_url"),
                service ? null : rs.getObject("quantity_total", Integer.class),
                service ? null : rs.getObject("quantity_available", Integer.class),
                rs.getInt("allow_multiple") == 1,
                rs.getBoolean("active") && rs.getTimestamp("archived_at") == null,
                kind,
                role == null ? null : String.valueOf(role),
                service ? rs.getObject("duration", Long.class) : null,
                rs.getInt("owners"),
                rs.getObject("required_min_level", Integer.class),
                rs.getObject("required_role_id", Long.class) == null ? null
                    : String.valueOf(rs.getLong("required_role_id")),
                rs.getString("required_role_name"));
        }, args.toArray());
    }

    static StoreItemKind kindOf(String serviceType, boolean service) {
        if ("TEMPORARY_ROLE".equals(serviceType)) {
            return StoreItemKind.TEMPORARY_ROLE;
        }
        if ("EQUIPPABLE_ROLE".equals(serviceType)) {
            return StoreItemKind.EQUIPPABLE_ROLE;
        }
        return service ? StoreItemKind.LEGACY_SERVICE : StoreItemKind.ITEM;
    }

    private StoredItem lockItem(int community, int itemId) {
        List<StoredItem> rows = jdbc.query("""
            SELECT id, item_name, quantity_total, quantity_available, allow_multiple + 0 AS allow_multiple,
                   is_service + 0 AS is_service, service_type, service_role_id, archived_at,
                   required_min_level, required_role_guild_id, required_role_id, required_role_name
            FROM community_store WHERE id = ? AND community_id = ? FOR UPDATE
            """, (rs, i) -> {
                boolean service = rs.getInt("is_service") == 1;
                StoreItemKind kind = kindOf(rs.getString("service_type"), service);
                Requirements requirements = new Requirements(rs.getObject("required_min_level", Integer.class),
                    rs.getObject("required_role_guild_id", Long.class), rs.getObject("required_role_id", Long.class),
                    rs.getString("required_role_name"));
                return new StoredItem(rs.getInt("id"), rs.getObject("service_role_id", Long.class), requirements,
                    rs.getString("item_name"), kind,
                    rs.getObject("quantity_total", Integer.class), rs.getObject("quantity_available", Integer.class),
                    rs.getInt("allow_multiple") == 1, rs.getTimestamp("archived_at") != null);
            }, itemId, community);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Item não encontrado na loja");
        }
        return rows.get(0);
    }

    // ---------------------------------------------------------------- balances

    public BalancesResponse listBalances(Authentication auth, String guildId, String query, int page) {
        access.authorize(auth, guildId);
        long guild = parseGuildId(guildId);
        int community = linkedDiscord(guild).getCommunity().getId();
        int safePage = Math.max(0, page);
        String search = query == null ? "" : query.trim().replaceFirst("^@", "");
        String names = """
            SELECT ue.user_id, ue.bank_balance,
                   %s AS display_name, %s AS username,
                   (SELECT COUNT(*) FROM user_economy o
                     WHERE o.server_guild_id = ue.server_guild_id AND o.bank_balance > ue.bank_balance) + 1 AS rank_position
            FROM user_economy ue
            WHERE ue.server_guild_id = ?
            """.formatted(
                CommunityMemberIdentityResolver.displayNameSql("ue.user_id", "?"),
                CommunityMemberIdentityResolver.usernameSql("ue.user_id"));
        String filter = search.isEmpty() ? "" : " WHERE (x.display_name LIKE ? OR x.username LIKE ?)";
        List<Object> args = new ArrayList<>(List.of(community, guild));
        if (!search.isEmpty()) {
            String like = "%" + escapeLike(search) + "%";
            args.add(like);
            args.add(like);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM (" + names + ") x" + filter, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(PAGE_SIZE);
        pageArgs.add(safePage * PAGE_SIZE);
        List<MemberBalance> items = jdbc.query(
            "SELECT * FROM (" + names + ") x" + filter + " ORDER BY x.bank_balance DESC, x.user_id LIMIT ? OFFSET ?",
            (rs, i) -> new MemberBalance(
                rs.getInt("user_id"),
                blankTo(rs.getString("display_name"), "Membro #" + rs.getInt("user_id")),
                rs.getString("username"),
                rs.getInt("bank_balance"),
                rs.getInt("rank_position")),
            pageArgs.toArray());
        Long circulating = jdbc.queryForObject(
            "SELECT COALESCE(SUM(bank_balance), 0) FROM user_economy WHERE server_guild_id = ?", Long.class, guild);
        return new BalancesResponse(items, safePage, PAGE_SIZE, total == null ? 0 : total,
            circulating == null ? 0 : circulating);
    }

    public BalanceAdjustmentResponse adjustBalance(
        Authentication auth, String guildId, int userId, BalanceAdjustmentRequest request
    ) {
        access.authorize(auth, guildId);
        long guild = parseGuildId(guildId);
        CommunityDiscord link = linkedDiscord(guild);
        int community = link.getCommunity().getId();
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.length() < 3 || reason.length() > 200) {
            throw invalid("Explique o motivo do ajuste (3 a 200 caracteres)");
        }
        int amount = request.amount();
        if (request.operation() == BalanceOperation.SET) {
            requireRange(amount, 0, MAX_BALANCE, "O saldo deve ficar entre 0 e 2.000.000.000");
        } else if (amount == 0 || Math.abs((long) amount) > MAX_BALANCE) {
            throw invalid("Informe um valor diferente de zero para somar ou subtrair");
        }
        User actor = actor(auth);
        return transactions.execute(status -> {
            Integer previous = lockBalance(guild, userId);
            if (previous == null) {
                Integer member = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM user_community_status WHERE user_id = ? AND community_id = ?",
                    Integer.class, userId, community);
                if (member == null || member == 0) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Membro não encontrado nesta comunidade");
                }
                jdbc.update("INSERT IGNORE INTO user_economy (server_guild_id, user_id, bank_balance) VALUES (?, ?, 0)",
                    guild, userId);
                previous = lockBalance(guild, userId);
            }
            long next = request.operation() == BalanceOperation.SET ? amount : (long) previous + amount;
            if (next < 0) {
                throw invalid("O saldo não pode ficar negativo (saldo atual: " + previous + ")");
            }
            if (next > MAX_BALANCE) {
                throw invalid("O saldo não pode passar de 2.000.000.000");
            }
            jdbc.update("UPDATE user_economy SET bank_balance = ? WHERE server_guild_id = ? AND user_id = ?",
                next, guild, userId);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("guildId", String.valueOf(guild));
            metadata.put("operation", request.operation().name());
            metadata.put("amount", amount);
            metadata.put("previousBalance", previous);
            metadata.put("balance", next);
            metadata.put("reason", reason);
            audit(link, actor, "ECONOMY_BALANCE_ADJUSTED", "USER", String.valueOf(userId), metadata);
            return new BalanceAdjustmentResponse(userId, previous, (int) next);
        });
    }

    private Integer lockBalance(long guild, int userId) {
        List<Integer> rows = jdbc.queryForList(
            "SELECT bank_balance FROM user_economy WHERE server_guild_id = ? AND user_id = ? FOR UPDATE",
            Integer.class, guild, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ----------------------------------------------------------------- helpers

    private void audit(CommunityDiscord link, User actor, String action, String targetType, String targetId,
                       Map<String, ?> metadata) {
        CommunityAuditLog audit = new CommunityAuditLog();
        audit.setCommunity(link.getCommunity());
        audit.setActorUser(actor);
        audit.setAction(action);
        audit.setTargetType(targetType);
        audit.setTargetId(targetId);
        try {
            audit.setMetadata(objectMapper.writeValueAsString(metadata));
        } catch (JsonProcessingException exception) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Não foi possível registrar a auditoria");
        }
        auditLogs.save(audit);
    }

    private CommunityDiscord linkedDiscord(long guildId) {
        return discordLinks.findByGuildId(guildId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Servidor não vinculado a uma Community"));
    }

    // Overridable in tests.
    User actor(Authentication auth) {
        return AccountActor.find(users, auth)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuário não autenticado"));
    }

    private static long parseGuildId(String guildId) {
        try {
            return Long.parseLong(guildId);
        } catch (NumberFormatException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Servidor não encontrado");
        }
    }

    static boolean isHttpsUrl(String value) {
        if (value.length() > 256) return false;
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static void requireRange(Integer value, int min, int max, String message) {
        if (value == null || value < min || value > max) {
            throw invalid(message);
        }
    }

    private static double round2(Double value) {
        if (value == null || value.isNaN() || value.isInfinite()) {
            throw invalid("Valor numérico inválido");
        }
        return Math.round(value * 100.0) / 100.0;
    }

    private static double clamp(Double value, double min, double max, double fallback) {
        if (value == null || value.isNaN()) return fallback;
        return Math.max(min, Math.min(max, value));
    }

    private static int nonNegative(Integer value, int fallback) {
        return value == null ? fallback : Math.max(0, value);
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    record ValidItem(
        String name, String description, int price, String imageUrl, Integer stockTotal,
        boolean allowMultiple, boolean active, boolean service, Long roleId, Long durationSeconds,
        String serviceType, Requirements requirements
    ) {
        ValidItem with(Requirements value) {
            return new ValidItem(name, description, price, imageUrl, stockTotal, allowMultiple, active, service, roleId,
                durationSeconds, serviceType, value);
        }
    }

    /** Purchase requirements; all null = none. roleGuildId is the server that owns the role. */
    record Requirements(Integer minLevel, Long roleGuildId, Long roleId, String roleName) {
        static final Requirements NONE = new Requirements(null, null, null, null);
    }

    record StoredItem(
        int id, Long roleId, Requirements requirements, String name, StoreItemKind kind, Integer stockTotal, Integer stockAvailable,
        boolean allowMultiple, boolean archived
    ) {
    }
}
