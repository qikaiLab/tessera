import { test, expect, launchApp } from './fixtures.mjs'

async function start(sandbox) {
  const launched = await launchApp(sandbox)
  await launched.window.evaluate(() => window.api.config.set('onboardingDone', true))
  await launched.window.reload()
  await launched.window.waitForSelector('.sidebar')
  return launched
}

const readText = app => app.evaluate(({ clipboard }) => clipboard.readText())
const readHtml = app => app.evaluate(({ clipboard }) => clipboard.readHTML())

test('copying out of the editor gives one line per paragraph, however it is copied', async ({ sandbox }) => {
  const { app, window, problems } = await start(sandbox)
  try {
    const editor = window.locator('.sections-grid .ProseMirror').first()
    await editor.click()
    await window.keyboard.type('第一行')
    await window.keyboard.press('Enter')
    await window.keyboard.type('第二行')
    await window.keyboard.press('Enter')
    await window.keyboard.press('Enter')
    await window.keyboard.type('# 标题')
    await window.keyboard.press('Enter')
    await window.keyboard.type('- 项一')
    await window.keyboard.press('Enter')
    await window.keyboard.type('项二')
    await window.keyboard.press('Enter')
    await window.keyboard.press('Enter')
    await window.keyboard.type('软换行甲')
    await window.keyboard.press('Shift+Enter')
    await window.keyboard.type('软换行乙')
    const expected = '第一行\n第二行\n\n标题\n项一\n项二\n软换行甲\n软换行乙'

    // Ctrl+C. Rich text stays rich for programs that take it.
    await window.keyboard.press('Control+a')
    await window.keyboard.press('Control+c')
    await expect.poll(() => readText(app)).toBe(expected)
    expect(await readHtml(app)).toContain('<p')

    // The menu's copy of the same selection.
    await app.evaluate(({ clipboard }) => clipboard.writeText(''))
    await editor.click({ button: 'right' })
    await window.getByRole('menuitem', { name: '复制文本' }).click()
    await expect.poll(() => readText(app)).toBe(expected)

    // Copying the whole section from its header, with nothing selected.
    await app.evaluate(({ clipboard }) => clipboard.writeText(''))
    await window.keyboard.press('Control+End')
    await window.waitForTimeout(300)
    await window.locator('.section-card-header').first().click({ button: 'right' })
    await window.getByRole('menuitem', { name: '复制全文' }).click()
    await expect.poll(() => readText(app)).toBe(expected)
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('pasting plain text adds no empty paragraph and keeps blank lines, and a copy comes back unchanged', async ({ sandbox }) => {
  const { app, window, problems } = await start(sandbox)
  try {
    const editor = window.locator('.sections-grid .ProseMirror').first()
    const paragraphs = () => editor.evaluate(el => [...el.querySelectorAll(':scope > p')].map(p => p.textContent))
    await editor.click()

    // A line copied whole from another program ends with a line break.
    await app.evaluate(({ clipboard }) => clipboard.writeText('一行\n'))
    await window.keyboard.press('Control+v')
    await expect.poll(paragraphs).toEqual(['一行'])

    await window.keyboard.press('Control+a')
    await window.keyboard.press('Backspace')
    await app.evaluate(({ clipboard }) => clipboard.writeText('甲\r\n\r\n乙\r\n'))
    await window.keyboard.press('Control+v')
    await expect.poll(paragraphs).toEqual(['甲', '', '乙'])

    // Copy it back out: the same text, so a round trip changes nothing.
    await window.keyboard.press('Control+a')
    await window.keyboard.press('Control+c')
    await expect.poll(() => readText(app)).toBe('甲\n\n乙')

    // Web pages and Word bring HTML paragraphs, which stay as they are.
    await window.keyboard.press('Backspace')
    await app.evaluate(({ clipboard }) => clipboard.write({ text: 'A\r\n\r\nB', html: '<p>A</p><p>B</p>' }))
    await window.keyboard.press('Control+v')
    await expect.poll(paragraphs).toEqual(['A', 'B'])
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})
