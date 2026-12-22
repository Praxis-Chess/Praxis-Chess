import { test, expect } from '../fixtures/test'
import * as data from '../fixtures/data'
import type { Request } from '@playwright/test'

/**
 * Settings → Updates, in the desktop app: a newer version is announced with a link to its
 * release page; nothing downloads or installs by itself, and the daily check can be turned off.
 */
const desktop = { ...data.setupReady, install: 'desktop' as const }

test.describe('Updates (desktop app)', () => {
  test('says when this is the latest version', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Updates' })
    await expect(card).toContainText('This is Praxis Chess 1.6.0. It is the latest version.')
    await expect(card).toContainText('nothing about you or your games is sent')
    await expect(card.getByRole('checkbox', { name: 'Check for new versions once a day' })).toBeChecked()
    await expect(card.getByRole('button', { name: 'Open the release page' })).toHaveCount(0)
  })

  test('announces a newer version and opens its release page', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    api.json('/api/setup/update', data.updateNewer)
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Updates' })
    await expect(card.getByRole('status')).toContainText('Praxis Chess 1.7.0 is out')
    await expect(card).toContainText('keeps your games, settings and backups')
    // the window opens GitHub's release page outside; here window.open is only recorded (the mocked suite stays offline)
    await page.evaluate(() => {
      const w = window as unknown as { opened: string[] }
      w.opened = []
      window.open = (url?: string | URL) => { w.opened.push(String(url)); return null }
    })
    await card.getByRole('button', { name: 'Open the release page' }).click()
    expect(await page.evaluate(() => (window as unknown as { opened: string[] }).opened))
      .toEqual(['https://github.com/Praxis-Chess/Praxis-Chess/releases/tag/v1.7.0'])
  })

  test('the daily check can be turned off, and Check now asks again', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    let status = data.updateCurrent
    const sent: boolean[] = []
    api.set('/api/setup/update/auto', (req: Request) => {
      sent.push(req.postDataJSON().check)
      status = { ...status, check: req.postDataJSON().check }
      return { status: 200, body: status }
    })
    api.set('/api/setup/update/check', () => {
      status = data.updateNewer
      return { status: 200, body: status }
    })
    api.set('/api/setup/update', () => ({ status: 200, body: status }))
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Updates' })
    const box = card.getByRole('checkbox', { name: 'Check for new versions once a day' })
    await box.click()
    await expect(box).not.toBeChecked()
    expect(sent).toEqual([false])
    await card.getByRole('button', { name: 'Check now' }).click()
    await expect(card.getByRole('status')).toContainText('1.7.0 is out')
  })

  test('a failed check says why', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    api.json('/api/setup/update', { ...data.updateCurrent, latest: null, error: 'GitHub could not be reached (timed out)' })
    await page.goto('/settings')
    await expect(page.getByRole('region', { name: 'Updates' })).toContainText('Could not check: GitHub could not be reached (timed out).')
  })

  test('the Docker and dev installs have no Updates card and never ask', async ({ page, api }) => {
    await page.goto('/settings')
    await expect(page.getByRole('heading', { name: 'Backups' })).toBeVisible()
    await expect(page.getByRole('region', { name: 'Updates' })).toHaveCount(0)
    expect(api.requestsMatching(/\/api\/setup\/update/)).toHaveLength(0)
  })
})
