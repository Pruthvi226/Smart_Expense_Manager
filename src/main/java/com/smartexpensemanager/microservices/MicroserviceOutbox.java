package com.smartexpensemanager.microservices;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;

@Component
@ConditionalOnProperty(name="app.microservices.enabled", havingValue="true")
public class MicroserviceOutbox {
    private static final Logger log = LoggerFactory.getLogger(MicroserviceOutbox.class);
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final MicroserviceClient client;
    public MicroserviceOutbox(JdbcTemplate db, ObjectMapper mapper, MicroserviceClient client) {
        this.db=db; this.mapper=mapper; this.client=client;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void enqueue(Long user, String type, String title, String message) {
        insert(user, type, title, message);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void deleteUser(Long user) {
        db.update("DELETE FROM microservice_outbox WHERE user_id=?", user);
        insert(user, "USER_DELETED", "", "");
    }

    private void insert(Long user, String type, String title, String message) {
        String id=UUID.randomUUID().toString(), payload;
        try {
            payload=mapper.writeValueAsString(Map.of("eventId", id, "userId", user, "type", type, "title", title, "message", message));
        } catch (Exception e) { throw new IllegalStateException("Cannot serialize outbox event",e); }
        var now=Timestamp.from(Instant.now());
        db.update("INSERT INTO microservice_outbox(id,user_id,payload,created_at,next_attempt_at) VALUES(?,?,?,?,?)",id,user,payload,now,now);
    }

    private record Pending(String id, String payload, int attempts) {}
    @Scheduled(fixedDelayString="${app.microservices.dispatch-ms:2000}")
    public void dispatch() {
        var rows=db.query("SELECT id,payload,attempts FROM microservice_outbox WHERE next_attempt_at<=? ORDER BY created_at,id LIMIT 10",
                (rs,n)->new Pending(rs.getString(1),rs.getString(2),rs.getInt(3)), Timestamp.from(Instant.now()));
        for (var row: rows) {
            try {
                client.deliver(row.payload());
                db.update("DELETE FROM microservice_outbox WHERE id=?",row.id());
            } catch (RemoteServiceException e) {
                int attempts=Math.min(row.attempts()+1, 1000000);
                long delay=Math.min(60L, 1L << Math.min(attempts,6));
                db.update("UPDATE microservice_outbox SET attempts=?,next_attempt_at=? WHERE id=?",attempts,
                        Timestamp.from(Instant.now().plusSeconds(delay)),row.id());
                log.warn("Notification event delivery deferred; attempt {}",attempts);
                // Avoid monopolizing scheduler threads during an outage.
                break;
            }
        }
    }
}
