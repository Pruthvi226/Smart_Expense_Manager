# Local Copilot and existing EC2 deployment

This page describes the original AWS monolith. The [distributed gateway](../GEMINI_COPILOT.md) separately supports opt-in Gemini interpretation.

The local Copilot query endpoint calculates recorded expenses, largest transaction/category, income, net cash flow, budget limits, comparable monthly totals and a clearly labeled three-completed-month mean forecast. It does not make paid external API calls or send financial records to a third party. Unsupported questions and insufficient history receive explicit explanations. Query interpretation is rule-based (not a general-purpose LLM); no persistent conversation memory, arbitrary date ranges or category forecasting is promised. Amounts use the workspace's recorded currency units.

The existing lightweight Docker profile (`prod,cloud-free`) works without Redis or Kafka. No schema changes are included in this release. Use an authenticated test account and avoid entering actual financial records into public demos.

## Update the existing EC2 host

After the PR is merged, connect using your existing SSH key. Then:

```bash
cd ~/Smart_Expense_Manager
git status --short
git pull --ff-only origin main
bash deploy/aws/redeploy.sh
```

The script builds and replaces only the app container, checks readiness, and restores the previous image on a failed startup. It intentionally does not change `.env.aws`, Caddy or the persistent MySQL volume. Never run `docker compose down -v` on the deployed database. Back up MySQL before releases, and do not use this image-only rollback for releases that require irreversible database migrations.

Verify public HTTPS and an authenticated test account with a known expense, category, income and budget. Confirm unknown questions report limitations and sparse-history forecasts do not generate fabricated amounts. Review AWS Free plan credits and remaining disk space. The fixed public IP may change after an EC2 stop/start.

Docker build and live API readiness are not evidence of full functionality; verify Copilot's displayed calculations against the recorded test transactions.
