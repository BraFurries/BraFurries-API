package com.Brafurries.API.user.dto;

import com.Brafurries.API.user.dto.GuildWebhookDtos.WebhookMessageRequest;
import java.time.Instant;
import java.util.List;

public final class GuildMessageDtos {
    private GuildMessageDtos() {}

    public record MessageTemplate(long id, String name, WebhookMessageRequest message, Instant updatedAt) {}
    public record MessageTemplateRequest(String name, WebhookMessageRequest message) {}

    /**
     * Dates and times are local to America/Sao_Paulo. recurrence: ONCE (localDate), DAILY,
     * WEEKLY (weekdays 1=Monday..7=Sunday) or MONTHLY (dayOfMonth). In a stored message, an embed
     * timestamp only means "show the sending time".
     */
    public record MessageScheduleRequest(String name, String webhookId, WebhookMessageRequest message,
                                         String recurrence, String localDate, String localTime,
                                         List<Integer> weekdays, Integer dayOfMonth) {}
    /** status: ACTIVE, PAUSED or COMPLETED. problem explains a pause or the last failed send. */
    public record MessageSchedule(long id, String name, String webhookId, String channelName,
                                  WebhookMessageRequest message, String recurrence, String localDate,
                                  String localTime, List<Integer> weekdays, Integer dayOfMonth,
                                  String status, Instant nextRunAt, String problem, String ownerName) {}

    /** status: SENDING, SENT, REJECTED, UNCONFIRMED or MISSED. */
    public record MessageDelivery(long id, String label, boolean scheduled, String channelId, String messageId,
                                  String status, String problem, Instant createdAt, String actorName) {}

    public record MessageAutomation(List<MessageTemplate> templates, List<MessageSchedule> schedules,
                                    List<MessageDelivery> deliveries) {}
}
