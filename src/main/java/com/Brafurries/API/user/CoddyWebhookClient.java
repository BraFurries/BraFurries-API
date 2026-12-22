package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.GuildWebhookDtos.*;

import com.Brafurries.API.common.BotBaseUrlNormalizer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Coddy executes the Discord effects. A 4xx means nothing happened; a 503 means
 * the outcome is unknown, so callers must never retry a mutation automatically.
 */
@Component
public class CoddyWebhookClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(CoddyWebhookClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final RestClient http;
    private final String baseUrl;
    private final String token;

    @Autowired
    public CoddyWebhookClient(
        @Value("${app.bot.base-url:http://127.0.0.1:18088}") String baseUrl,
        @Value("${app.bot.status-token:}") String token,
        @Value("${app.bot.connect-timeout-ms:2000}") int connectTimeoutMs,
        @Value("${app.bot.operation-timeout-ms:30000}") int operationTimeoutMs
    ) {
        this(RestClient.builder().requestFactory(factory(connectTimeoutMs, operationTimeoutMs)).build(),
            baseUrl, token);
    }

    CoddyWebhookClient(RestClient http, String baseUrl, String token) {
        this.http = http;
        this.baseUrl = BotBaseUrlNormalizer.normalize(baseUrl);
        this.token = token;
    }

    private static SimpleClientHttpRequestFactory factory(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(Math.max(connectTimeoutMs, 1)));
        factory.setReadTimeout(Duration.ofMillis(Math.max(readTimeoutMs, 1)));
        return factory;
    }

    public WebhooksState list(String guildId, Long actorId) {
        return call("list", http.get()
            .uri(baseUrl + "/guilds/{guildId}/webhooks/{actorId}", guildId, actorId), WebhooksState.class);
    }

    public Webhook create(String guildId, Long actorId, CreateWebhookRequest request) {
        return call("create", http.post()
            .uri(baseUrl + "/guilds/{guildId}/webhooks/{actorId}", guildId, actorId)
            .body(request), Webhook.class);
    }

    public Webhook delete(String guildId, Long actorId, String webhookId) {
        return call("delete", http.delete()
            .uri(baseUrl + "/guilds/{guildId}/webhooks/{webhookId}/{actorId}", guildId, webhookId, actorId),
            Webhook.class);
    }

    public WebhookDelivery send(String guildId, Long actorId, String webhookId, WebhookMessageRequest request) {
        return call("send", http.post()
            .uri(baseUrl + "/guilds/{guildId}/webhooks/{webhookId}/messages/{actorId}", guildId, webhookId, actorId)
            .body(request), WebhookDelivery.class);
    }

    public SentMessage readMessage(String guildId, Long actorId, String channelId, String messageId) {
        return call("message.read", http.get()
            .uri(baseUrl + "/guilds/{guildId}/webhook-messages/{channelId}/{messageId}/{actorId}",
                guildId, channelId, messageId, actorId), SentMessage.class);
    }

    public SentMessage editMessage(String guildId, Long actorId, String channelId, String messageId,
                                   WebhookMessageRequest request) {
        return call("message.edit", http.put()
            .uri(baseUrl + "/guilds/{guildId}/webhook-messages/{channelId}/{messageId}/{actorId}",
                guildId, channelId, messageId, actorId)
            .body(request), SentMessage.class);
    }

    private <T> T call(String operation, RestClient.RequestHeadersSpec<?> request, Class<T> type) {
        if (token == null || token.isBlank()) {
            throw error(HttpStatus.SERVICE_UNAVAILABLE, "coddy_auth_missing", "Autenticação interna do Coddy indisponível");
        }
        try {
            T body = request.headers(headers -> headers.setBearerAuth(token)).retrieve().body(type);
            if (body == null) throw uncertain();
            return body;
        } catch (RestClientResponseException ex) {
            // Only status and operation are logged: never tokens, URLs or bodies.
            LOGGER.warn("Coddy webhook operation {} failed with HTTP {}", operation, ex.getStatusCode().value());
            throw translate(errorCode(ex));
        } catch (RestClientException ex) {
            LOGGER.warn("Coddy webhook operation {} failed: {}", operation, ex.getClass().getSimpleName());
            throw uncertain();
        }
    }

    private static String errorCode(RestClientResponseException ex) {
        try {
            return JSON.readTree(ex.getResponseBodyAsString()).path("error").asText("");
        } catch (JsonProcessingException ignored) {
            return "";
        }
    }

    private static GuildOperationException translate(String code) {
        return switch (code) {
            case "guild_access_denied" -> error(HttpStatus.FORBIDDEN, code, "Sem permissão para gerenciar este servidor");
            case "actor_missing_manage_webhooks" -> error(HttpStatus.FORBIDDEN, code,
                "Você precisa da permissão Gerenciar Webhooks neste canal do Discord");
            case "actor_missing_mention_everyone" -> error(HttpStatus.FORBIDDEN, code,
                "Você precisa da permissão de mencionar todos neste canal do Discord para notificar pessoas");
            case "bot_missing_manage_webhooks" -> error(HttpStatus.CONFLICT, code,
                "O Coddy precisa da permissão Gerenciar Webhooks neste canal do Discord");
            case "guild_not_found" -> error(HttpStatus.NOT_FOUND, code, "Servidor não encontrado no Coddy");
            case "channel_not_found" -> error(HttpStatus.NOT_FOUND, code, "Canal não encontrado no servidor");
            case "webhook_not_found" -> error(HttpStatus.NOT_FOUND, code,
                "Webhook não encontrado; ele pode ter sido excluído no Discord");
            case "channel_webhook_limit" -> error(HttpStatus.CONFLICT, code,
                "Este canal atingiu o limite de webhooks do Discord");
            case "discord_rate_limited" -> error(HttpStatus.CONFLICT, code,
                "O Discord limitou os envios; aguarde um pouco e tente novamente");
            case "invalid_webhook_name" -> error(HttpStatus.UNPROCESSABLE_ENTITY, code,
                "Nome inválido: use de 1 a 80 caracteres, sem as palavras Discord ou Clyde");
            case "invalid_avatar" -> error(HttpStatus.UNPROCESSABLE_ENTITY, code, "Imagem inválida: use PNG, JPEG ou GIF");
            case "invalid_url" -> error(HttpStatus.UNPROCESSABLE_ENTITY, code, "Os links precisam começar com http:// ou https://");
            case "invalid_message", "invalid_embed", "invalid_identifier", "invalid_webhook", "discord_rejected" -> error(HttpStatus.UNPROCESSABLE_ENTITY, code, "O Discord não aceitou estes dados; revise os textos e links");
            case "message_not_found" -> error(HttpStatus.NOT_FOUND, code,
                "Mensagem não encontrada; só dá para editar mensagens enviadas pelos webhooks do Coddy");
            // Coddy answered before touching Discord.
            case "bot_not_ready" -> error(HttpStatus.SERVICE_UNAVAILABLE, code,
                "O Coddy está iniciando; tente de novo em instantes");
            default -> uncertain();
        };
    }

    /** User-facing text for a stored error code. */
    static String describe(String code) {
        return translate(code).getReason();
    }

    private static GuildOperationException uncertain() {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "discord_uncertain",
            "Não foi possível confirmar a operação com o Coddy; confira no Discord antes de repetir");
    }

    private static GuildOperationException error(HttpStatus status, String code, String message) {
        return new GuildOperationException(status, code, message);
    }
}
