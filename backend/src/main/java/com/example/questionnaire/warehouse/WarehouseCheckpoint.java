package com.example.questionnaire.warehouse;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/** How far the sink has read the event outbox: everything with seq at or below {@code seq} is in the warehouse. */
@Entity
@Table(name = "warehouse_checkpoint")
public class WarehouseCheckpoint {

    public static final String OUTBOX = "outbox";

    @Id
    @Column(length = 32)
    private String id;
    @Column(nullable = false)
    private long seq;
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    protected WarehouseCheckpoint() {
    }

    public WarehouseCheckpoint(String id, long seq) {
        this.id = id;
        this.seq = seq;
        this.updatedAt = LocalDateTime.now();
    }

    public String getId() { return id; }
    public long getSeq() { return seq; }
    public void setSeq(long seq) { this.seq = seq; this.updatedAt = LocalDateTime.now(); }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
