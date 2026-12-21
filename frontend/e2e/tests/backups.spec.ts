import { test, expect } from '../fixtures/test'
import * as data from '../fixtures/data'
import type { Request } from '@playwright/test'

/**
 * Backups. The backup service takes them; the app shows what it has done, asks
 * for one now, and takes one before a re-analysis, which deletes analyses and
 * drill history.
 */

test.describe('Settings → Backups', () => {
  test('shows the last backup, every snapshot and the restore commands', async ({ page }) => {
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Backups' })

    await expect(card).toContainText('Last backup 3 h ago')
    await expect(card).toContainText('3 snapshots')
    await expect(card).toContainText('4.5 MB')
    await expect(card).toContainText('test restore passed 2 days ago')
    // The summary above is always visible; the list is one tap away.
    await expect(card.getByRole('row')).toHaveCount(0)
    await card.getByText(/^Snapshots \(3\)/).click()
    await expect(card.getByRole('row')).toHaveCount(4)
    await expect(card.getByRole('cell', { name: 'before re-analysis' })).toBeVisible()
    await expect(card.getByText('✓ passed')).toHaveCount(1)

    await card.getByText('How to restore').click()
    await expect(card.getByText('docker/backup/restore.sh --dev praxis-20261014-090000.sql.gz', { exact: true }))
      .toBeVisible()
    await expect(card.getByText('docker/backup/restore.sh --dev --side praxis-20261014-090000.sql.gz', { exact: true }))
      .toBeVisible()
  })

  test('Back up now reports the new file, or that nothing changed', async ({ page, api }) => {
    let unchanged = false
    api.set('/api/backups', (req: Request) => req.method() === 'POST'
      ? { status: 200, body: { ok: true, file: unchanged ? 'praxis-20261014-090000.sql.gz' : 'praxis-20261015-120000.sql.gz', unchanged, error: null } }
      : { status: 200, body: data.backups })
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Backups' })

    await card.getByRole('button', { name: 'Back up now' }).click()
    await expect(card.getByRole('status').filter({ hasText: 'Saved' })).toHaveText('Saved praxis-20261015-120000.sql.gz.')

    unchanged = true
    await card.getByRole('button', { name: 'Back up now' }).click()
    await expect(card.getByText(/Nothing has changed since praxis-20261014-090000\.sql\.gz/)).toBeVisible()
    expect(api.requestsMatching(/^\/api\/backups$/).length).toBeGreaterThanOrEqual(3)
  })

  test('the desktop app restores from the list after asking, with no command to copy', async ({ page, api }) => {
    const restored: string[] = []
    api.set('/api/backups/restore', (req: Request) => {
      restored.push(req.postDataJSON().file)
      return { status: 202, body: { file: req.postDataJSON().file, restarting: true } }
    })
    api.json('/api/backups', data.backupsDesktop)
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Backups' })
    await expect(card).not.toContainText('docker')

    await card.getByText(/^Snapshots \(3\)/).click()
    const first = card.getByRole('button', { name: 'Restore praxis-20261014-090000.sql.gz' })
    await first.click()
    const ask = card.getByRole('group', { name: 'Confirm restore' })
    await expect(ask).toContainText('Praxis saves your current data as a snapshot first')
    await ask.getByRole('button', { name: 'Cancel' }).click()
    await expect(ask).toHaveCount(0)
    expect(restored).toEqual([])

    await first.click()
    await card.getByRole('button', { name: 'Restore and restart' }).click()
    await expect(card.getByRole('status').filter({ hasText: 'Restarting' }))
      .toHaveText('Restarting Praxis to restore praxis-20261014-090000.sql.gz…')
    expect(restored).toEqual(['praxis-20261014-090000.sql.gz'])
    await expect(card.getByRole('button', { name: 'Back up now' })).toBeDisabled()

    await card.getByText('How to restore').click()
    await expect(card).toContainText('choose Restore beside one')
  })

  test('the desktop app imports a backup file from a Docker install, and says why when it cannot', async ({ page, api }) => {
    let refuse = true
    let posted = ''
    api.set('/api/backups/import', (req: Request) => {
      posted = req.headers()['content-type'] ?? ''
      return refuse
        ? { status: 409, body: { error: 'This file is not a Praxis backup: it holds no games table.' } }
        : { status: 202, body: { file: 'praxis-20261019-083000.sql.gz', restarting: true } }
    })
    api.json('/api/backups', data.backupsDesktop)
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Backups' })
    const file = { name: 'praxis-20261019-083000.sql.gz', mimeType: 'application/gzip', buffer: Buffer.from([31, 139, 8, 0]) }

    await card.getByLabel('Backup file to import').setInputFiles(file)
    await expect(card.getByRole('group', { name: 'Confirm restore' })).toContainText('praxis-20261019-083000.sql.gz')
    await card.getByRole('button', { name: 'Restore and restart' }).click()
    await expect(card.getByRole('alert')).toHaveText('This file is not a Praxis backup: it holds no games table.')
    expect(posted).toContain('multipart/form-data')

    refuse = false
    await card.getByLabel('Backup file to import').setInputFiles(file)
    await card.getByRole('button', { name: 'Restore and restart' }).click()
    await expect(card.getByRole('status').filter({ hasText: 'Restarting' }))
      .toHaveText('Imported as praxis-20261019-083000.sql.gz. Restarting Praxis to restore it…')
  })

  test('after a restore the desktop app says what it did and how to undo it', async ({ page, api }) => {
    api.json('/api/backups', data.backupsDesktopRestored)
    await page.goto('/settings')
    const notice = page.getByRole('region', { name: 'Backups' }).getByRole('status').first()
    await expect(notice).toContainText('Restored praxis-20261013-090000.sql.gz 1 h ago')
    await expect(notice).toContainText('praxis-20261015-110000.sql.gz: restoring it undoes this')
  })

  test('says how to start the backup service when it is not running', async ({ page, api }) => {
    api.json('/api/backups', data.backupsNotRunning)
    await page.goto('/settings')
    const card = page.getByRole('region', { name: 'Backups' })

    await expect(card).toContainText('No backups yet')
    await expect(card.getByText('docker compose up -d backup')).toBeVisible()
    await expect(card.getByRole('button', { name: 'Back up now' })).toBeDisabled()
  })
})

test.describe('Re-analysis takes a backup first', () => {
  test('when none can be taken, nothing happens until the player chooses to go on', async ({ page, api }) => {
    const sent: string[] = []
    api.set(/^\/api\/analysis\/reanalyze/, (req: Request) => {
      const url = new URL(req.url())
      sent.push(url.search)
      return url.searchParams.get('skip_backup') === 'true'
        ? { status: 200, body: { message: 'Reanalysis queued', games_queued: 12 } }
        : { status: 409, body: { error: 'No backup could be taken first. The backup service is not running.', backup_failed: true } }
    })
    await page.goto('/settings')
    const library = page.getByRole('region', { name: 'Library' })

    await library.getByRole('button', { name: /Re-analyse All/ }).click()
    await library.getByRole('button', { name: 'Yes, re-analyse all' }).click()

    const notice = library.getByRole('alert')
    await expect(notice).toContainText('The backup service is not running.')
    await expect(notice).toContainText('Nothing has been changed.')
    expect(sent).toEqual([''])

    await notice.getByRole('button', { name: 'Re-analyse without a backup' }).click()
    await expect.poll(() => sent).toEqual(['', '?skip_backup=true'])
    await expect(library.getByRole('alert')).toHaveCount(0)
  })
})
