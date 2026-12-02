import { test, expect, launchApp } from './fixtures.mjs'

async function openApp(sandbox) {
  const launched = await launchApp(sandbox)
  await launched.window.evaluate(() => window.api.config.set('onboardingDone', true))
  await launched.window.reload()
  await launched.window.waitForSelector('.sidebar')
  return launched
}

test('F1 opens the guide and Ctrl+/ toggles the shortcut list', async ({ sandbox }) => {
  const { app, window, problems } = await openApp(sandbox)
  try {
    await expect(window.locator('.onboarding-modal')).toHaveCount(0)
    await window.keyboard.press('F1')
    await expect(window.locator('.onboarding-modal')).toBeVisible()

    // The shortcut list opens over the guide and closes again with the same keys.
    await window.keyboard.press('Control+/')
    await expect(window.locator('.shortcuts-modal')).toBeVisible()
    await window.keyboard.press('Control+/')
    await expect(window.locator('.shortcuts-modal')).toHaveCount(0)
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('Ctrl+plus, Ctrl+minus and Ctrl+wheel zoom the interface in steps and remember it', async ({ sandbox }) => {
  const { app, window, problems } = await openApp(sandbox)
  try {
    const zoom = () => window.evaluate(async () => (await window.api.config.get()).interfaceZoom)
    await window.keyboard.press('Control+=')
    await expect.poll(zoom).toBe(110)
    await window.keyboard.press('Control+=')
    await expect.poll(zoom).toBe(120)
    await window.keyboard.press('Control+-')
    await expect.poll(zoom).toBe(110)

    // The wheel zooms too: scrolling up with Ctrl enlarges, down shrinks.
    await window.locator('.app-main').hover()
    await window.keyboard.down('Control')
    await window.mouse.wheel(0, -100)
    await expect.poll(zoom).toBe(120)
    await window.mouse.wheel(0, 100)
    await window.mouse.wheel(0, 100)
    await expect.poll(zoom).toBe(100)
    await window.keyboard.up('Control')
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('the sidebar highlights the open page, hands over its indicator and keeps a dragged width', async ({ sandbox }) => {
  const { app, window, problems } = await openApp(sandbox)
  try {
    const active = window.locator('.nav-item.active')
    await expect(active).toHaveText(/记录/)
    await window.locator('.nav-item', { hasText: '日历' }).click()
    await expect(active).toHaveCount(1)
    await expect(active).toHaveText(/日历/)
    await expect(window.locator('.cal-slide')).toBeVisible()

    // The indicator sits behind the active item.
    await expect.poll(async () => {
      const indicator = await window.locator('.nav-indicator').boundingBox()
      const item = await active.boundingBox()
      return indicator && item && Math.abs(indicator.y - item.y) < 2 && Math.abs(indicator.height - item.height) < 2
    }).toBe(true)

    const sidebar = window.locator('.sidebar')
    const before = (await sidebar.boundingBox()).width
    const handle = await window.locator('.sidebar-resize-handle').boundingBox()
    // The whole handle is grabbable, its middle included.
    await window.mouse.move(handle.x + handle.width / 2, handle.y + handle.height / 2)
    await window.mouse.down()
    await window.mouse.move(handle.x + 60, handle.y + handle.height / 2, { steps: 5 })
    await window.mouse.up()
    await expect.poll(async () => (await sidebar.boundingBox()).width).toBeGreaterThan(before)
    const after = (await sidebar.boundingBox()).width
    expect(after).toBeLessThanOrEqual(280)

    await window.reload()
    await window.waitForSelector('.sidebar')
    expect(Math.round((await window.locator('.sidebar').boundingBox()).width)).toBe(Math.round(after))
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('every page opens from the sidebar and "/" shows the record page', async ({ sandbox }) => {
  const { app, window, problems } = await openApp(sandbox)
  try {
    const pages = [
      ['便签', '.notes-page'],
      ['时间线', '.timeline-page'],
      ['日历', '.calendar-page'],
      ['数据分析', '.analytics-page'],
      ['设置', '.settings-page'],
      ['记录', '.today-content']
    ]
    for (const [label, selector] of pages) {
      await window.locator('.nav-item', { hasText: label }).click()
      await expect(window.locator(selector).first()).toBeVisible()
      await expect(window.locator('.nav-item.active')).toHaveText(new RegExp(label))
    }
    await window.evaluate(() => { window.location.hash = '#/' })
    await expect(window.locator('.today-content')).toBeVisible()
    await expect(window.locator('.nav-item.active')).toHaveText(/记录/)
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('a text field gets the in-app edit menu, the editor keeps its own', async ({ sandbox }) => {
  const { app, window, problems } = await openApp(sandbox)
  try {
    await window.locator('.nav-item', { hasText: '设置' }).click()
    await window.waitForSelector('.settings-page')
    const field = window.locator('.settings-page input:visible').first()
    await field.click({ button: 'right' })
    const menu = window.locator('.app-context-menu')
    await expect(menu).toBeVisible()
    await expect(menu).toContainText('粘贴')
    await window.keyboard.press('Escape')
    await expect(menu).toHaveCount(0)
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('the text field menu acts on the field: select all, and disabled entries stay disabled', async ({ sandbox }) => {
  const { app, window, problems } = await openApp(sandbox)
  try {
    await window.locator('.nav-item', { hasText: '时间线' }).click()
    const field = window.locator('.search-input').first()
    await field.fill('abcdef')
    await field.click()
    await field.evaluate(el => el.setSelectionRange(2, 2))

    await field.click({ button: 'right' })
    const menu = window.locator('.app-context-menu')
    await expect(menu).toBeVisible()
    // Nothing is selected, so there is nothing to cut or copy.
    await expect(menu.getByRole('menuitem', { name: '剪切' })).toBeDisabled()
    await expect(menu.getByRole('menuitem', { name: '复制文本' })).toBeDisabled()
    await menu.getByRole('menuitem', { name: '全选' }).click()
    await expect(menu).toHaveCount(0)
    const selection = await field.evaluate(el => [el.selectionStart, el.selectionEnd])
    expect(selection).toEqual([0, 6])
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('the about button opens a tabbed dialog with the version, author, links and licences', async ({ sandbox }) => {
  const { app, window, problems } = await openApp(sandbox)
  try {
    // The sidebar footer carries no version number; it is in the dialog.
    await expect(window.locator('.sidebar-footer')).not.toContainText(/v\d+\.\d+\.\d+/)
    await window.locator('.sidebar-about').click()

    const dialog = window.locator('.about-modal')
    await expect(dialog).toBeVisible()
    await expect(dialog.locator('.about-version')).toHaveText(/^v\d+\.\d+\.\d+$/)

    // The first tab: the author with the avatar, the four link tiles and the group number.
    await expect(dialog.getByRole('tab', { name: '作者与链接' })).toHaveAttribute('aria-selected', 'true')
    await expect(dialog.locator('.about-author-name')).toHaveText('7k')
    // The AI assistants it is built with are named under the author, each a link to its maker.
    await expect(dialog.locator('.about-codev')).toHaveText('与 AI 助手 Claude · Codex 共同开发')
    await expect(dialog.locator('.about-codev button')).toHaveCount(2)
    await expect(dialog.locator('.about-codev button').first()).toHaveAttribute('title', /Anthropic/)
    await expect.poll(() => dialog.locator('.about-avatar').evaluate(img => img.naturalWidth)).toBeGreaterThan(0)
    await expect(dialog).toContainText('1132171117')
    // The repository and the issue page are tiles whose address is their tooltip.
    await expect(dialog.locator('.about-tile')).toHaveCount(5)
    await expect(dialog.locator('.about-tile[title*="qikaiLab"]')).toHaveCount(2)

    // "支持一下" turns over like a coin to the WeChat reward code (bundled with the app); Esc turns
    // it back first and leaves the dialog open.
    await dialog.getByRole('button', { name: '支持一下' }).click()
    await expect(dialog.locator('.about-coin.is-open')).toHaveCount(1)
    await expect.poll(() => dialog.locator('.about-reward-code').evaluate(img => img.naturalWidth)).toBeGreaterThan(0)
    await window.keyboard.press('Escape')
    await expect(dialog.locator('.about-coin')).toHaveCount(0)
    await expect(dialog).toBeVisible()
    await dialog.getByRole('button', { name: '支持一下' }).click()
    await expect(dialog.locator('.about-coin.is-open')).toHaveCount(1)
    await dialog.locator('.about-coin-back').click()
    await expect(dialog.locator('.about-coin')).toHaveCount(0)

    // "Q群讨论" turns over to the group's code with the number under it; copying the number keeps
    // the coin open, a click elsewhere on the card turns it back.
    await dialog.getByRole('button', { name: 'Q群讨论' }).click()
    await expect(dialog.locator('.about-coin.is-open')).toHaveCount(1)
    await expect.poll(() => dialog.locator('.about-reward-code').evaluate(img => img.naturalWidth)).toBeGreaterThan(0)
    await dialog.locator('.about-group-copy').click()
    await expect(dialog.locator('.about-coin.is-open')).toHaveCount(1)
    await dialog.locator('.about-reward-code').click()
    await expect(dialog.locator('.about-coin')).toHaveCount(0)

    // The five tiles are squares filling one row.
    const boxes = await dialog.locator('.about-tile').evaluateAll(tiles => tiles.map(tile => {
      const { width, height, top } = tile.getBoundingClientRect()
      return { width, height, top }
    }))
    expect(new Set(boxes.map(box => Math.round(box.top))).size).toBe(1)
    for (const box of boxes) expect(Math.abs(box.width - box.height)).toBeLessThan(1.5)

    // The second tab holds the licence and the thanks; arrow keys move between the tabs.
    await dialog.getByRole('tab', { name: '许可与致谢' }).click()
    await expect(dialog.locator('.about-tile')).toHaveCount(0)
    await expect(dialog.locator('.about-third-party li').first()).toBeVisible()
    await window.keyboard.press('ArrowLeft')
    await expect(dialog.getByRole('tab', { name: '作者与链接' })).toHaveAttribute('aria-selected', 'true')
    await expect(dialog.locator('.about-tile')).toHaveCount(5)

    // Esc closes it and the keyboard goes back to the page.
    await window.keyboard.press('Escape')
    await expect(dialog).toHaveCount(0)
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('in frosted glass light the dialogs keep an opaque enough pane and a light dimming layer', async ({ sandbox }) => {
  const { app, window, problems } = await openApp(sandbox)
  try {
    await window.evaluate(async () => {
      await window.api.config.set('interfaceStyle', 'frosted-glass')
      await window.api.config.set('theme', 'light')
      await window.api.config.set('frostedWallpaper', 'forest')
    })
    await window.reload()
    await window.waitForSelector('.sidebar')

    // A faint white tint over a dark dimming layer left dark text unreadable (a dark wallpaper made
    // it worst), so the panes of the dialogs and the guide must stay mostly opaque.
    const alphaOf = (selector, pseudo = null) => window.locator(selector).evaluate((element, pseudoElement) => {
      const style = getComputedStyle(element, pseudoElement)
      const match = style.backgroundColor.match(/rgba?\(([^)]+)\)/)
      if (!match) throw new Error(`unreadable background colour: ${style.backgroundColor}`)
      const channels = match[1].split(/[\s,/]+/).filter(Boolean)
      return { alpha: channels.length > 3 ? Number(channels[3]) : 1, color: style.backgroundColor }
    }, pseudo)

    await window.locator('.sidebar-about').click()
    await expect(window.locator('.about-modal')).toBeVisible()
    expect((await alphaOf('.about-modal')).alpha).toBeGreaterThanOrEqual(0.7)
    expect((await alphaOf('.modal-overlay', '::before')).alpha).toBeLessThanOrEqual(0.4)
    await window.keyboard.press('Escape')
    await expect(window.locator('.about-modal')).toHaveCount(0)

    await window.keyboard.press('F1')
    await expect(window.locator('.onboarding-modal')).toBeVisible()
    expect((await alphaOf('.onboarding-modal')).alpha).toBeGreaterThanOrEqual(0.7)
    expect((await alphaOf('.onboarding-overlay', '::before')).alpha).toBeLessThanOrEqual(0.4)

    // The dark theme keeps its own, already readable, glass.
    await window.keyboard.press('Escape')
    await window.evaluate(() => window.api.config.set('theme', 'dark'))
    await window.reload()
    await window.waitForSelector('.sidebar')
    await window.locator('.sidebar-about').click()
    await expect(window.locator('.about-modal')).toBeVisible()
    expect((await alphaOf('.modal-overlay', '::before')).alpha).toBeGreaterThanOrEqual(0.5)
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})

test('a first launch opens light in pine green and keeps it after one setting changes', async ({ sandbox }) => {
  const { app, window, problems } = await launchApp(sandbox)
  try {
    const root = window.locator('html')
    await expect(root).toHaveAttribute('data-interface-style', 'default')
    await expect(root).toHaveAttribute('data-theme', 'light')
    await expect(root).toHaveAttribute('data-theme-accent', 'forest')

    // Changing the theme must not send the accent back to the old default.
    await window.evaluate(() => window.api.config.set('theme', 'dark'))
    await window.reload()
    await window.waitForSelector('.sidebar')
    await expect(root).toHaveAttribute('data-theme', 'dark')
    await expect(root).toHaveAttribute('data-theme-accent', 'forest')
    expect(problems).toEqual([])
  } finally {
    await app.close()
  }
})
