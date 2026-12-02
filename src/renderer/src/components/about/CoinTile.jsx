import { useCallback, useEffect, useRef, useState } from 'react'
import AboutIcon from './AboutIcon'

const CARD_WIDTH = 196
const FLIP_MS = 560

// A tile that turns over like a coin ("支持一下" shows the reward code, "Q群讨论" the group's code). A click turns it over like a coin: a copy of the tile lifts off its place in
// the grid, grows to the middle of the panel (big enough to be scanned from the screen) and
// flips to a QR code on its back. A click on the card, on the dimmed panel around it or on Esc
// turns it back and puts it down again. `children` is whatever sits under the code (a caption, a
// copy button); a click inside a button there does not turn the coin back.
//
// Phases: closed, start (the coin sits on the tile, face up), open (centred, flipped), closing
// (travelling back). `start` and `open` differ only in style, so the browser animates between them.
export default function CoinTile({ icon, label, image, imageAlt, cardHeight = 228, children }) {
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
      to: { left: (p.width - CARD_WIDTH) / 2, top: (p.height - cardHeight) / 2, width: CARD_WIDTH, height: cardHeight }
    })
    setPhase('start')
    // One frame at the tile's place first, so that the move to the middle is a transition.
    window.requestAnimationFrame(() => window.requestAnimationFrame(() => setPhase('open')))
  }, [cardHeight])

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
        <span className="about-tile-icon"><AboutIcon name={icon} /></span>
        {label}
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
                <span className="about-tile-icon"><AboutIcon name={icon} /></span>
                {label}
              </div>
              <div
                ref={backRef}
                role="dialog"
                aria-label={`${label}，点击收起`}
                className="about-coin-face about-coin-back"
                tabIndex={isOpen ? 0 : -1}
                onClick={event => { if (!event.target.closest('button')) close() }}
              >
                <img className="about-reward-code" src={image} alt={imageAlt} draggable="false" />
                {children}
              </div>
            </div>
          </div>
        </>
      )}
    </>
  )
}
