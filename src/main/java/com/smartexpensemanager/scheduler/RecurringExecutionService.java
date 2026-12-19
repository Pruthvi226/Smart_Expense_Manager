package com.smartexpensemanager.scheduler;

import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RecurringExecutionService {
    private final JdbcTemplate db;
    public RecurringExecutionService(JdbcTemplate db) { this.db=db; }

    /** One transaction per due occurrence: lock, check, post, journal, advance. */
    @Transactional
    public void execute(long recurringId, LocalDate today) {
        var candidates=db.queryForList("SELECT id,user_id,name,type,amount,category,next_run_date,frequency FROM recurring_transactions WHERE id=? AND active=TRUE AND next_run_date<=? FOR UPDATE",recurringId,today);
        if (candidates.isEmpty()) return;
        var row=candidates.get(0);
        long uid=((Number)row.get("user_id")).longValue();
        LocalDate due=LocalDate.parse(row.get("next_run_date").toString());
        var seen=db.queryForList("SELECT status FROM recurring_executions WHERE recurring_id=? AND execution_date=?",recurringId,due);
        if (!seen.isEmpty()) {
            // Preserve legacy failed records for manual remediation, rather than
            // reposting a historical occurrence whose state cannot be proven.
            return;
        }
        String name=String.valueOf(row.get("name")),category=String.valueOf(row.get("category"));
        BigDecimal amount=(BigDecimal)row.get("amount");
        if ("INCOME".equalsIgnoreCase(String.valueOf(row.get("type")))) {
            db.update("INSERT INTO incomes(source,amount,description,income_date,user_id) VALUES(?,?,?,?,?)",name,amount,"Recurring transaction",due,uid);
        } else {
            db.update("INSERT INTO expenses(title,amount,category,description,expense_date,user_id) VALUES(?,?,?,?,?,?)",name,amount,category,"Recurring transaction",due,uid);
        }
        db.update("INSERT INTO recurring_executions(recurring_id,user_id,execution_date,status) VALUES(?,?,?,'SUCCESS')",recurringId,uid,due);
        LocalDate next=switch(String.valueOf(row.get("frequency")).toUpperCase(java.util.Locale.ROOT)) {
            case "WEEKLY" -> due.plusWeeks(1);
            case "QUARTERLY" -> due.plusMonths(3);
            case "YEARLY" -> due.plusYears(1);
            default -> due.plusMonths(1);
        };
        db.update("UPDATE recurring_transactions SET next_run_date=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",next,recurringId);
    }
}
