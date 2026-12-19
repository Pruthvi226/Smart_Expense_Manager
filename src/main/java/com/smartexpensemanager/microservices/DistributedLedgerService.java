package com.smartexpensemanager.microservices;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The identity service owns real user profiles and credentials. The ledger keeps only an
 * opaque subject ID and synthetic, unusable credentials to satisfy legacy foreign keys.
 */
@Service
public class DistributedLedgerService {
    private final JdbcTemplate jdbc;
    public DistributedLedgerService(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    private boolean lockSubject(long id) {
        jdbc.update("INSERT INTO distributed_ledger_actors(user_id,deleted) VALUES (?,FALSE) ON DUPLICATE KEY UPDATE user_id=user_id",id);
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT deleted FROM distributed_ledger_actors WHERE user_id=? FOR UPDATE",Boolean.class,id));
    }

    @Transactional
    public boolean ensureActor(long id) {
        if (id<=0 || lockSubject(id)) return false;
        jdbc.update("INSERT INTO users(id,name,email,password,role,failed_login_attempts,account_non_locked,totp_enabled,version,created_at) " +
                "VALUES (?,'Ledger subject',?,'!','USER',0,TRUE,FALSE,0,CURRENT_TIMESTAMP) ON DUPLICATE KEY UPDATE id=id",
                id,"actor-"+id+"@ledger.invalid");
        return true;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> export(long id) {
        var archive=new LinkedHashMap<String,Object>();
        for (var entry: Map.ofEntries(
                Map.entry("expenses","expenses"), Map.entry("incomes","incomes"), Map.entry("budgets","budgets"),
                Map.entry("accounts","accounts"), Map.entry("goals","financial_goals"), Map.entry("recurringTransactions","recurring_transactions"),
                Map.entry("transfers","account_transfers"), Map.entry("goalContributions","goal_contributions"),
                Map.entry("recurringExecutions","recurring_executions"), Map.entry("categories","categories")).entrySet()) {
            archive.put(entry.getKey(),jdbc.queryForList("SELECT * FROM "+entry.getValue()+" WHERE user_id=?",id));
        }
        return archive;
    }

    // Replay-safe deletion. The durable tombstone prevents a stale gateway request
    // or repeated identity event from recreating the foreign-key projection.
    @Transactional
    public void delete(long id) {
        if (id<=0) throw new IllegalArgumentException("Invalid subject");
        lockSubject(id);
        jdbc.update("UPDATE distributed_ledger_actors SET deleted=TRUE WHERE user_id=?",id);
        for (String table: new String[]{"goal_contributions","recurring_executions","recurring_transactions",
                "account_transfers","financial_goals","accounts","refresh_tokens","idempotency_keys","notifications",
                "audit_logs","budgets","expenses","incomes","categories","microservice_outbox"}) {
            jdbc.update("DELETE FROM "+table+" WHERE user_id=?",id);
        }
        jdbc.update("DELETE FROM users WHERE id=?",id);
    }
}
