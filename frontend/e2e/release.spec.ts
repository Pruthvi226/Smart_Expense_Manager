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
