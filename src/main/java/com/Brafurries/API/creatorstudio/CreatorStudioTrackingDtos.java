package com.Brafurries.API.creatorstudio;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** How a client follows an order, and what the artist lets them see. */
public final class CreatorStudioTrackingDtos {
    private CreatorStudioTrackingDtos() {}

    public enum StepState { DONE, CURRENT, NEXT }
    public record TrackedStep(String name, StepState state) {}

    /**
     * Everything a client can ever receive about an order. Never add the client's
     * name, description, notes, references or anything about other orders here.
     * Null means the artist does not show it, or there is nothing to show.
     */
    public record OrderView(String title, String artistName, CreatorStudioCommissionDtos.Status status,
                            LocalDate requestedOn, LocalDateTime deliveredAtUtc, String currentStep,
                            List<TrackedStep> steps, LocalDate dueOn, Integer queuePosition) {}

    // The artist's side.
    public record Visibility(boolean showSteps, boolean showDue, boolean showQueue) {}
    public record SaveSharing(boolean showSteps, boolean showDue, boolean showQueue, boolean hiddenFromAccount) {}
    public enum AccountStatus { PENDING, LINKED }
    public record ClientAccount(long id, String name, String username, AccountStatus status) {}
    /** linkToken is only ever returned to the artist who owns the order. */
    public record Sharing(String linkToken, Visibility visibility, boolean hiddenFromAccount,
                          List<ClientAccount> accounts, OrderView preview) {}
    public record AccountRequest(long id, String clientName, long orderId, String name, String username,
                                 LocalDateTime requestedAtUtc) {}

    // The client's side.
    public record LinkRequest(String token) {}
    public enum FollowState { OWN_ORDER, NONE, PENDING, LINKED }
    public record Follow(FollowState state) {}
    public record FollowedArtist(long id, String artistName, AccountStatus status) {}
    /** followId says which artist in the list this order belongs to. */
    public record FollowedOrder(long id, long followId, OrderView order) {}
    public record FollowedOrders(List<FollowedArtist> artists, List<FollowedOrder> orders) {}
}
