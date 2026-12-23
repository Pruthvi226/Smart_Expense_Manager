package com.smartexpensemanager.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartexpensemanager.config.KafkaConfig;
import com.smartexpensemanager.event.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class KafkaProducerService {
    private final ApplicationEventPublisher applicationEventPublisher;
    private final OutboxRepository outbox;
    private final ObjectMapper json;
    private final boolean enabled;

    public KafkaProducerService(ApplicationEventPublisher publisher, OutboxRepository outbox, ObjectMapper json,
                                @org.springframework.beans.factory.annotation.Value("${spring.kafka.enabled:false}") boolean enabled) {
        this.applicationEventPublisher = publisher;
        this.outbox = outbox;
        this.json = json;
        this.enabled = enabled;
    }

    public void publishExpenseCreated(ExpenseCreatedEvent event) {
        applicationEventPublisher.publishEvent(event);
        sendKafkaEvent(KafkaConfig.TOPIC_EXPENSE_EVENTS, String.valueOf(event.getUserId()), event);
    }

    public void publishExpenseUpdated(ExpenseUpdatedEvent event) {
        applicationEventPublisher.publishEvent(event);
        sendKafkaEvent(KafkaConfig.TOPIC_EXPENSE_EVENTS, String.valueOf(event.getUserId()), event);
    }

    public void publishExpenseDeleted(ExpenseDeletedEvent event) {
        applicationEventPublisher.publishEvent(event);
        sendKafkaEvent(KafkaConfig.TOPIC_EXPENSE_EVENTS, String.valueOf(event.getUserId()), event);
    }

    public void publishBudgetExceeded(BudgetExceededEvent event) {
        applicationEventPublisher.publishEvent(event);
        sendKafkaEvent(KafkaConfig.TOPIC_BUDGET_EVENTS, String.valueOf(event.getUserId()), event);
    }

    public void publishUserRegistered(UserRegisteredEvent event) {
        applicationEventPublisher.publishEvent(event);
        sendKafkaEvent(KafkaConfig.TOPIC_USER_EVENTS, String.valueOf(event.getUserId()), event);
    }

    private void sendKafkaEvent(String topic, String key, Object payload) {
        if (!enabled) return;
        try {
            outbox.save(new OutboxEvent(topic, key, json.writeValueAsString(payload)));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialize domain event", ex);
        }
    }
}
