package dev.mcagora.market;

import java.util.UUID;

/** 挂单内存快照（浏览用；权威校验在写队列事务内）。status ∈ ACTIVE/SOLD/CANCELLED/EXPIRED。 */
public record ListingView(long id, UUID seller, String sellerName, byte[] itemBytes,
                          String itemName, long unitPriceCents, int quantity,
                          long createdAt, long expireAt) {

    public long totalCents() {
        return unitPriceCents * quantity;
    }
}
