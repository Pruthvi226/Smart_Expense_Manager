# V3 Test Report

## Baseline results

- Baseline Maven tests: 24 total, 23 passed, 0 failed, 1 skipped
- V3 Maven tests: 28 total, 27 passed, 0 failed, 1 MySQL-only skipped
- TOTP unit tests: 2 passed
- Frontend unit tests: 8 passed
- Playwright desktop/mobile tests: 4 passed
- Frontend production build: passed
- TypeScript build: passed
- Frontend npm audit: 2 high-severity findings
- V3 backend compile: passed
- V3 frontend production build: passed

## V3 test coverage

Added `FinancialPlanningServiceTest` for insufficient-funds transfer rejection and goal contribution accounting.

## Not yet verified

Live Render restart and public-cloud evidence remain external; local Docker startup and readiness smoke tests passed.
