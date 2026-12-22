package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildMessageDtos.*;
import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;

import com.Brafurries.API.user.GuildActorService.GuildActor;
import com.Brafurries.API.user.GuildMessageStore.ScheduleRow;
import com.Brafurries.API.user.GuildMessageStore.ScheduleWrite;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Saved and scheduled webhook messages. The API owns the clock. An occurrence is
 * claimed in the database before Discord is called, so it is sent at most once:
 * a doubtful outcome is reported to people, never retried.
 */
@Service
public class GuildMessageService {
    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final Duration MAX_DELAY = Duration.ofHours(1);
    private static final Duration SENDING_TIMEOUT = Duration.ofMinutes(5);
    private static final int LIMIT = 50;
    private static final int BATCH = 20;
    private static final Logger LOGGER = LoggerFactory.getLogger(GuildMessageService.class);

    private final GuildManagementAccessService access;
    private final GuildActorService actors;
    private final GuildWebhookService webhooks;
    private final CoddyWebhookClient coddy;
    private final GuildMessageStore store;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    public GuildMessageService(GuildManagementAccessService access, GuildActorService actors,
                               GuildWebhookService webhooks, CoddyWebhookClient coddy,
                               GuildMessageStore store, ObjectMapper json) {
        this(access, actors, webhooks, coddy, store, json, Clock.systemUTC());
    }

    GuildMessageService(GuildManagementAccessService access, GuildActorService actors, GuildWebhookService webhooks,
                        CoddyWebhookClient coddy, GuildMessageStore store, ObjectMapper json, Clock clock) {
        this.access = access;
        this.actors = actors;
        this.webhooks = webhooks;
        this.coddy = coddy;
        this.store = store;
        this.json = json;
        this.clock = clock;
    }

    public MessageAutomation overview(Authentication auth, String guildId) {
        access.authorize(auth, guildId);
        long guild = Long.parseLong(guildId);
        return new MessageAutomation(
            store.templates(guild).stream()
                .map(row -> new MessageTemplate(row.id(), row.name(), read(row.messageJson()), row.updatedAt())).toList(),
            store.schedules(guild).stream().map(this::view).toList(),
            store.deliveries(guild).stream()
                .map(row -> new MessageDelivery(row.id(), row.label(), row.scheduleId() != null, row.channelId(),
                    row.messageId(), row.status(), problem(row.errorCode()), row.createdAt(), row.actorName())).toList());
    }

    // Templates

    public void saveTemplate(Authentication auth, String guildId, Long id, MessageTemplateRequest request) {
        GuildActor actor = actors.authorize(auth, guildId);
        String name = name(request.name());
        String message = write(GuildWebhookService.validated(request.message()));
        try {
            if (id == null) {
                if (store.countTemplates(actor.guild()) >= LIMIT) throw conflict("Limite de 50 modelos por servidor");
                id = store.createTemplate(actor.guild(), name, message, actor.user().getId(), clock.instant());
            } else if (!store.updateTemplate(actor.guild(), id, name, message, actor.user().getId(), clock.instant())) {
                throw notFound("Modelo não encontrado");
            }
        } catch (DuplicateKeyException ex) {
            throw conflict("Já existe um modelo com esse nome");
        }
        audit(actor, "MESSAGE_TEMPLATE_SAVED", "MESSAGE_TEMPLATE", id, name);
    }

    public void deleteTemplate(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        if (!store.deleteTemplate(actor.guild(), id)) throw notFound("Modelo não encontrado");
        audit(actor, "MESSAGE_TEMPLATE_DELETED", "MESSAGE_TEMPLATE", id, null);
    }

    // Schedules

    public MessageSchedule saveSchedule(Authentication auth, String guildId, Long id, MessageScheduleRequest request) {
        GuildActor actor = actors.authorize(auth, guildId);
        String name = name(request.name());
        WebhookMessageRequest message = GuildWebhookService.validated(request.message());
        MessageRecurrence rule = recurrence(request);
        Instant now = clock.instant();
        Instant next = nextOrReject(rule, now);
        Webhook webhook = usableWebhook(actor, request.webhookId(), message);
        ScheduleWrite write = new ScheduleWrite(name, Long.parseLong(webhook.id()), webhook.channelName(),
            write(message), rule);
        if (id == null) {
            if (store.countOpenSchedules(actor.guild()) >= LIMIT) {
                throw conflict("Limite de 50 agendamentos em aberto por servidor");
            }
            id = store.createSchedule(actor.guild(), write, next, actor.user().getId(), now);
        } else if (!store.updateSchedule(actor.guild(), id, write, next, actor.user().getId(), now)) {
            throw notFound("Agendamento não encontrado");
        }
        audit(actor, "MESSAGE_SCHEDULE_SAVED", "MESSAGE_SCHEDULE", id, name);
        return view(require(actor, id));
    }

    public MessageSchedule pauseSchedule(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        ScheduleRow schedule = require(actor, id);
        if (!store.pause(actor.guild(), id, clock.instant())) throw conflict("Este agendamento não está ativo");
        audit(actor, "MESSAGE_SCHEDULE_PAUSED", "MESSAGE_SCHEDULE", id, schedule.name());
        return view(require(actor, id));
    }

    /** The person who resumes becomes responsible for the schedule. */
    public MessageSchedule resumeSchedule(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        ScheduleRow schedule = require(actor, id);
        Instant now = clock.instant();
        Instant next = nextOrReject(schedule.recurrence(), now);
        usableWebhook(actor, String.valueOf(schedule.webhookId()), read(schedule.messageJson()));
        if (!store.resume(actor.guild(), id, next, actor.user().getId(), now)) {
            throw conflict("Este agendamento não está pausado");
        }
        audit(actor, "MESSAGE_SCHEDULE_RESUMED", "MESSAGE_SCHEDULE", id, schedule.name());
        return view(require(actor, id));
    }

    public void deleteSchedule(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        ScheduleRow schedule = require(actor, id);
        store.deleteSchedule(actor.guild(), id);
        audit(actor, "MESSAGE_SCHEDULE_DELETED", "MESSAGE_SCHEDULE", id, schedule.name());
    }

    /** An extra send by the person asking; the programmed occurrences do not change. */
    public WebhookDelivery sendNow(Authentication auth, String guildId, long id) {
        GuildActor actor = actors.authorize(auth, guildId);
        ScheduleRow schedule = require(actor, id);
        Instant now = clock.instant();
        long delivery = store.startDelivery(actor.guild(), id, null, schedule.name(), schedule.webhookId(),
            actor.user().getId(), "SENDING", null, now);
        return webhooks.deliver(actor, String.valueOf(schedule.webhookId()),
            stamped(read(schedule.messageJson()), now), delivery);
    }

    // Dispatch

    public void dispatchDue() {
        Instant now = clock.instant();
        store.expireStaleDeliveries(now.minus(SENDING_TIMEOUT), now);
        for (ScheduleRow schedule : store.dueSchedules(now, BATCH)) {
            try {
                if (!dispatch(schedule, now)) return;
            } catch (RuntimeException ex) {
                LOGGER.error("Scheduled message {} could not be dispatched", schedule.id(), ex);
            }
        }
    }

    /** @return false when Coddy is unavailable, leaving everything due for the next round. */
    private boolean dispatch(ScheduleRow schedule, Instant now) {
        Instant next = schedule.recurrence().next(now);
        if (Duration.between(schedule.nextRunAt(), now).compareTo(MAX_DELAY) > 0) {
            store.claimOccurrence(schedule, next, "MISSED", "missed", now);
            return true;
        }
        GuildActor owner;
        try {
            owner = actors.owner(schedule.ownerUserId(), schedule.guildId());
            // Nothing is claimed until Coddy proves to be up and to know this person.
            coddy.list(owner.guildId(), owner.discordUserId());
        } catch (GuildOperationException ex) {
            if (!ex.rejected()) return false;
            store.reportProblem(schedule, schedule.version(), ex.code(), true, now);
            return true;
        }
        Optional<Long> delivery = store.claimOccurrence(schedule, next, "SENDING", null, now);
        if (delivery.isEmpty()) return true;
        try {
            webhooks.deliver(owner, String.valueOf(schedule.webhookId()),
                stamped(read(schedule.messageJson()), now), delivery.get());
        } catch (GuildOperationException ex) {
            boolean pause = ex.rejected() && !"discord_rate_limited".equals(ex.code());
            store.reportProblem(schedule, schedule.version() + 1, ex.code(), pause, now);
        }
        return true;
    }

    // Helpers

    private Webhook usableWebhook(GuildActor actor, String webhookId, WebhookMessageRequest message) {
        GuildWebhookService.requireSnowflake(webhookId);
        WebhooksState state = coddy.list(actor.guildId(), actor.discordUserId());
        Webhook webhook = state.webhooks().stream().filter(item -> item.id().equals(webhookId)).findFirst()
            .orElseThrow(() -> notFound("Webhook não encontrado ou sem permissão para usá-lo"));
        boolean canMention = state.channels().stream()
            .anyMatch(channel -> channel.id().equals(webhook.channelId()) && channel.canMentionEveryone());
        if (message.allowMentions() && !canMention) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                CoddyWebhookClient.describe("actor_missing_mention_everyone"));
        }
        return webhook;
    }

    static MessageRecurrence recurrence(MessageScheduleRequest request) {
        LocalTime time;
        LocalDate date = null;
        String type = request.recurrence() == null ? "" : request.recurrence();
        try {
            time = LocalTime.parse(request.localTime() == null ? "" : request.localTime()).withSecond(0).withNano(0);
            if ("ONCE".equals(type)) date = LocalDate.parse(request.localDate() == null ? "" : request.localDate());
        } catch (DateTimeException ex) {
            throw invalid("Escolha uma data e um horário válidos");
        }
        Integer weekdays = null;
        Integer dayOfMonth = null;
        switch (type) {
            case "ONCE", "DAILY" -> { }
            case "WEEKLY" -> {
                List<Integer> days = request.weekdays() == null ? List.of() : request.weekdays();
                if (days.isEmpty() || days.stream().anyMatch(day -> day == null || day < 1 || day > 7)) {
                    throw invalid("Escolha ao menos um dia da semana");
                }
                weekdays = days.stream().mapToInt(day -> 1 << (day - 1)).reduce(0, (left, right) -> left | right);
            }
            case "MONTHLY" -> {
                dayOfMonth = request.dayOfMonth();
                if (dayOfMonth == null || dayOfMonth < 1 || dayOfMonth > 31) throw invalid("Escolha um dia do mês de 1 a 31");
            }
            default -> throw invalid("Escolha quando a mensagem deve ser enviada");
        }
        return new MessageRecurrence(type, ZONE, date, time, weekdays, dayOfMonth);
    }

    private static Instant nextOrReject(MessageRecurrence rule, Instant now) {
        Instant next = rule.next(now);
        if (next == null) throw invalid("Escolha uma data e um horário no futuro");
        if (next.isAfter(now.plus(Duration.ofDays(366)))) throw invalid("Agende para no máximo um ano à frente");
        return next;
    }

    /** In stored messages an embed timestamp only means "show the sending time". */
    private static WebhookMessageRequest stamped(WebhookMessageRequest message, Instant now) {
        String sentAt = now.atOffset(ZoneOffset.UTC).toString();
        return new WebhookMessageRequest(message.content(), message.username(), message.avatarUrl(),
            message.allowMentions(), message.embeds().stream().map(embed -> embed.timestamp() == null ? embed
                : new Embed(embed.title(), embed.description(), embed.url(), embed.color(), sentAt, embed.authorName(),
                    embed.authorUrl(), embed.authorIconUrl(), embed.footerText(), embed.footerIconUrl(),
                    embed.thumbnailUrl(), embed.imageUrl(), embed.fields())).toList());
    }

    private MessageSchedule view(ScheduleRow row) {
        MessageRecurrence rule = row.recurrence();
        List<Integer> weekdays = rule.weekdays() == null ? List.of()
            : IntStream.rangeClosed(1, 7).filter(day -> (rule.weekdays() & (1 << (day - 1))) != 0).boxed().toList();
        return new MessageSchedule(row.id(), row.name(), String.valueOf(row.webhookId()), row.channelName(),
            read(row.messageJson()), rule.type(), rule.date() == null ? null : rule.date().toString(),
            rule.time().toString(), weekdays, rule.dayOfMonth(), row.status(),
            "ACTIVE".equals(row.status()) ? row.nextRunAt() : null, problem(row.lastErrorCode()), row.ownerName());
    }

    static String problem(String code) {
        if (code == null) return null;
        return switch (code) {
            case "missed" -> "O Coddy ficou indisponível por mais de uma hora e este envio foi pulado";
            case "owner_unavailable" -> "Quem agendou não tem mais uma conta Discord vinculada";
            case "guild_unlinked" -> "O servidor não está mais vinculado a uma Community ativa";
            case "guild_access_denied" -> "Quem agendou não pode mais gerenciar este servidor";
            case "actor_missing_manage_webhooks" -> "Quem agendou não pode mais gerenciar webhooks no canal";
            case "actor_missing_mention_everyone" -> "Quem agendou não pode mais notificar todos no canal";
            case "discord_uncertain" -> "O Discord não confirmou o envio; confira o canal antes de repetir";
            default -> CoddyWebhookClient.describe(code);
        };
    }

    private ScheduleRow require(GuildActor actor, long id) {
        return store.findSchedule(actor.guild(), id).orElseThrow(() -> notFound("Agendamento não encontrado"));
    }

    private void audit(GuildActor actor, String action, String type, long id, String name) {
        actors.audit(actor, action, type, String.valueOf(id),
            name == null ? Map.of("guildId", actor.guildId()) : Map.of("guildId", actor.guildId(), "name", name));
    }

    private WebhookMessageRequest read(String value) {
        try {
            return json.readValue(value, WebhookMessageRequest.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored webhook message", ex);
        }
    }

    private String write(WebhookMessageRequest message) {
        try {
            return json.writeValueAsString(message);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Webhook message", ex);
        }
    }

    private static String name(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.length() > 80) throw invalid("Dê um nome de 1 a 80 caracteres");
        return value;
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
