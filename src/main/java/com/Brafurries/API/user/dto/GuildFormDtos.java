package com.Brafurries.API.user.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class GuildFormDtos {
    private GuildFormDtos() {}

    /** type: SHORT, LONG or CHOICE. The id is assigned by the API and only means something inside one version. */
    public record FormQuestion(String id, String type, String label, String hint, boolean required,
                               List<String> options, Integer maxChoices) {}
    /** submitLimit: NONE, ONCE or COOLDOWN. closesAt is a local America/Sao_Paulo date-time or null. */
    public record FormRequest(String title, String description, String buttonLabel, String channelId,
                              String responsesChannelId, boolean review, boolean notifyDecision, String approvedRoleId,
                              String requiredRoleId, String submitLimit, Integer cooldownHours, String closesAt,
                              List<FormQuestion> questions) {}
    /** status: DRAFT, PUBLISHING, OPEN or CLOSED. problem explains something people should check. */
    public record GuildForm(long id, String title, String description, String buttonLabel, String channelId,
                            String channelName, String messageId, String responsesChannelId, String responsesChannelName,
                            boolean review, boolean notifyDecision, String approvedRoleId, String approvedRoleName,
                            String requiredRoleId, String requiredRoleName, String submitLimit, Integer cooldownHours,
                            Instant closesAt, String status, String problem, List<FormQuestion> questions,
                            int responseCount, int pendingCount, String updatedByName) {}

    public record DecisionRequest(Boolean approve, String reason) {}
    /** status: RECEIVED, PENDING, APPROVED or REJECTED. roleStatus and noticeStatus are NONE when not asked for. */
    public record FormResponse(long id, String personName, String username, List<FormQuestion> questions,
                               Map<String, List<String>> answers, String status, String decisionReason,
                               String decidedByName, Instant decidedAt, String roleStatus, String noticeStatus,
                               String problem, Instant createdAt) {}
    /** next is the cursor for older responses, or null at the end. */
    public record FormResponsePage(List<FormResponse> responses, Long next) {}
}
