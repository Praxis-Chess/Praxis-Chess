/**
 * The one expand / collapse mark. A stroked chevron in the text's own colour,
 * large enough to read as a control (the ▾ ▴ ▸ glyphs it replaces were ~9px):
 * pointing down while closed, turning up when open. Decorative to assistive
 * tech: the button carries aria-expanded. Reduced motion stops the turn.
 */
export function Chevron({ open = false, size = 14 }: { open?: boolean; size?: number }) {
  return (
    <svg className="chevron" data-open={open || undefined} width={size} height={size} viewBox="0 0 16 16"
         aria-hidden="true" focusable="false">
      <path d="M3.5 6l4.5 4.5L12.5 6" fill="none" stroke="currentColor" strokeWidth="1.8"
            strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  )
}
