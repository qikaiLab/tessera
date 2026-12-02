import { useCallback, useEffect, useRef, useState } from 'react'
import rewardCode from '../../assets/about/reward-code.png'
import AboutIcon from './AboutIcon'

const CARD_WIDTH = 196
const CARD_HEIGHT = 228
const FLIP_MS = 560

// The "支持一下" tile. A click turns it over like a coin: a copy of the tile lifts off its place in
// the grid, grows to the middle of the panel (big enough to be scanned from the screen) and
// flips to the WeChat reward code on its back. A click on the code, on the dimmed panel around it
// or on Esc turns it back and puts it down again.
//
// Phases: closed, start (the coin sits on the tile, face up), open (centred, flipped), closing
// (travelling back). `start` and `open` differ only in style, so the browser animates between them.
export default function SupportCoin() {
  const tileRef = useRef(null)
  const backRef = useRef(null)
  const timerRef = useRef(0)
  const [phase, setPhase] = useState('closed')
  const [geometry, setGeometry] = useState(null)

  useEffect(() => () => window.clearTimeout(timerRef.current), [])

  const open = useCallback(() => {
    const tile = tileRef.current
    const panel = tile?.closest('.about-panel')
    if (!tile || !panel) return
    const t = tile.getBoundingClientRect()
    const p = panel.getBoundingClientRect()
    setGeometry({
      from: { left: t.left - p.left, top: t.top - p.top, width: t.width, height: t.height },
      to: { left: (p.width - CARD_WIDTH) / 2, top: (p.height - CARD_HEIGHT) / 2, width: CARD_WIDTH, height: CARD_HEIGHT }
    })
    setPhase('start')
    // One frame at the tile's place first, so that the move to the middle is a transition.
    window.requestAnimationFrame(() => window.requestAnimationFrame(() => setPhase('open')))
  }, [])

  const close = useCallback(() => {
    setPhase('closing')
    window.clearTimeout(timerRef.current)
    timerRef.current = window.setTimeout(() => {
      setPhase('closed')
      tileRef.current?.focus()
    }, FLIP_MS)
  }, [])

  const isOpen = phase === 'open'

  // Esc turns the coin back first; only another Esc closes the dialog.
  useEffect(() => {
    if (!isOpen) return undefined
    const onKeyDown = (event) => {
      if (event.key !== 'Escape') return
      event.preventDefault()
      event.stopImmediatePropagation()
      close()
    }
    window.addEventListener('keydown', onKeyDown, true)
    backRef.current?.focus()
    return () => window.removeEventListener('keydown', onKeyDown, true)
  }, [isOpen, close])

  const placed = geometry && (isOpen ? geometry.to : geometry.from)

  return (
    <>
      <button
        ref={tileRef}
        type="button"
        className="about-tile"
        aria-expanded={phase !== 'closed'}
        aria-haspopup="dialog"
        style={phase === 'closed' ? undefined : { visibility: 'hidden' }}
        onClick={open}
      >
        <span className="about-tile-icon"><AboutIcon name="support" /></span>
        支持一下
      </button>

      {phase !== 'closed' && geometry && (
        <>
          <div className={`about-coin-scrim${isOpen ? ' is-open' : ''}`} onClick={close} aria-hidden="true" />
          <div
            className={`about-coin${isOpen ? ' is-open' : ''}`}
            style={{ left: placed.left, top: placed.top, width: placed.width, height: placed.height }}
          >
            <div className="about-coin-inner">
              <div className="about-coin-face about-coin-front about-tile" aria-hidden="true">
                <span className="about-tile-icon"><AboutIcon name="support" /></span>
                支持一下
              </div>
              <button
                ref={backRef}
                type="button"
                className="about-coin-face about-coin-back"
                aria-label="微信赞赏码，点击收起"
                tabIndex={isOpen ? 0 : -1}
                onClick={close}
              >
                <img className="about-reward-code" src={rewardCode} alt="微信赞赏码" draggable="false" />
                <span className="about-support-caption">微信扫一扫，给作者赞赏</span>
              </button>
            </div>
          </div>
        </>
      )}
    </>
  )
}
