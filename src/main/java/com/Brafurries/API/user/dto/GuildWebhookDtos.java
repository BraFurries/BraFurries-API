package com.Brafurries.API.user.dto;

import java.util.List;

/** Discord snowflakes stay strings. Webhook tokens and URLs are never part of the contract. */
public final class GuildWebhookDtos {
    private GuildWebhookDtos() {}

    public record Webhook(String id, String name, String channelId, String channelName, String avatarUrl) {}
    public record WebhookChannel(String id, String name, boolean canMentionEveryone) {}
    public record WebhooksState(String guildId, boolean botCanManage,
                                List<WebhookChannel> channels, List<Webhook> webhooks) {}

    /** avatar: optional PNG, JPEG or GIF data URL. */
    public record CreateWebhookRequest(String channelId, String name, String avatar) {}

    public record EmbedField(String name, String value, boolean inline) {}
    public record Embed(String title, String description, String url, Integer color, String timestamp,
                        String authorName, String authorUrl, String authorIconUrl,
                        String footerText, String footerIconUrl,
                        String thumbnailUrl, String imageUrl, List<EmbedField> fields) {}
    public record WebhookMessageRequest(String content, String username, String avatarUrl,
                                        boolean allowMentions, List<Embed> embeds) {}
    public record WebhookDelivery(String webhookId, String channelId, String messageId) {}

    /** A message already published by one of Coddy's webhooks, read live from Discord. */
    public record SentMessage(String webhookId, String channelId, String channelName, String messageId,
                              String authorName, String content, List<Embed> embeds) {}
}
