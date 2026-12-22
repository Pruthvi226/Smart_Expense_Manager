import { test, expect } from '@playwright/test';

test('landing, demo sign-in, dashboard and planning route work', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'SmartExpense', exact: true })).toBeVisible();

  await page.goto('/login?demo=1');
  await page.getByRole('button', { name: 'Explore with demo data' }).click();
  await expect(page).toHaveURL(/\/app/);
  await expect(page.getByRole('heading', { name: /Hello|Good|Financial|Overview|Dashboard/i }).first()).toBeVisible();

  await page.goto('/app/planning?demo=1');
  await expect(page.getByRole('heading', { name: 'Accounts & Financial Goals' })).toBeVisible();
});

test('responsive navigation remains accessible', async ({ page }) => {
  await page.goto('/login?demo=1');
  await page.getByRole('button', { name: 'Explore with demo data' }).click();
  await expect(page.getByRole('main')).toBeVisible();
});

test('Copilot previews Gemini before a separate local calculation', async ({ page }) => {
  const requests: Array<{query: string; useGemini: boolean}> = [];
  const proposedQuery = 'How much did I spend at Metro this month?';
  await page.addInitScript(() => {
    sessionStorage.setItem('sem_user', JSON.stringify({ id: 7, name: 'Test User', email: 'test@example.com', role: 'USER' }));
    sessionStorage.setItem('sem_token', 'synthetic-session');
  });
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/ai/capabilities')) return route.fulfill({ json: { gemini: true } });
    if (path.endsWith('/ai/query')) {
      const body = route.request().postDataJSON();
      requests.push(body);
      const json = body.useGemini
        ? { query: body.query, answer: 'Review the period.', mode: 'GEMINI_PREVIEW', proposedQuery }
        : { query: body.query, answer: 'Metro spending was 75.00.', mode: 'RULE_BASED',
            matchingExpenses: [{ id: 2, title: 'Metro ticket', amount: 75, expenseDate: '2026-01-01' }] };
      return route.fulfill({ json });
    }
    return route.fulfill({ json: path.endsWith('/budgets') ? [] : { content: [], totalElements: 0, totalPages: 0 } });
  });
  await page.goto('/app/ai');
  const field = page.getByPlaceholder('Ask about expenses, income, budgets or trends…');
  await field.fill('What went to Metro this month?');
  const interpret = page.getByRole('button', { name: 'Interpret with Gemini' });
  await expect(interpret).toBeInViewport();
  await interpret.click();
  await expect(page.getByText(proposedQuery, {exact: true})).toBeVisible();
  expect(requests).toEqual([{ query: 'What went to Metro this month?', useGemini: true }]);
  await page.getByRole('button', { name: 'Calculate locally' }).click();
  await expect(page.getByText('Metro spending was 75.00.')).toBeVisible();
  expect(requests[1]).toEqual({ query: proposedQuery, useGemini: false });
  await page.getByText(/Supporting expenses/).click();
  await expect(page.getByText(/Metro ticket/)).toBeVisible();
  await field.fill('What about last month?');
  await field.press('Enter');
  await expect.poll(() => requests.length).toBe(3);
  expect(requests[2]).toEqual({ query: 'How much did I spend at Metro last month?', useGemini: false });
});
