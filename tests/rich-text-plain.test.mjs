import { describe, expect, it } from 'vitest'
import { extractPlainText, richTextToClipboardText, richTextToPlainText } from '../src/renderer/src/utils/richText.js'
import { getSectionPreview } from '../src/renderer/src/utils/sectionPreview.js'

const doc = (...texts) => ({
  type: 'doc',
  content: texts.map(text => ({ type: 'paragraph', content: [{ type: 'text', text }] }))
})

describe('extractPlainText', () => {
  it('joins the text of a document with nothing between blocks', () => {
    expect(extractPlainText(doc('你好', '世界'))).toBe('你好世界')
    expect(extractPlainText(JSON.stringify(doc('abc', 'def')))).toBe('abcdef')
  })

  it('returns legacy plain text as it is, including text that happens to be valid JSON', () => {
    expect(extractPlainText('just words')).toBe('just words')
    expect(extractPlainText('8000')).toBe('8000')
    expect(extractPlainText('true')).toBe('true')
    expect(extractPlainText('"quoted"')).toBe('"quoted"')
  })

  it('reads nothing from empty values and documents without text', () => {
    for (const value of [null, undefined, '', 0]) expect(extractPlainText(value)).toBe('')
    expect(extractPlainText({ type: 'doc', content: [{ type: 'paragraph' }] })).toBe('')
    expect(extractPlainText('{"type":"doc","content":[]}')).toBe('')
  })

  it('reads nested content such as lists', () => {
    const list = {
      type: 'doc',
      content: [{ type: 'bulletList', content: [
        { type: 'listItem', content: [{ type: 'paragraph', content: [{ type: 'text', text: '一' }] }] },
        { type: 'listItem', content: [{ type: 'paragraph', content: [{ type: 'text', text: '二' }] }] }
      ] }]
    }
    expect(extractPlainText(list)).toBe('一二')
  })
})

describe('text nodes whose text is not a string', () => {
  const damaged = doc => JSON.stringify({ type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'ok ' }, doc] }] })

  it.each([
    ['an object that cannot be turned into text', { type: 'text', text: { toString: null } }],
    ['an array', { type: 'text', text: ['a', 'b'] }],
    ['null', { type: 'text', text: null }],
    ['a nested object', { type: 'text', text: { a: { b: 1 } } }]
  ])('reading %s keeps the rest of the text and does not throw', (_, node) => {
    const value = damaged(node)
    expect(extractPlainText(value)).toBe('ok ')
    expect(richTextToPlainText(value)).toBe('ok')
    expect(getSectionPreview(value)).toBe('ok')
  })

  it('still reads numbers and booleans as their text', () => {
    expect(extractPlainText(damaged({ type: 'text', text: 12 }))).toBe('ok 12')
    expect(extractPlainText(damaged({ type: 'text', text: true }))).toBe('ok true')
  })
})

describe('richTextToClipboardText', () => {
  const p = (...parts) => ({ type: 'paragraph', content: parts.map(part => (typeof part === 'string' ? { type: 'text', text: part } : part)) })
  const empty = { type: 'paragraph' }
  const item = text => ({ type: 'listItem', content: [p(text)] })
  const cell = (text, type = 'tableCell') => ({ type, content: [p(text)] })

  it('puts one line per paragraph, with no blank line added between them', () => {
    expect(richTextToClipboardText({ type: 'doc', content: [p('第一行'), p('第二行'), p('第三行')] })).toBe('第一行\n第二行\n第三行')
  })

  it('keeps a paragraph left empty on purpose as an empty line, and drops trailing empty ones', () => {
    expect(richTextToClipboardText({ type: 'doc', content: [p('甲'), empty, p('乙'), empty, empty] })).toBe('甲\n\n乙')
  })

  it('writes headings and list items one per line', () => {
    const list = { type: 'bulletList', content: [item('项一'), item('项二')] }
    const heading = { type: 'heading', attrs: { level: 1 }, content: [{ type: 'text', text: '标题' }] }
    expect(richTextToClipboardText({ type: 'doc', content: [heading, list, p('尾')] })).toBe('标题\n项一\n项二\n尾')
  })

  it('keeps a soft line break as a line break', () => {
    expect(richTextToClipboardText({ type: 'doc', content: [p('甲', { type: 'hardBreak' }, '乙')] })).toBe('甲\n乙')
  })

  it('separates table cells with a tab and rows with a line break', () => {
    const table = { type: 'table', content: [
      { type: 'tableRow', content: [cell('姓名', 'tableHeader'), cell('年龄', 'tableHeader')] },
      { type: 'tableRow', content: [cell('甲'), cell('20')] }
    ] }
    expect(richTextToClipboardText({ type: 'doc', content: [table] })).toBe('姓名\t年龄\n甲\t20')
  })

  it('reads stored values and legacy plain text, and nothing from an empty one', () => {
    expect(richTextToClipboardText(JSON.stringify({ type: 'doc', content: [p('a'), p('b')] }))).toBe('a\nb')
    expect(richTextToClipboardText('just words\nsecond')).toBe('just words\nsecond')
    expect(richTextToClipboardText(null)).toBe('')
  })
})
