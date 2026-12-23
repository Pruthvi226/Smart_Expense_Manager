package com.smartexpensemanager.kafka;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "event_outbox")
public class OutboxEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(nullable = false, unique = true, length = 36)
    String eventId = UUID.randomUUID().toString();
    @Column(nullable = false, length = 100)
    String topic;
    @Column(nullable = false, length = 64)
    String messageKey;
    @Column(nullable = false, columnDefinition = "TEXT")
    String payload;
    @Column(nullable = false)
    Instant availableAt = Instant.now();
    @Column(nullable = false)
    int attempts;

    protected OutboxEvent() {}

    OutboxEvent(String topic, String messageKey, String payload) {
        this.topic = topic;
        this.messageKey = messageKey;
        this.payload = payload;
    }
}
