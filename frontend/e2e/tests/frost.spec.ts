import { test, expect } from '../fixtures/test'
import * as data from '../fixtures/data'

/**
 * Calm refresh, step 3: an Insights chart with too few games waits under frost,
 * saying what opens it, instead of drawing figures too few games stand behind.
 */
test.describe('Insights under frost', () => {
  test('a win-rate chart with no part of the day at 5 games says what opens it', async ({ page, api }) => {
    api.json('/api/insights', { ...data.insights, time_of_day: [
      { label: 'Morning', games: 3, wins: 2, win_pct: 66.7 },
      { label: 'Evening', games: 1, wins: 0, win_pct: 0 },
    ] })
    await page.goto('/insights')
    const locked = page.getByRole('group', { name: 'Not enough games yet' })
    await expect(locked).toHaveCount(1)
    await expect(locked).toContainText('Unlocks at 5 games in one part of the day')
    await expect(locked.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '3')
    // The figures are not under the frost: a shape, never 66.7%.
    expect(await locked.innerHTML()).not.toContain('66.7')
  })

  test('a trend with one analysed game says one more opens it', async ({ page, api }) => {
    api.json('/api/insights', { ...data.insights, accuracy_trend: [data.insights.accuracy_trend[0]] })
    await page.goto('/insights')
    const locked = page.getByRole('group', { name: 'Not enough analysed games yet' })
    await expect(locked).toContainText('Unlocks after 1 more analysed game')
    await expect(locked).toContainText('1 of 2 analysed games')
  })

  test('charts with enough games are drawn, not frosted', async ({ page }) => {
    await page.goto('/insights')
    await expect(page.getByRole('heading', { name: 'Insights' })).toBeAttached()
    await expect(page.locator('.frost')).toHaveCount(0)
  })
})
