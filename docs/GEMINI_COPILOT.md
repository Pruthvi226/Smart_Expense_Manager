# Gemini for Smart Expense Manager

Gemini is an optional question interpreter in the distributed gateway. The authenticated Java ledger calculates every displayed amount. The original single-container deployment and demo workspace do not call Google.

## Enable on a separate staging host

Start the [distributed stack](DISTRIBUTED_PLATFORM.md#disposable-staging) from this revision first. A fresh build of the frontend, gateway and ledger is necessary when upgrading older images. The shared 2 GB AWS server is outside this setup.

1. Create a dedicated [Google AI Studio API key](https://aistudio.google.com/apikey) for this application. Check the project's model access, billing and quota before using it. Keep the key separate from Scientia.
2. From a Bash terminal at the project root, run the following block. It prompts without echoing the key. Only the gateway container is recreated. The variable lives in the subshell and the running container configuration, so Docker administrators can read it. Do not share Docker inspect output.

```bash
(
  set -eu
  set +x
  read -rsp 'Dedicated Gemini API key: ' GEMINI_API_KEY
  printf '\n'
  test -n "$GEMINI_API_KEY"
  export GEMINI_API_KEY
  docker compose --env-file .env.distributed -f compose.distributed.yml up -d --no-deps --wait gateway
)
```

3. To verify provider access, explicitly run this command. It sends one synthetic question to Google, may consume quota and never reads account data. A pass requires the exact expected title and date filter. It never prints the key or raw provider response.

```bash
docker compose --env-file .env.distributed -f compose.distributed.yml exec -T gateway python -m gemini_copilot --smoke-test
```

4. Sign in to the gateway web app, open `/app/ai`, and enter “What went to Metro in the last 7 days?” Choose **Interpret with Gemini**. Review the proposed question. Choose **Calculate locally** only when the merchant, period and metric are correct. Wrong interpretation? Edit the original question and use the regular Send button. Titles are matched against recorded expense titles, so use a merchant name present in a title.

The default model is [gemini-3.1-flash-lite](https://ai.google.dev/gemini-api/docs/models/gemini-3.1-flash-lite). A compatible `GEMINI_MODEL` can be set in the gateway environment. The gateway requires outbound HTTPS to `generativelanguage.googleapis.com`. Local readiness does not check external model access.

The terminal setup does not persist the key in any project file. A later Compose recreation without a key returns to local operation. For repeat deployments inject the key from your deployment secret manager. Never put it in a Vite variable, image, GitHub commit, browser storage or chat.

To disable Gemini and retain the ledger, run the following command.

```bash
GEMINI_API_KEY='' docker compose --env-file .env.distributed -f compose.distributed.yml up -d --no-deps --wait gateway
```

## Data handling and limits

- Ordinary Send, keyboard Enter, quick questions and follow-up calculations run locally. A follow-up such as “What about last month?” can reuse a simple query in the active conversation. There is no cross-account or persistent conversation memory.
- **Interpret with Gemini** sends the current typed question and a fixed schema and instructions to Google. Do not include secrets or private financial details. Obvious sensitive strings are blocked on a best-effort basis. Text in the question can itself contain private data. No transaction rows, history, user identifiers from the session or authentication headers are appended.
- The provider can only propose an allowlisted intent, period and filter, with a subject drawn verbatim from the question. The gateway returns a preview. The model cannot send SQL, request tools, read the ledger, or perform writes. A separate authenticated local request supplies the calculation.
- Up to five requests per authenticated user per fixed minute, twenty per gateway process over sixty seconds, and three concurrent provider calls. These in-memory controls reset on restart. Use provider-side quotas to control overall consumption.
- Missing key, quota exhaustion, rejected output or timeouts fall back to the original local question. Some questions require rephrasing. A provider outage does not disable financial operations.

## Try these questions

| Question | Local behaviour |
|---|---|
| Explain statistics | Income, expenses, net cash flow, savings rate when income is positive and leading categories |
| How much did I spend on groceries? | Category or matching expense titles, without grouping all dining into groceries |
| How much did I spend at Metro in the last 7 days? | Whole-word title filter, inclusive rolling seven-day window |
| What about last month? | Reuses a simple previous local question within the active chat |
| Compare my income with last month | Income totals for comparable elapsed days |
| Compare my expenses in September and November 2025 | Two specific recorded months |
| Predict next month's total expenses | Mean of three completed months, or an insufficient-history message |

The local parser supports a bounded English vocabulary. Arbitrary date intervals, account balances, category forecasts and general financial advice remain outside its scope. Inspect the period and supporting records. The 150-example regression matrix uses ten task templates across fifteen calendar months. It checks local calculations, not live Gemini accuracy.
