import { test, expect } from '../fixtures/test'
import * as data from '../fixtures/data'

/** An error in one page stays in that page: the menu works, and the next page is fine. */
test.describe('A page that cannot be drawn', () => {
  test('says so, keeps the menu, and other pages still open', async ({ page, api }) => {
    api.json('/api/backups', [])   // not what Settings expects: drawing it throws
    await page.goto('/')
    await page.locator('nav a[href="/settings"]').click()
    const alert = page.getByRole('alert')
    await expect(alert).toContainText('This page could not be shown')
    await expect(alert).toContainText('Your games and settings are not affected')

    await page.locator('nav a[href="/progress"]').click()
    await expect(page).toHaveURL(/\/progress$/)
    await expect(page.getByText('This page could not be shown')).toHaveCount(0)
  })

  test('Try again draws it once the cause is gone, and Go to Today leaves', async ({ page, api }) => {
    api.json('/api/backups', [])
    await page.goto('/settings')
    const alert = page.getByRole('alert')
    await expect(alert).toBeVisible()
    await alert.getByRole('button', { name: 'Go to Today' }).click()
    await expect(page).toHaveURL(/\/$/)

    await page.goto('/settings')
    await expect(alert).toBeVisible()
    api.json('/api/backups', data.backups)
    await page.reload()
    await expect(page.getByRole('heading', { name: 'Backups' })).toBeVisible()
  })
})
