/** Exact, two-sided paired sign swap; all variants of a question move together. */
export function questionSignSwap(deltas) {
  if (!Array.isArray(deltas) || deltas.some(delta => !Number.isSafeInteger(delta))) {
    throw new Error('Question differences must be integers')
  }
  const observed = Math.abs(deltas.reduce((sum, delta) => sum + delta, 0))
  let distribution = new Map([[0, 1]])
  for (const delta of deltas) {
    if (delta === 0) continue
    const next = new Map()
    for (const [sum, probability] of distribution) {
      for (const score of [sum + delta, sum - delta]) {
        next.set(score, (next.get(score) ?? 0) + probability / 2)
      }
    }
    distribution = next
  }
  return [...distribution].reduce((p, [score, probability]) => Math.abs(score) >= observed ? p + probability : p, 0)
}
