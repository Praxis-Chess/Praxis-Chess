import { test, expect } from '../fixtures/test'
import * as data from '../fixtures/data'
import type { Page } from '@playwright/test'

/** Errors in the page reach the app's log, and the desktop app opens the logs folder. */
const desktop = { ...data.setupReady, install: 'desktop' as const }

type Entry = { kind: string; message: string; stack: string | null; page: string; sample: boolean }

function logged(page: Page): Entry[] {
  const entries: Entry[] = []
  page.on('request', r => { if (r.url().endsWith('/api/client-log')) entries.push(r.postDataJSON() as Entry) })
  return entries
}

test.describe('The log of page errors', () => {
  test('a page that cannot be drawn is logged once, with where it happened', async ({ page, api }) => {
    const entries = logged(page)
    api.json('/api/backups', [])   // not what Settings expects: drawing it throws
    await page.goto('/settings?private=1')
    await expect(page.getByRole('alert')).toContainText('This page could not be shown')
    await expect.poll(() => entries.length).toBeGreaterThan(0)
    await page.waitForTimeout(300)
    expect(entries).toHaveLength(1)
    expect(entries[0]).toMatchObject({ page: '/settings', sample: false })
    expect(entries[0].message).toContain('slice')
    expect(entries[0].stack).toBeTruthy()
    expect(JSON.stringify(entries[0])).not.toContain('private=1')
  })

  test('any other uncaught error is logged, also in the sample; the browser\'s own notices are not', async ({ page }) => {
    const entries = logged(page)
    await page.addInitScript(() => localStorage.setItem('praxis.sample', '1'))
    await page.goto('/')
    await expect(page.getByRole('status', { name: 'Sample games' })).toBeVisible()
    await page.evaluate(() => {
      setTimeout(() => { throw new Error('ResizeObserver loop completed with undelivered notifications.') })
      void Promise.reject(new DOMException('stopped', 'AbortError'))
      void Promise.reject(new Error('nobody waited for this'))
      setTimeout(() => { throw new Error('thrown in a timer') })
    })
    await expect.poll(() => entries.map(e => e.message).sort()).toEqual(['nobody waited for this', 'thrown in a timer'])
    expect(entries.every(e => e.kind === 'script' && e.sample)).toBe(true)
  })
})

test.describe('Settings → Logs (desktop app)', () => {
  test('opens the folder, and says why when it could not', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    api.json('/api/setup/logs/open', { opened: true })
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Logs' })
    await expect(card).toContainText('The logs stay on this computer')
    const asked = page.waitForRequest(r => r.url().endsWith('/api/setup/logs/open') && r.method() === 'POST')
    await card.getByRole('button', { name: 'Open logs folder' }).click()
    await asked
    await expect(card.getByRole('alert')).toHaveCount(0)

    api.fail('/api/setup/logs/open', 404, 'The logs folder was not found')
    await card.getByRole('button', { name: 'Open logs folder' }).click()
    await expect(card.getByRole('alert')).toHaveText('The logs folder was not found')
  })

  test('is not shown outside the desktop app', async ({ page }) => {
    await page.goto('/settings')
    await expect(page.getByRole('heading', { name: 'Backups' })).toBeVisible()
    await expect(page.getByRole('region', { name: 'Logs' })).toHaveCount(0)
  })
})
