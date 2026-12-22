import { test, expect } from '../fixtures/test'
import * as data from '../fixtures/data'
import type { Request } from '@playwright/test'

/**
 * The desktop app's AI: Ollama and the models with buttons and real sizes.
 * Nothing downloads without "Set up AI".
 */
const desktop = { ...data.setupReady, install: 'desktop' as const }

test.describe('Set up AI (desktop app)', () => {
  test('Today asks once, with what it would download and how big it is', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    await page.goto('/')
    const card = page.getByRole('region', { name: 'Set up AI on this PC' })
    await expect(card).toContainText('Ollama')
    await expect(card).toContainText('1.8 GB')
    await expect(card).toContainText('qwen3:4b-instruct')
    await expect(card).toContainText('2.5 GB')
    await expect(card).toContainText('praxis-grid-2b-r3')
    await expect(card).toContainText('5.6 GB to download')
    await expect(card).toContainText('Engine analysis, sync and drills work without them')
    await expect(card.getByRole('button', { name: 'Set up AI' })).toBeEnabled()
    await expect(card).not.toContainText('ollama pull')
    expect(api.requestsMatching(/\/api\/setup\/ai\/start/)).toHaveLength(0)
  })

  test('Later and Not on this PC are remembered by the app, and the card goes', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    let plan = data.aiNeeded
    const chosen: string[] = []
    api.set('/api/setup/ai/choice', (req: Request) => {
      const c = req.postDataJSON().choice
      chosen.push(c)
      plan = { ...data.aiNeeded, choice: c === 'later' ? 'LATER' : 'NEVER', state: c === 'never' ? 'off' : 'needed' }
      return { status: 200, body: plan }
    })
    api.set('/api/setup/ai', () => ({ status: 200, body: plan }))
    await page.goto('/')
    const card = page.getByRole('region', { name: 'Set up AI on this PC' })
    await card.getByRole('button', { name: 'Later' }).click()
    await expect(card).toHaveCount(0)
    expect(chosen).toEqual(['later'])

    plan = data.aiNeeded
    await page.reload()
    await page.getByRole('region', { name: 'Set up AI on this PC' }).getByRole('button', { name: 'Not on this PC' }).click()
    await expect(page.getByRole('region', { name: 'Set up AI on this PC' })).toHaveCount(0)
    expect(chosen).toEqual(['later', 'never'])
  })

  test('Set up AI starts the downloads and shows a bar per download', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    let plan = data.aiNeeded
    api.set('/api/setup/ai/start', () => {
      plan = data.aiWorking
      return { status: 202, body: plan }
    })
    api.set('/api/setup/ai', () => ({ status: 200, body: plan }))
    await page.goto('/')
    await page.getByRole('button', { name: 'Set up AI' }).click()
    const card = page.getByRole('region', { name: 'Setting up AI' })
    await expect(card).toContainText('You can go on using Praxis meanwhile')
    await expect(card.getByRole('progressbar', { name: 'qwen3:4b-instruct download' })).toHaveAttribute('aria-valuenow', '50')
    await expect(card).toContainText('1.3 / 2.5 GB')
    await expect(card).toContainText('queued')
  })

  test('with too little free space it says so and does not start', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    api.json('/api/setup/ai', { ...data.aiNeeded, free_bytes: 6_000_000_000 })
    await page.goto('/')
    const card = page.getByRole('region', { name: 'Set up AI on this PC' })
    await expect(card.getByRole('alert')).toContainText('Not enough free space')
    await expect(card.getByRole('button', { name: 'Set up AI' })).toBeDisabled()
  })

  test('Settings removes Praxis\'s own AI files after asking', async ({ page, api }) => {
    api.json('/api/setup/status', desktop)
    let plan = data.aiReadyPrivate
    let removed = 0
    api.set('/api/setup/ai/remove', () => {
      removed++
      plan = data.aiNeeded
      return { status: 200, body: { removed: true } }
    })
    api.set('/api/setup/ai', () => ({ status: 200, body: plan }))
    await page.goto('/settings')
    const ai = page.getByRole('region', { name: 'AI on this PC' })
    await expect(ai).toContainText("Ready: Praxis's own copy of Ollama, version 0.40.25")
    await ai.getByRole('button', { name: 'Remove AI files (5.9 GB)' }).click()
    await expect(ai.getByRole('group', { name: 'Confirm removing AI files' })).toContainText('An Ollama you installed yourself is not touched')
    await ai.getByRole('button', { name: 'Remove', exact: true }).click()
    await expect(ai.getByRole('button', { name: 'Set up AI' })).toBeVisible()
    expect(removed).toBe(1)
  })

  test('the Docker and dev installs never show it', async ({ page, api }) => {
    await page.goto('/')
    await expect(page.getByRole('region', { name: /Set up AI/ })).toHaveCount(0)
    expect(api.requestsMatching(/\/api\/setup\/ai/)).toHaveLength(0)
  })
})
