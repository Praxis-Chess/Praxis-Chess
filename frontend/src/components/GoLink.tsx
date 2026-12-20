import { Link, type LinkProps } from 'react-router-dom'

/**
 * The arrow tip after a link that takes you somewhere else ("Make a plan", "Open
 * the game"): a small pointed tab holding a chevron, which nudges forward on
 * hover. It replaces the "→" those links used to end with, and their underline.
 * Hidden from screen readers: the link's own words say where it goes.
 */
export function GoTip() {
  return (
    <span className="go-tip" aria-hidden="true">
      <svg width="10" height="10" viewBox="0 0 10 10">
        <path d="M3.5 1.5 7 5 3.5 8.5" fill="none" stroke="currentColor" strokeWidth="1.6"
              strokeLinecap="round" strokeLinejoin="round" />
      </svg>
    </span>
  )
}

/** A router link to another page, with the arrow tip (index.css, .go-link). Links inside a sentence stay plain. */
export function GoLink({ className, children, ...props }: LinkProps) {
  return (
    <Link {...props} className={className ? `go-link ${className}` : 'go-link'}>
      {children}<GoTip />
    </Link>
  )
}
