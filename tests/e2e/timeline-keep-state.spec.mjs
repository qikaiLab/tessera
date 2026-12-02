import fs from 'node:fs/promises'
import path from 'node:path'
import { test, expect, launchApp } from './fixtures.mjs'

const pad = value => String(value).padStart(2, '0')

async function writeHistory(sandbox, days) {
  await fs.mkdir(sandbox.dataDir, { recursive: true })
  await fs.writeFile(path.join(sandbox.dataDir, 'sections.json'), JSON.stringify([
    { id: 'diary', name: '日记', type: 'text', unit: '', resident: true, order: 0 }
  ]))
  for (let daysAgo = 1; daysAgo <= days; daysAgo += 1) {
    const date = new Date(2026, 0, 1)
    date.setDate(date.getDate() - daysAgo)
    const file = path.join(sandbox.dataDir, String(date.getFullYear()), pad(date.getMonth() + 1), `${pad(date.getDate())}.json`)
    await fs.mkdir(path.dirname(file), { recursive: true })
    await fs.writeFile(file, JSON.stringify({
      diary: {
        value: JSON.stringify({ type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: `记录 ${daysAgo}${daysAgo % 10 === 0 ? ' 特别' : ''}` }] }] }),
        updatedAt: new Date().toISOString()
      }
    }))
  }
}

async function openTimeline(sandbox) {
  const launched = await launchApp(sandbox)
  await launched.window.evaluate(() => window.api.config.set('onboardingDone', true))
  await launched.window.reload()
  await launched.window.waitForSelector('.sidebar')
  await launched.window.locator('.nav-item', { hasText: '时间线' }).click()
  return launched
}

test('the timeline keeps its filters, view and scroll position when you leave and come back', async ({ sandbox }) => {
  await writeHistory(sandbox, 130)
  const { app, window, problems } = await openTimeline(sandbox)
  try {
    const cards = window.locator('.timeline-card')
    const list = window.locator('.timeline-list')
    const search = window.getByPlaceholder('搜索记录内容...')
    await expect(cards.first()).toBeVisible()

    await search.fill('记录')
    await window.getByRole('button', { name: /新到旧/ }).click()
    await expect(window.getByRole('button', { name: /旧到新/ })).toBeVisible()

    // Scroll deep enough that more batches are rendered.
    await list.evaluate(el => { el.scrollTop = el.scrollHeight })
    await expect.poll(() => cards.count()).toBeGreaterThan(40)
    await list.evaluate(el => { el.scrollTop = el.scrollHeight })
    await expect.poll(() => cards.count()).toBeGreaterThan(80)
    const scrolled = await list.evaluate(el => { el.scrollTop = Math.floor(el.scrollHeight / 2); return el.scrollTop })
    expect(scrolled).toBeGreaterThan(500)
    await window.waitForTimeout(300)

    await window.locator('.nav-item', { hasText: '记录' }).first().click()
    await expect(window.locator('.today-header')).toBeVisible()
    await window.locator('.nav-item', { hasText: '时间线' }).click()

    await expect(search).toHaveValue('记录')
    await expect(window.getByRole('button', { name: /旧到新/ })).toBeVisible()
    await expect(window.getByRole('button', { name: /清除筛选/ })).toBeVisible()
    await expect.poll(() => list.evaluate(el => el.scrollTop)).toBeGreaterThan(scrolled - 5)
    expect(await list.evaluate(el => el.scrollTop)).toBeLessThan(scrolled + 5)

    // Clearing the filters is still explicit, and the view mode is kept too.
    await window.getByRole('button', { name: /清除筛选/ }).click()
    await expect(search).toHaveValue('')
    await window.getByRole('radio', { name: /预览/ }).click()
    await window.locator('.nav-item', { hasText: '记录' }).first().click()
    await window.locator('.nav-item', { hasText: '时间线' }).click()
    await expect(window.getByRole('radio', { name: /预览/ })).toHaveAttribute('aria-checked', 'true')
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('the timeline starts fresh after a restart', async ({ sandbox }) => {
  await writeHistory(sandbox, 12)
  const first = await openTimeline(sandbox)
  try {
    await first.window.getByPlaceholder('搜索记录内容...').fill('特别')
    await expect(first.window.locator('.timeline-card')).toHaveCount(1)
  } finally {
    await first.app.close()
  }

  const second = await openTimeline(sandbox)
  try {
    await expect(second.window.getByPlaceholder('搜索记录内容...')).toHaveValue('')
    await expect(second.window.locator('.timeline-card')).toHaveCount(12)
    expect(second.problems).toEqual([])
  } finally {
    await second.app.close()
  }
})
