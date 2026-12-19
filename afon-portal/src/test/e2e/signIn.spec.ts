import { expect, test } from './portal';

test('the sign in link opens the portal', async ({ page, portal }) => {
  await page.goto(portal.signInLink);

  await expect(page).toHaveURL(`${portal.url}/`);
  await expect(page).toHaveTitle('Afon portal');
  await expect(page.getByRole('img', { name: 'Afon' })).toBeVisible();
  await expect(page.locator('summary', { hasText: 'Project stacks' })).toBeVisible();
});

test.describe('without signing in', () => {
  // the browser logs what it is refused
  test.use({ expectedErrors: [/status of 401/] });

  test('a link of another launch says to use the latest one', async ({ page }) => {
    await page.goto('/login?token=wrong');

    await expect(page.locator('body')).toContainText('open the link that it printed when it last started');
  });

  test('the page says to open the sign in link, and shows nothing', async ({ page }) => {
    await page.goto('/');

    await expect(page.getByText('Not signed in: open the sign in link')).toBeVisible();
    await expect(page.getByRole('table')).toHaveCount(0);
  });
});
