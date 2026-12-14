import type { Page } from '@playwright/test';
import { expect, startPortal, test } from './portal';

/** The table that has the column. */
const table = (page: Page, column: string) => page.getByRole('table').filter({ has: page.getByRole('columnheader', { name: column, exact: true }) });
const projects = (page: Page) => table(page, 'Needs');
const projectStacks = (page: Page) => table(page, 'Role');
/** The row of a table whose first cell begins with the id. */
const row = (rows: ReturnType<typeof table>, id: string) => rows.getByRole('row', { name: new RegExp(`^${id}\\b`) });

test.beforeEach(async ({ page, portal }) => {
  await page.goto(portal.signInLink);
});

test('lists a project for each TRE, with its status and what it needs', async ({ page }) => {
  await expect(projects(page).locator('tbody tr')).toHaveCount(2);
  const cvd = row(projects(page), 'cvd').getByRole('cell');
  await expect(cvd.nth(1)).toHaveText('down');
  await expect(cvd.nth(2).locator('div')).toHaveText(['idp up', 'lon down']);
});

test('names what is needed and has no file as missing, without a link to it', async ({ page }) => {
  const needs = row(projects(page), 'orphan').getByRole('cell').nth(2);

  await expect(needs.locator('div').first()).toHaveText('gone missing');
  await expect(needs.getByRole('button', { name: 'gone' })).toHaveCount(0);
});

test('lists the project stacks in the order that they come up in, an invalid one last', async ({ page }) => {
  const rows = projectStacks(page).locator('tbody tr');

  await expect(rows.locator('td:first-child button')).toHaveText(['idp', 'lon', 'cvd', 'orphan', 'broken']);
  await expect(row(projectStacks(page), 'idp').getByRole('cell')).toContainText(['idp', 'identity', 'aws', 'up']);
  await expect(row(projectStacks(page), 'broken').getByRole('cell')).toContainText(['broken', 'invalid', '', 'unknown']);
});

test('warns of a project stack that is not configured', async ({ page }) => {
  await expect(row(projectStacks(page), 'idp').getByTitle(/it is not configured/)).toContainText('⚠');
});

test('opens the project stack that is chosen', async ({ page }) => {
  await row(projects(page), 'cvd').getByRole('button', { name: 'lon', exact: true }).click();

  await expect(page.getByRole('heading', { level: 2, name: 'lon down' })).toBeVisible();
  await expect(row(projectStacks(page), 'lon')).toHaveClass('selected');
});

test('says when the home has no project stacks', async ({ page }) => {
  const empty = await startPortal({});
  try {
    await page.goto(empty.signInLink);

    await expect(page.getByText('No project stacks in the Afon home.')).toBeVisible();
    await expect(page.getByRole('table')).toHaveCount(0);
  } finally {
    await empty.stop();
  }
});
