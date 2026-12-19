package com.smartexpensemanager.microservices;

import com.smartexpensemanager.event.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import java.util.Locale;

@Component
@ConditionalOnProperty(name="app.microservices.enabled", havingValue="true")
public class OutboxEventListener {
    private final MicroserviceOutbox outbox;
    public OutboxEventListener(MicroserviceOutbox outbox) { this.outbox=outbox; }
    @EventListener
    public void welcome(UserRegisteredEvent e) {
        outbox.enqueue(e.getUserId(),"WELCOME","Welcome to Smart Expense Manager!",
                "Start by creating budgets and logging your expenses.");
    }
    @EventListener
    public void expense(ExpenseCreatedEvent e) {
        if (e.getAmount()!=null && e.getAmount()>=5000) {
            outbox.enqueue(e.getUserId(),"LARGE_EXPENSE","Large Expense Recorded",
                    String.format(Locale.ROOT,"A large expense of %.2f was recorded (workspace currency).",e.getAmount()));
        }
    }
    @EventListener
    public void budget(BudgetExceededEvent e) {
        outbox.enqueue(e.getUserId(),"BUDGET_ALERT","Budget Exceeded Alert",
                String.format(Locale.ROOT,"Spending %.2f exceeded your budget %.2f for %d/%d (workspace currency).",
                        e.getSpentAmount(),e.getLimitAmount(),e.getMonth(),e.getYear()));
    }
}
