package com.Brafurries.API.user;

import com.Brafurries.API.common.BotBaseUrlNormalizer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Coddy executes the Discord effects. A 4xx means nothing happened; a 503 means
 * the outcome is unknown, so callers must never retry a mutation automatically.
 */
abstract class CoddyOperationClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(CoddyOperationClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    final RestClient http;
    final String baseUrl;
    private final String token;

    CoddyOperationClient(RestClient http, String baseUrl, String token) {
        this.http = http;
        this.baseUrl = BotBaseUrlNormalizer.normalize(baseUrl);
        this.token = token;
    }

    static RestClient http(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(Math.max(connectTimeoutMs, 1)));
        factory.setReadTimeout(Duration.ofMillis(Math.max(readTimeoutMs, 1)));
        return RestClient.builder().requestFactory(factory).build();
    }

    <T> T call(String operation, RestClient.RequestHeadersSpec<?> request, Class<T> type) {
        if (token == null || token.isBlank()) {
            throw error(HttpStatus.SERVICE_UNAVAILABLE, "coddy_auth_missing", "Autenticação interna do Coddy indisponível");
        }
        try {
            T body = request.headers(headers -> headers.setBearerAuth(token)).retrieve().body(type);
            if (body == null) throw uncertain();
            return body;
        } catch (RestClientResponseException ex) {
            // Only status and operation are logged: never tokens, URLs or bodies.
            LOGGER.warn("Coddy operation {} failed with HTTP {}", operation, ex.getStatusCode().value());
            throw translate(errorCode(ex));
        } catch (RestClientException ex) {
            LOGGER.warn("Coddy operation {} failed: {}", operation, ex.getClass().getSimpleName());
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
            case "bot_cannot_send" -> error(HttpStatus.CONFLICT, code,
                "O Coddy precisa ver o canal, enviar mensagens e inserir links nele");
            case "actor_cannot_send" -> error(HttpStatus.FORBIDDEN, code,
                "Você precisa poder enviar mensagens neste canal do Discord");
            case "raffle_not_found", "invalid_raffle_state", "invalid_raffle_request" -> error(HttpStatus.CONFLICT, code,
                "O sorteio mudou; atualize a página e tente de novo");
            case "form_not_found", "response_not_found", "invalid_form_state" -> error(HttpStatus.CONFLICT, code,
                "O formulário mudou; atualize a página e tente de novo");
            case "role_not_grantable" -> error(HttpStatus.CONFLICT, code,
                "O Coddy não pode dar este cargo; ele pode ter sido excluído, ser da equipe ou ter ganhado permissões administrativas");
            case "member_not_found" -> error(HttpStatus.NOT_FOUND, code, "A pessoa não está mais no servidor");
            case "dm_closed" -> error(HttpStatus.CONFLICT, code, "A pessoa não recebe mensagens diretas do Coddy");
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
