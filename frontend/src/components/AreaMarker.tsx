import { useEffect } from 'react'
import { useLocation } from 'react-router-dom'

export type Area = 'training' | 'insight' | 'library'

/**
 * Which part of the app a path belongs to (calm refresh, step 2). Its hue
 * (index.css, --hue-*) colours label dots and the main card's glow,
 * so a glance says where you are. A path with no area (Settings, the rule
 * validation page) gets no hue at all.
 */
export function areaOf(pathname: string): Area | null {
  if (pathname === '/' || pathname.startsWith('/session') || pathname.startsWith('/drills')
      || pathname.startsWith('/insights/training')) return 'training'
  if (pathname.startsWith('/progress') || pathname.startsWith('/insights') || pathname.startsWith('/dashboard')
      || pathname.startsWith('/ask')) return 'insight'
  if (pathname.startsWith('/library') || pathname.startsWith('/games') || pathname.startsWith('/play')
      || pathname.startsWith('/evidence')) return 'library'
  return null
}

/**
 * Sets the current area on <html> as data-area. On the root rather than on
 * Layout because the drill session is full-screen, outside Layout.
 */
export function AreaMarker() {
  const { pathname } = useLocation()
  useEffect(() => {
    const area = areaOf(pathname)
    const root = document.documentElement
    if (area) root.dataset.area = area
    else delete root.dataset.area
  }, [pathname])
  return null
}
