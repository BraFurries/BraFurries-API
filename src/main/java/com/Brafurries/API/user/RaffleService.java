package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildManagementDtos.*;
import static com.Brafurries.API.user.dto.RaffleDtos.*;

import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.GuildManagementAccessService.AuthorizedGuild;
import com.Brafurries.API.user.RaffleStore.Entry;
import com.Brafurries.API.user.RaffleStore.RaffleRow;
import com.Brafurries.API.user.RaffleStore.RaffleWrite;
import com.Brafurries.API.user.RaffleStore.WinnerRow;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Raffles of a guild. Coddy publishes the message and records entries; everything that decides a
 * result happens here. Winners, coins and roles are saved together, so a raffle has one result
 * however many times a round runs. The announcement is claimed before Discord is called and is
 * never repeated.
 */
@Service
public class RaffleService {
    private static final Logger LOGGER = LoggerFactory.getLogger(RaffleService.class);
    private static final Duration STALE = Duration.ofMinutes(5);
    private static final int MAX_RUNNING = 20;
    private static final int MAX_COINS = 1_000_000;
    private static final int PRESENCE_BATCH = 50;
    private static final int BATCH = 20;

    private final GuildManagementAccessService access;
    private final GuildActorService actors;
    private final EconomyService economy;
    private final CoddyRaffleClient coddy;
    private final RaffleStore store;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public RaffleService(GuildManagementAccessService access, GuildActorService actors, EconomyService economy,
                         CoddyRaffleClient coddy, RaffleStore store, PlatformTransactionManager transactionManager) {
        this(access, actors, economy, coddy, store, transactionManager, Clock.systemUTC());
    }

    RaffleService(GuildManagementAccessService access, GuildActorService actors, EconomyService economy,
                  CoddyRaffleClient coddy, RaffleStore store, PlatformTransactionManager transactionManager,
                  Clock clock) {
        this.access = access;
        this.actors = actors;
        this.economy = economy;
        this.coddy = coddy;
        this.store = store;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public List<Raffle> list(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        return store.list(Long.parseLong(guildId)).stream().map(this::view).toList();
    }

    public Raffle create(Authentication auth, String guildId, RaffleRequest request) {
        AuthorizedGuild authorized = access.authorize(auth, guildId);
        GuildActor actor = actors.authorized(auth, guildId, authorized);
        RaffleWrite data = validated(authorized, actor.guild(), request);
        if (store.countRunning(actor.guild()) >= MAX_RUNNING) {
            throw conflict("Limite de 20 sorteios abertos por servidor");
        }
        long id = store.create(actor.guild(), data, actor.user().getId(), clock.instant());
        long messageId;
        try {
            messageId = coddy.publish(actor.guild(), id, actor.discordUserId());
        } catch (GuildOperationException ex) {
            if (ex.rejected()) store.discardUnpublished(id);
            else store.abandonPublishing(id, clock.instant());
            throw ex;
        }
        if (!store.open(id, messageId, clock.instant())) {
            throw conflict("A publicação demorou demais e o sorteio foi cancelado");
        }
        audit(actor, "RAFFLE_CREATED", id, data.title(), Map.of());
        return view(require(actor, id));
    }

    /** Closes the entries now. With Coddy unavailable the draw itself waits for the next round. */
    public Raffle drawNow(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        RaffleRow raffle = require(actor, id);
        if (!store.closeEntries(actor.guild(), id, clock.instant())) throw conflict("Este sorteio não está aberto");
        audit(actor, "RAFFLE_ENDED_EARLY", id, raffle.data().title(), Map.of());
        if (draw(raffle)) announce(require(actor, id));
        return view(require(actor, id));
    }

    public Raffle cancel(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        RaffleRow raffle = require(actor, id);
        transactions.executeWithoutResult(status -> {
            if (!store.lock(id, "OPEN")) throw conflict("Só dá para cancelar um sorteio aberto");
            long refunded = 0;
            for (Entry entry : store.entries(id)) {
                refunded += store.moveCoins(actor.guild(), entry.userId(), entry.paidAmount());
            }
            store.cancelled(id, clock.instant());
            audit(actor, "RAFFLE_CANCELLED", id, raffle.data().title(), Map.of("coinsReturned", refunded));
        });
        try {
            coddy.refresh(actor.guild(), id);
        } catch (GuildOperationException ex) {
            store.reportProblem(id, "raffle_message_stale", clock.instant());
        }
        return view(require(actor, id));
    }

    /** Replaces one winner. Nothing changes when there is nobody else to draw. */
    public Raffle redraw(Authentication auth, String guildId, long id, RedrawRequest request) {
        GuildActor actor = actors.authorize(auth, guildId);
        String reason = text(request.reason(), 3, 200, "Explique o motivo do novo sorteio (3 a 200 caracteres)");
        RaffleRow raffle = require(actor, id);
        WinnerRow replaced = store.winners(raffle).stream()
            .filter(winner -> request.winnerId() != null && winner.id() == request.winnerId() && !winner.replaced())
            .findFirst().orElseThrow(() -> notFound("Vencedor não encontrado"));
        List<Entry> drawn = pick(raffle, store.candidates(id), 1);
        if (drawn.isEmpty()) throw conflict("Não há mais participantes no servidor para sortear");
        transactions.executeWithoutResult(status -> {
            if (!store.lockAnnounced(id)) {
                throw conflict("O resultado ainda está sendo anunciado; aguarde alguns minutos");
            }
            Instant now = clock.instant();
            if (!store.replaceWinner(id, replaced.id(), actor.user().getId(), reason, now)) {
                throw conflict("Este vencedor já foi trocado");
            }
            int taken = -store.moveCoins(actor.guild(), replaced.userId(), -replaced.coinsAwarded());
            if (replaced.roleGrantId() != null) {
                store.takeRoleBack(raffle, replaced.roleGrantId(), actor.user().getId());
            }
            award(raffle, drawn, now);
            audit(actor, "RAFFLE_REDRAWN", id, raffle.data().title(), Map.of(
                "replacedUserId", replaced.userId(), "newUserId", drawn.getFirst().userId(),
                "coinsTakenBack", taken, "reason", reason));
        });
        announce(require(actor, id));
        return view(require(actor, id));
    }

    // Rounds

    public void advance() {
        store.expireStale(STALE, clock.instant());
        for (RaffleRow raffle : store.due(BATCH)) {
            try {
                if (!draw(raffle)) break;
            } catch (RuntimeException ex) {
                LOGGER.error("Raffle {} could not be drawn", raffle.id(), ex);
                store.reportProblem(raffle.id(), "draw_failed", clock.instant());
            }
        }
        for (RaffleRow raffle : store.toAnnounce(BATCH)) {
            if (!announce(raffle)) break;
        }
    }

    /** @return false when Coddy is unavailable, leaving the raffle due for the next round. */
    private boolean draw(RaffleRow raffle) {
        // Taking the lock first lets entries already in progress finish and be drawn too.
        List<Entry> entries = transactions.execute(status ->
            store.lock(raffle.id(), "OPEN") ? store.entries(raffle.id()) : null);
        if (entries == null) return true;
        List<Entry> winners;
        try {
            winners = pick(raffle, entries, raffle.data().winnerCount());
        } catch (GuildOperationException ex) {
            if (!ex.rejected()) return false;
            store.reportProblem(raffle.id(), ex.code(), clock.instant());
            return true;
        }
        transactions.executeWithoutResult(status -> {
            if (store.lock(raffle.id(), "OPEN")) award(raffle, winners, clock.instant());
        });
        return true;
    }

    /** Every order of the candidates is equally likely; whoever left the guild is passed over. */
    private List<Entry> pick(RaffleRow raffle, List<Entry> candidates, int count) {
        List<Entry> shuffled = new ArrayList<>(candidates);
        Collections.shuffle(shuffled, random);
        List<Entry> picked = new ArrayList<>();
        for (int from = 0; from < shuffled.size() && picked.size() < count; from += PRESENCE_BATCH) {
            List<Entry> batch = shuffled.subList(from, Math.min(from + PRESENCE_BATCH, shuffled.size()));
            Set<Long> present = new HashSet<>(coddy.present(raffle.guildId(), raffle.id(),
                batch.stream().map(Entry::discordUserId).toList()));
            batch.stream().filter(entry -> present.contains(entry.discordUserId()))
                .limit(count - picked.size()).forEach(picked::add);
        }
        return picked;
    }

    private void award(RaffleRow raffle, List<Entry> winners, Instant now) {
        for (Entry winner : winners) {
            int coins = store.moveCoins(raffle.guildId(), winner.userId(), raffle.data().prizeCoins());
            store.addWinner(raffle.id(), winner, coins,
                raffle.data().prizeRoleId() == null ? null : store.grantRole(raffle, winner), now);
        }
        store.drawn(raffle.id(), now);
    }

    /** @return false when Coddy is unavailable, leaving the announcement pending. */
    private boolean announce(RaffleRow raffle) {
        if (!"PENDING".equals(raffle.announcement())) return true;
        try {
            // Nothing is claimed until Coddy proves to be up and in the guild.
            coddy.present(raffle.guildId(), raffle.id(), List.of());
        } catch (GuildOperationException ex) {
            if (!ex.rejected()) return false;
            store.finishAnnouncement(raffle.id(), "PENDING", "FAILED", ex.code(), clock.instant());
            return true;
        }
        boolean redraw = store.winners(raffle).stream().anyMatch(WinnerRow::replaced);
        List<Long> winners = store.winnersToAnnounce(raffle.id());
        if (!store.claimAnnouncement(raffle.id(), clock.instant())) return true;
        try {
            coddy.announce(raffle.guildId(), raffle.id(), winners, redraw);
            store.finishAnnouncement(raffle.id(), "SENDING", "SENT", null, clock.instant());
        } catch (GuildOperationException ex) {
            store.finishAnnouncement(raffle.id(), "SENDING", ex.rejected() ? "FAILED" : "UNCONFIRMED",
                ex.code(), clock.instant());
        }
        return true;
    }

    // Validation

    private RaffleWrite validated(AuthorizedGuild authorized, long guild, RaffleRequest r) {
        String title = text(r.title(), 1, 100, "Dê um título de 1 a 100 caracteres");
        String prize = text(r.prize(), 1, 200, "Descreva o prêmio em até 200 caracteres");
        String description = r.description() == null || r.description().isBlank() ? null
            : text(r.description(), 1, 1500, "A descrição pode ter até 1500 caracteres");
        GuildChannel channel = Optional.ofNullable(authorized.resources().channels()).orElse(List.of()).stream()
            .filter(item -> item.id().equals(r.channelId()) && Set.of("text", "news").contains(item.type()))
            .findFirst().orElseThrow(() -> invalid("Escolha um canal de texto do servidor"));
        int winners = range(r.winnerCount(), 1, 20, "Escolha de 1 a 20 vencedores");
        int price = range(r.entryPrice() == null ? 0 : r.entryPrice(), 0, MAX_COINS, "A entrada pode custar até 1.000.000");
        int coins = range(r.prizeCoins() == null ? 0 : r.prizeCoins(), 0, MAX_COINS, "O prêmio pode ter até 1.000.000 moedas");
        if (price + coins > 0 && !economy.readConfig(guild).enabled()) {
            throw conflict("Ative a economia do servidor para usar moedas no sorteio");
        }
        GuildRole prizeRole = null;
        Integer prizeSeconds = null;
        if (r.prizeRoleId() != null) {
            prizeRole = role(authorized, EconomyService.requireSellableRole(authorized, guild, r.prizeRoleId()));
            prizeSeconds = 3600 * range(r.prizeRoleHours(), 1, 8760, "O cargo pode durar de 1 hora a 365 dias");
        }
        GuildRole required = null;
        if (r.requiredRoleId() != null) {
            if (r.requiredRoleId().equals(String.valueOf(guild))) throw invalid("Escolha um cargo do servidor");
            required = role(authorized, r.requiredRoleId());
        }
        Integer level = r.minLevel() == null ? null : range(r.minLevel(), 1, 1000, "Escolha um nível de 1 a 1000");
        Integer days = r.minMemberDays() == null ? null
            : range(r.minMemberDays(), 1, 3650, "Escolha de 1 a 3650 dias no servidor");
        return new RaffleWrite(title, description, Long.parseLong(channel.id()), channel.name(), prize, coins,
            prizeRole == null ? null : Long.valueOf(prizeRole.id()), prizeRole == null ? null : prizeRole.name(),
            prizeSeconds, winners, price, required == null ? null : Long.valueOf(required.id()),
            required == null ? null : required.name(), level, days, endsAt(r.endsAt()));
    }

    private Instant endsAt(String local) {
        Instant value;
        try {
            value = LocalDateTime.parse(local == null ? "" : local).atZone(GuildMessageService.ZONE).toInstant();
        } catch (DateTimeException ex) {
            throw invalid("Escolha uma data e um horário válidos");
        }
        Instant now = clock.instant();
        if (value.isBefore(now.plus(Duration.ofMinutes(1)))) throw invalid("Escolha uma data e um horário no futuro");
        if (value.isAfter(now.plus(Duration.ofDays(90)))) throw invalid("O sorteio pode ficar aberto por até 90 dias");
        return value;
    }

    private static GuildRole role(AuthorizedGuild authorized, String id) {
        return authorized.resources().roles().stream().filter(item -> item.id().equals(id)).findFirst()
            .orElseThrow(() -> invalid("Cargo não encontrado no servidor"));
    }

    private static int range(Integer value, int min, int max, String message) {
        if (value == null || value < min || value > max) throw invalid(message);
        return value;
    }

    private static String text(String raw, int min, int max, String message) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() < min || value.length() > max) throw invalid(message);
        return value;
    }

    // Views

    private Raffle view(RaffleRow row) {
        RaffleWrite data = row.data();
        List<RaffleWinner> winners = !"DRAWN".equals(row.status()) ? List.of() : store.winners(row).stream()
            .map(winner -> new RaffleWinner(winner.id(), winner.name(), winner.username(), winner.replaced(),
                winner.replaceReason(), winner.replacedByName())).toList();
        return new Raffle(row.id(), data.title(), data.description(), String.valueOf(data.channelId()),
            data.channelName(), row.messageId(), data.prize(), data.prizeCoins(), data.prizeRoleName(),
            data.prizeRoleSeconds() == null ? null : data.prizeRoleSeconds() / 3600, data.winnerCount(),
            data.entryPrice(), data.requiredRoleName(), data.minLevel(), data.minMemberDays(), data.endsAt(),
            row.status(), problem(row), row.entryCount(), row.createdByName(), winners);
    }

    private static String problem(RaffleRow row) {
        String code = row.lastErrorCode();
        if (code == null) return null;
        if ("raffle_message_stale".equals(code)) {
            return "A mensagem no Discord não foi atualizada, mas ninguém mais consegue participar";
        }
        if ("draw_failed".equals(code)) return "Não foi possível sortear ainda; o Coddy continua tentando";
        return switch (row.status()) {
            case "CANCELLED" -> "O Discord não confirmou a publicação; confira o canal e apague a mensagem se ela existir";
            case "DRAWN" -> "UNCONFIRMED".equals(row.announcement())
                ? "O Discord não confirmou o anúncio; confira o canal antes de avisar os vencedores"
                : "O resultado vale, mas não foi anunciado: " + CoddyOperationClient.describe(code);
            default -> CoddyOperationClient.describe(code);
        };
    }

    private RaffleRow require(GuildActor actor, long id) {
        return store.find(actor.guild(), id).orElseThrow(() -> notFound("Sorteio não encontrado"));
    }

    private void audit(GuildActor actor, String action, long id, String title, Map<String, ?> extra) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("guildId", actor.guildId());
        metadata.put("name", title);
        metadata.putAll(extra);
        actors.audit(actor, action, "RAFFLE", String.valueOf(id), metadata);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
