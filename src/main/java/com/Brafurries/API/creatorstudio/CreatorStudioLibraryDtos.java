package com.Brafurries.API.creatorstudio;

import com.Brafurries.API.creatorstudio.CreatorStudioCommissionDtos.Commission;
import java.time.LocalDate;
import java.util.List;

/** Everything here is private to the signed-in artist. */
public final class CreatorStudioLibraryDtos {
    private CreatorStudioLibraryDtos() {}

    /**
     * orderId is the client's latest order: it identifies the client without a name in the URL.
     * accountName is the account that follows this client's orders, if the artist confirmed one.
     */
    public record Client(long orderId, String name, long totalOrders, long openOrders,
                         LocalDate firstRequestedOn, LocalDate lastRequestedOn, String notes,
                         String accountName) {}
    public enum ClientSort { RECENT, FREQUENT }
    public record ClientPage(List<Client> items, int page, int pageSize, long total) {}
    public record ClientOrders(Client client, List<Commission> orders) {}
    public record SaveClientNotes(String notes) {}

    public record ReferenceItem(long id, long commissionId, String commissionTitle, String clientName,
                                String label, String url) {}
    public record ReferencePage(List<ReferenceItem> items, int page, int pageSize, long total) {}

    public record SearchResult(List<Commission> orders, List<Client> clients) {}
}
