package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;

import com.Brafurries.API.entity.community.CommunityAuditLog;
import com.Brafurries.API.user.GuildActorService.GuildActor;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Webhooks live only in Discord; the API authorizes, validates and audits, and
 * Coddy re-checks the live channel permissions of the person and of the bot.
 */
@Service
public class GuildWebhookService {
    private static final Logger LOGGER = LoggerFactory.getLogger(GuildWebhookService.class);
    private static final int MAX_AVATAR_DATA_URL = 700_000;

    private final GuildManagementAccessService access;
    private final GuildActorService actors;
    private final CoddyWebhookClient coddy;
    private final GuildMessageStore store;

    public GuildWebhookService(GuildManagementAccessService access, GuildActorService actors,
                               CoddyWebhookClient coddy, GuildMessageStore store) {
        this.access = access;
        this.actors = actors;
        this.coddy = coddy;
        this.store = store;
    }

    public WebhooksState list(Authentication auth, String guildId) {
        return coddy.list(guildId, access.authorize(auth, guildId).discordUserId());
    }

    public Webhook create(Authentication auth, String guildId, CreateWebhookRequest request) {
        GuildActor scope = actors.authorize(auth, guildId);
        requireSnowflake(request.channelId());
        String name = webhookName(request.name());
        String avatar = blankToNull(request.avatar());
        if (avatar != null && (avatar.length() > MAX_AVATAR_DATA_URL
            || !avatar.matches("data:image/(png|jpeg|gif);base64,[A-Za-z0-9+/]+={0,2}"))) {
            throw invalid("Imagem inválida: use PNG, JPEG ou GIF de até 512 KB");
        }
        Map<String, Object> metadata = metadata("create", scope);
        metadata.put("channelId", request.channelId());
        metadata.put("name", name);
        return audited(scope, "WEBHOOK_CREATED", metadata, () -> {
            Webhook created = coddy.create(guildId, scope.discordUserId(),
                new CreateWebhookRequest(request.channelId(), name, avatar));
            metadata.put("webhookId", created.id());
            return created;
        });
    }

    public void delete(Authentication auth, String guildId, String webhookId) {
        GuildActor scope = actors.authorize(auth, guildId);
        requireSnowflake(webhookId);
        Map<String, Object> metadata = metadata("delete", scope);
        metadata.put("webhookId", webhookId);
        audited(scope, "WEBHOOK_DELETED", metadata, () -> {
            Webhook deleted = coddy.delete(guildId, scope.discordUserId(), webhookId);
            metadata.put("channelId", deleted.channelId());
            metadata.put("name", deleted.name());
            return deleted;
        });
    }

    public WebhookDelivery send(Authentication auth, String guildId, String webhookId, WebhookMessageRequest request) {
        GuildActor scope = actors.authorize(auth, guildId);
        requireSnowflake(webhookId);
        WebhookMessageRequest message = validated(request);
        return deliver(scope, webhookId, message, store.startDelivery(scope.guild(), null, null, null,
            Long.parseLong(webhookId), scope.user().getId(), "SENDING", null, Instant.now()));
    }

    /** Sends an already validated message and records the outcome of a started delivery. */
    WebhookDelivery deliver(GuildActor scope, String webhookId, WebhookMessageRequest message, long deliveryId) {
        // The content itself is not stored: messageId identifies what was published.
        Map<String, Object> metadata = metadata("send", scope);
        metadata.put("webhookId", webhookId);
        metadata.put("deliveryId", deliveryId);
        metadata.put("embedCount", message.embeds().size());
        metadata.put("allowMentions", message.allowMentions());
        if (message.username() != null) metadata.put("username", message.username());
        WebhookDelivery sent;
        try {
            sent = audited(scope, "WEBHOOK_MESSAGE_SENT", metadata, () -> {
                WebhookDelivery delivery = coddy.send(scope.guildId(), scope.discordUserId(), webhookId, message);
                metadata.put("channelId", delivery.channelId());
                metadata.put("messageId", delivery.messageId());
                return delivery;
            });
        } catch (GuildOperationException ex) {
            finish(deliveryId, ex.rejected() ? "REJECTED" : "UNCONFIRMED", null, ex.code());
            throw ex;
        }
        finish(deliveryId, "SENT", sent, null);
        return sent;
    }

    private void finish(long deliveryId, String status, WebhookDelivery sent, String code) {
        try {
            store.finishDelivery(deliveryId, status, sent == null ? null : Long.valueOf(sent.channelId()),
                sent == null ? null : Long.valueOf(sent.messageId()), code, Instant.now());
        } catch (RuntimeException ex) {
            // The effect is already decided; the row later expires as UNCONFIRMED.
            LOGGER.error("Delivery {} could not be recorded as {}", deliveryId, status, ex);
        }
    }

    public SentMessage readMessage(Authentication auth, String guildId, String channelId, String messageId) {
        requireSnowflake(channelId);
        requireSnowflake(messageId);
        return coddy.readMessage(guildId, access.authorize(auth, guildId).discordUserId(), channelId, messageId);
    }

    /** Name, avatar and mentions belong to the original sending and cannot change. */
    public SentMessage editMessage(Authentication auth, String guildId, String channelId, String messageId,
                                   WebhookMessageRequest request) {
        GuildActor scope = actors.authorize(auth, guildId);
        requireSnowflake(channelId);
        requireSnowflake(messageId);
        WebhookMessageRequest valid = validated(request);
        WebhookMessageRequest message = new WebhookMessageRequest(valid.content(), null, null, false, valid.embeds());
        Map<String, Object> metadata = metadata("edit", scope);
        metadata.put("channelId", channelId);
        metadata.put("messageId", messageId);
        return audited(scope, "WEBHOOK_MESSAGE_EDITED", metadata,
            () -> coddy.editMessage(guildId, scope.discordUserId(), channelId, messageId, message));
    }

    /**
     * Records the attempt before the external effect, so no Discord change can
     * exist without an author even if the process stops halfway.
     */
    private <T> T audited(GuildActor scope, String action, Map<String, Object> metadata, Supplier<T> effect) {
        CommunityAuditLog saved = actors.audit(
            scope, "WEBHOOK_ACTION_UNCONFIRMED", "DISCORD_GUILD", scope.guildId(), metadata);
        T result;
        try {
            result = effect.get();
        } catch (GuildOperationException ex) {
            if (ex.rejected()) settle(saved, "WEBHOOK_ACTION_REJECTED", metadata);
            throw ex;
        }
        settle(saved, action, metadata);
        return result;
    }

    private void settle(CommunityAuditLog audit, String action, Map<String, Object> metadata) {
        try {
            actors.settle(audit, action, metadata);
        } catch (RuntimeException ex) {
            // The effect is already decided; failing here would invite a duplicate.
            LOGGER.error("Webhook audit {} could not be settled as {}", audit.getId(), action, ex);
        }
    }

    private static Map<String, Object> metadata(String operation, GuildActor scope) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("operation", operation);
        metadata.put("guildId", scope.guildId());
        return metadata;
    }

    static WebhookMessageRequest validated(WebhookMessageRequest request) {
        if (request == null) throw invalid("Escreva uma mensagem ou adicione um embed");
        String content = text(request.content(), 2000, "A mensagem");
        List<Embed> source = request.embeds() == null ? List.of() : request.embeds();
        if (source.size() > 10) throw invalid("Use no máximo 10 embeds por mensagem");
        List<Embed> embeds = source.stream().map(GuildWebhookService::embed).toList();
        if (content == null && embeds.isEmpty()) throw invalid("Escreva uma mensagem ou adicione um embed");
        if (embeds.stream().mapToInt(GuildWebhookService::size).sum() > 6000) {
            throw invalid("Os textos dos embeds somam mais de 6000 caracteres");
        }
        String username = blankToNull(request.username());
        return new WebhookMessageRequest(content, username == null ? null : webhookName(username),
            url(request.avatarUrl(), "do avatar"), request.allowMentions(), embeds);
    }

    private static Embed embed(Embed source) {
        if (source == null) throw invalid("Embed inválido");
        String title = text(source.title(), 256, "O título do embed");
        String description = text(source.description(), 4096, "A descrição do embed");
        String author = text(source.authorName(), 256, "O autor do embed");
        String footer = text(source.footerText(), 2048, "O rodapé do embed");
        String link = url(source.url(), "do título");
        String authorUrl = url(source.authorUrl(), "do autor");
        String authorIcon = url(source.authorIconUrl(), "do ícone do autor");
        String footerIcon = url(source.footerIconUrl(), "do ícone do rodapé");
        String thumbnail = url(source.thumbnailUrl(), "da miniatura");
        String image = url(source.imageUrl(), "da imagem");
        List<EmbedField> rawFields = source.fields() == null ? List.of() : source.fields();
        if (rawFields.size() > 25) throw invalid("Use no máximo 25 campos por embed");
        List<EmbedField> fields = rawFields.stream().map(field -> {
            String name = field == null ? null : text(field.name(), 256, "O nome do campo");
            String value = field == null ? null : text(field.value(), 1024, "O valor do campo");
            if (name == null || value == null) throw invalid("Preencha o nome e o valor de cada campo do embed");
            return new EmbedField(name, value, field.inline());
        }).toList();
        if (link != null && title == null) throw invalid("Preencha o título para usar o link do título");
        if (author == null && (authorUrl != null || authorIcon != null)) {
            throw invalid("Preencha o nome do autor para usar o link ou o ícone dele");
        }
        if (footer == null && footerIcon != null) throw invalid("Preencha o rodapé para usar o ícone dele");
        if (title == null && description == null && author == null && footer == null
            && thumbnail == null && image == null && fields.isEmpty()) {
            throw invalid("Preencha ao menos um conteúdo em cada embed");
        }
        if (source.color() != null && (source.color() < 0 || source.color() > 0xFFFFFF)) {
            throw invalid("Cor do embed inválida");
        }
        return new Embed(title, description, link, source.color(), timestamp(source.timestamp()),
            author, authorUrl, authorIcon, footer, footerIcon, thumbnail, image, fields);
    }

    private static int size(Embed embed) {
        return length(embed.title()) + length(embed.description()) + length(embed.authorName())
            + length(embed.footerText())
            + embed.fields().stream().mapToInt(field -> length(field.name()) + length(field.value())).sum();
    }

    private static int length(String value) {
        return value == null ? 0 : value.length();
    }

    private static String timestamp(String raw) {
        String value = blankToNull(raw);
        if (value == null) return null;
        try {
            return OffsetDateTime.parse(value).toString();
        } catch (DateTimeParseException ex) {
            throw invalid("Data do embed inválida");
        }
    }

    private static String text(String raw, int max, String label) {
        String value = blankToNull(raw);
        if (value != null && value.length() > max) {
            throw invalid(label + " pode ter no máximo " + max + " caracteres");
        }
        return value;
    }

    private static String url(String raw, String label) {
        String value = blankToNull(raw);
        if (value == null) return null;
        value = value.trim();
        if (value.length() > 2048 || !value.matches("https?://\\S+")) {
            throw invalid("O link " + label + " precisa começar com http:// ou https://");
        }
        return value;
    }

    private static String webhookName(String raw) {
        String name = raw == null ? "" : raw.trim();
        String lower = name.toLowerCase(Locale.ROOT);
        if (name.isEmpty() || name.length() > 80 || lower.contains("discord") || lower.contains("clyde")) {
            throw invalid("Nome inválido: use de 1 a 80 caracteres, sem as palavras Discord ou Clyde");
        }
        return name;
    }

    static void requireSnowflake(String value) {
        if (value == null || !value.matches("[1-9]\\d{0,18}")) throw invalid("Identificador do Discord inválido");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
