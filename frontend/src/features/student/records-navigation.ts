import type { RouteLocationNormalizedLoaded } from 'vue-router'

export type RecordsView = 'behavior' | 'evidence'

export function recordsViewOf(route: Pick<RouteLocationNormalizedLoaded, 'name' | 'query'>): RecordsView | null {
  if (route.name === 'student-evidence') return 'evidence'
  if (route.name !== 'student-progress' && route.name !== 'student-progress-select') return null
  return route.query.view === 'evidence' ? 'evidence' : 'behavior'
}

export function recordsPageOf(value: unknown): number {
  const page = Number(value)
  return Number.isInteger(page) && page >= 1 && page <= 2147483647 ? page : 1
}
