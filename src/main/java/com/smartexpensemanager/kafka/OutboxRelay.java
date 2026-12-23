package com.smartexpensemanager.kafka;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "spring.kafka.enabled", havingValue = "true")
public class OutboxRelay {
    private final OutboxRepository outbox;
    private final KafkaTemplate<String, Object> kafka;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;

    public OutboxRelay(OutboxRepository outbox, KafkaTemplate<String, Object> kafka,
                       PlatformTransactionManager manager, ObjectMapper json) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.transaction = new TransactionTemplate(manager);
        this.json = json;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-ms:2000}")
    public void drain() {
        for (int i = 0; i < 25 && !Thread.currentThread().isInterrupted(); i++) {
            Boolean sent = transaction.execute(status -> {
                var next = outbox.findFirstByAvailableAtLessThanEqualOrderByAvailableAtAscIdAsc(Instant.now());
                if (next.isEmpty()) return false;
                var event = next.get();
                try {
                    var payload = json.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                            .readTree(event.payload);
                    var record = new ProducerRecord<String, Object>(event.topic, event.messageKey, payload);
                    record.headers().add("event-id", event.eventId.getBytes(StandardCharsets.UTF_8));
                    kafka.send(record).get(5, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                    event.attempts++;
                    event.availableAt = Instant.now().plusSeconds(1L << Math.min(event.attempts, 9));
                    LoggerFactory.getLogger(OutboxRelay.class).warn("Retrying event {} after attempt {}",
                            event.eventId, event.attempts);
                    return false;
                }
                // A crash after acknowledgement can redeliver the same event-id.
                outbox.delete(event);
                return true;
            });
            if (!Boolean.TRUE.equals(sent)) break;
        }
    }
}
