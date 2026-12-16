# V3 Database Design

## Existing schema

Flyway V1 creates users, categories, expenses, budgets, incomes, refresh tokens, idempotency records, audit logs and notifications. V2 adds query indexes.

## V3 forward-only migration

V3 adds:

- `accounts`
- `account_transfers`
- `financial_goals`
- `goal_contributions`
- `recurring_transactions`
- `recurring_executions`

## Constraints

All monetary values use `DECIMAL(12,2)`. User ownership is enforced through foreign keys and user-scoped SQL. Account names are unique per user. Transfer idempotency is unique per user/key. Recurring executions are unique per recurring record/date. Composite indexes support account, goal and due-recurring queries.

## Accounting rules

- Transfers debit exactly one source account and credit exactly one destination account.
- Transfers are not inserted into income or expense tables.
- Goal contributions increase `saved_amount` once and only in the goal contribution transaction.
- Recurring income/expense executions create exactly one financial record plus one success execution record.
