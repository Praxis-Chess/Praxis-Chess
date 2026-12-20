import { test, expect } from '../fixtures/test'

/**
 * The drill session — the route with the most state in the app and, until now,
 * no coverage at all. It has a card queue, a reveal step, a four-way rating,
 * a progress counter and a completion screen, and every one of those is a
 * place where a card can be recorded twice, skipped, or lost.
 */

const SESSION = '9c1f0b7a-3d4e-4a21-8f60-1b2c3d4e5f60'

const card = (id: string, over: Partial<Record<string, unknown>> = {}) => ({
  id,
  fen_position: 'r1bqkb1r/pppp1ppp/2n2n2/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4',
  move_played: 'Ng5',
  better_move: 'd2d3',
  severity: 'MISTAKE',
  tactical_motif: 'FORK',
  game_phase: 'OPENING',
  player_color: 'white',
  explanation: 'The knight had nothing to attack there.',
  status: 'REVIEW',
  interval_days: 1,
  due_date: '2026-08-22',
  review_count: 2,
  lapse_count: 0,
  ...over,
})

const session = (over: Partial<Record<string, unknown>> = {}) => ({
  id: SESSION,
  cards_total: 2,
  cards_completed: 0,
  budget_minutes: 12,
  completed: false,
  started_at: '2026-08-22T09:00:00Z',
  completed_at: null,
  ...over,
})

test.describe('Drill session', () => {
  test('shows a card and hides the answer until it is asked for', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1'))

    await page.goto(`/session/${SESSION}`)

    // The prompt names the move that was played, because the drill is about
    // YOUR mistake — not a generic puzzle.
    await expect(page.getByText('Ng5')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Show answer' })).toBeVisible()

    // Revealing before the user asks would destroy the retrieval practice the
    // whole scheduler exists to schedule.
    await expect(page.getByText('d2d3')).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'Good' })).toHaveCount(0)
  })

  // The played move is drawn by default; clicking it in the sentence toggles its arrow.
  test('the move you played is drawn on the board, and clicking it toggles the arrow', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1'))
    await page.goto(`/session/${SESSION}`)

    const arrows = page.locator('[data-board] svg line')
    const played = page.getByRole('button', { name: /^Ng5, the move you played/ })
    await expect(arrows).toHaveCount(1)
    await expect(played).toHaveAttribute('aria-pressed', 'true')
    await played.click()
    await expect(arrows).toHaveCount(0)
    await expect(played).toHaveAttribute('aria-pressed', 'false')
    await played.click()
    await expect(arrows).toHaveCount(1)

    // Once the answer is shown, the better move is drawn beside it.
    await page.getByRole('button', { name: 'Show answer' }).click()
    await expect(arrows).toHaveCount(2)
  })

  // react-chessboard draws the dragged piece with position: fixed. Inside the
  // frosted card it flew off by the card's offset; it must stay under the pointer.
  test('a dragged piece stays under the pointer', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1'))
    await page.goto(`/session/${SESSION}`)
    const from = page.locator('[data-board] [data-square="f3"]')
    const b = (await from.boundingBox())!
    const start = { x: b.x + b.width / 2, y: b.y + b.height / 2 }
    const to = { x: start.x + 90, y: start.y - 120 }
    await page.mouse.move(start.x, start.y)
    await page.mouse.down()
    await page.mouse.move(to.x, to.y, { steps: 8 })
    const ghost = await page.evaluate(() => {
      const fixed = Array.from(document.querySelectorAll<HTMLElement>('body *'))
        .filter(e => getComputedStyle(e).position === 'fixed' && e.querySelector('svg'))
      const svg = fixed.map(e => e.querySelector('svg')!).find(s => s.getBoundingClientRect().width > 10)
      if (!svg) return null
      const r = svg.getBoundingClientRect()
      return { x: r.x + r.width / 2, y: r.y + r.height / 2, size: r.width }
    })
    await page.mouse.up()
    expect(ghost, 'a drag layer is drawn').not.toBeNull()
    expect(Math.abs(ghost!.x - to.x)).toBeLessThan(ghost!.size)
    expect(Math.abs(ghost!.y - to.y)).toBeLessThan(ghost!.size)
  })

  // Calm refresh, step 3: the answer waits under frost, and the frost holds no answer.
  test('the answer waits under frost, holding a shape and never the move', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1'))
    await page.goto(`/session/${SESSION}`)
    const frost = page.getByRole('group', { name: 'The answer, hidden until you ask for it' })
    await expect(frost).toContainText('Try it on the board first')
    // Not in the page at all: blurred text can still be read, and so can the DOM.
    expect(await frost.innerHTML()).not.toContain('d3')
    await expect(page.getByText('The knight had nothing to attack there.')).toHaveCount(0)
    await frost.getByRole('button', { name: 'Show answer' }).click()
    await expect(frost).toHaveCount(0)
    await expect(page.locator('.unfrost')).toContainText('d3')
    await expect(page.getByText('The knight had nothing to attack there.')).toBeVisible()
  })

  // Option 1: a second look by Prax, worked out from the position itself.
  test('"Ask Prax about this position" hands Prax the position and both moves', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1', { game_id: 'a1000000-0000-4000-8000-000000000002', ply: 7 }))
    const asked: string[] = []
    api.set('/api/prax/ask/stream', (req: { postData(): string | null }) => {
      asked.push((JSON.parse(req.postData() ?? '{}') as { question: string }).question)
      return { status: 503 }
    })
    await page.goto(`/session/${SESSION}`)
    await page.getByRole('button', { name: 'Show answer' }).click()
    await page.getByRole('link', { name: 'Ask Prax about this position' }).click()
    await expect(page).toHaveURL(/\/ask$/)
    await expect.poll(() => asked.length).toBe(1)
    expect(asked[0]).toContain('r1bqkb1r/pppp1ppp/2n2n2/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4')
    expect(asked[0]).toContain('I played Ng5')
    expect(asked[0]).toContain("engine's best move was d3")
    expect(asked[0]).toContain('analyze_position')
    // The question is on the page as a turn, not dropped: a request that is
    // sent and then aborted (StrictMode's remount) left the transcript empty.
    await expect(page.getByText(/I played Ng5 and the engine's best move was d3/)).toBeVisible()
    // Asked once: a reload does not ask it again.
    await page.reload()
    await page.waitForTimeout(500)
    expect(asked.length).toBe(1)
    // And the way back to the drill is a link on the page, not the browser's Back.
    await page.getByRole('link', { name: '← Back to the drill' }).click()
    await expect(page).toHaveURL(new RegExp(`/session/${SESSION}$`))
    await expect(page.getByRole('button', { name: 'Show answer' })).toBeVisible()
  })

  test('Ask Prax shows no way back to a drill it did not come from', async ({ page }) => {
    await page.goto('/ask')
    await expect(page.getByRole('heading', { name: 'Ask Prax' })).toBeAttached()
    await expect(page.getByRole('link', { name: '← Back to the drill' })).toHaveCount(0)
  })

  // Option 2: a dispute keeps the position, the text shown and the note.
  test('"This explanation is wrong" records the position, the text shown and a note', async ({ page, api }) => {
    const GAME = 'a1000000-0000-4000-8000-000000000002'
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1', { game_id: GAME, ply: 7 }))
    const sent: unknown[] = []
    api.set('/api/disputes', (req: { method(): string; postData(): string | null }) => {
      if (req.method() !== 'POST') return { status: 200, body: [] }
      const body = JSON.parse(req.postData() ?? '{}')
      sent.push(body)
      return { status: 201, body: { id: 'd1', ...body, created_at: '2026-11-03T08:00:00Z' } }
    })
    await page.goto(`/session/${SESSION}`)
    await page.getByRole('button', { name: 'Show answer' }).click()
    await page.getByRole('button', { name: 'This explanation is wrong' }).click()
    await page.getByLabel('What is wrong with it? (optional)').fill('It loses the queen, not a fork.')
    await page.getByRole('button', { name: 'Report it' }).click()
    await expect(page.getByRole('status').filter({ hasText: 'Saved for review' })).toBeVisible()
    expect(sent).toEqual([{ game_id: GAME, ply: 7, move_played: 'Ng5',
      explanation: 'The knight had nothing to attack there.', note: 'It loses the queen, not a fork.' }])
  })

  test('revealing shows the better move and the four ratings', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1'))

    await page.goto(`/session/${SESSION}`)
    await page.getByRole('button', { name: 'Show answer' }).click()

    // The engine's move in SAN, like every other move a player reads (principle 7).
    await expect(page.getByText('d3', { exact: true })).toBeVisible()
    await expect(page.getByText('The knight had nothing to attack there.')).toBeVisible()
    for (const r of ['Again', 'Hard', 'Good', 'Easy']) {
      await expect(page.getByRole('button', { name: r })).toBeVisible()
    }
  })

  test('a rating records the attempt against the card that was shown', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1'))

    const posted: unknown[] = []
    api.set(`/api/sessions/${SESSION}/attempt`, (req: { postData(): string | null }) => {
      posted.push(JSON.parse(req.postData() ?? '{}'))
      return { body: session({ cards_completed: 1 }) }
    })

    await page.goto(`/session/${SESSION}`)
    await page.getByRole('button', { name: 'Show answer' }).click()
    await page.getByRole('button', { name: 'Good' }).click()

    await expect.poll(() => posted.length).toBe(1)
    const body = posted[0] as Record<string, unknown>
    // card_id, not an index: the queue is server-owned and the client must not
    // guess which card it just answered.
    expect(body.card_id).toBe('c1')
    expect(body.rating).toBe('GOOD')
    // Revealed answers are not credited as recalled.
    expect(body.correct).toBe(false)
  })

  test('the counter reflects the server, not a local tally', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session({ cards_completed: 3, cards_total: 8 }))
    api.json(`/api/sessions/${SESSION}/next`, card('c1'))

    await page.goto(`/session/${SESSION}`)
    await expect(page.getByText('3 / 8')).toBeVisible()
  })

  test('an exhausted queue ends the session instead of hanging on a blank board', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session({ cards_completed: 2, completed: true }))
    api.json(`/api/sessions/${SESSION}/next`, null)

    await page.goto(`/session/${SESSION}`)

    await expect(page.getByRole('button', { name: /Back to Today/i })).toBeVisible()
  })

  test('a failed attempt is reported, not swallowed', async ({ page, api }) => {
    api.json(`/api/sessions/${SESSION}`, session())
    api.json(`/api/sessions/${SESSION}/next`, card('c1'))
    api.set(`/api/sessions/${SESSION}/attempt`, { status: 500, body: { error: 'nope' } })

    await page.goto(`/session/${SESSION}`)
    await page.getByRole('button', { name: 'Show answer' }).click()
    await page.getByRole('button', { name: 'Good' }).click()

    // Silently dropping the rating would lose the review and quietly corrupt
    // the schedule. Two things must hold: the failure is SHOWN, and the
    // ratings stay usable so the attempt can be made again.
    //
    // The text is asserted loosely on purpose — the message is currently the
    // raw `API error 500: …` from the fetch wrapper, which is worth improving,
    // and pinning that string here would make the improvement look like a
    // regression.
    await expect(page.getByText(/error|failed|could not/i).first()).toBeVisible()
    await expect(page.getByRole('button', { name: 'Good' })).toBeEnabled()
  })
})
