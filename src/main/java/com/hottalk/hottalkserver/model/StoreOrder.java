package com.hottalk.hottalkserver.model;

import jakarta.persistence.*;

@Entity
@Table(name = "store_order")
public class StoreOrder {
    @Id
    @Column(name = "order_key", length = 270)
    private String key;

    private boolean cancelled;

    public boolean isCancelled() { return cancelled; }
    public void cancel() { cancelled = true; }
}
