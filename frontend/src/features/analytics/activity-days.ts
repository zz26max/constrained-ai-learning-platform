import { escapeHtml } from '../teacher/analytics/presentation'

/** 图表与文字明细共用逐日结果。全班人数来自服务端，每日人数不能相加。 */
export function activityDays<T extends { date: string; activeStudentCount?: number }>(
  days: readonly T[],
  fields: ReadonlyArray<readonly [keyof T, string]>,
) {
  return days.map(day => {
    const entries = fields.map(([field, label]) => ({ label, count: Number(day[field]) }))
      .filter(entry => entry.count > 0)
    return {
      date: day.date,
      students: day.activeStudentCount,
      total: entries.reduce((sum, item) => sum + item.count, 0),
      entries: entries.map(item => `${item.label} ${item.count}`),
    }
  })
}

export type ActivityRow = ReturnType<typeof activityDays>[number]

export function paramIndex(params: unknown): number | null {
  const first = Array.isArray(params) ? params[0] : params
  const index = first !== null && typeof first === 'object' && 'dataIndex' in first ? first.dataIndex : undefined
  return typeof index === 'number' && Number.isInteger(index) ? index : null
}

export function activityTooltip(rows: ActivityRow[], params: unknown): string {
  const index = paramIndex(params)
  const row = index === null ? undefined : rows[index]
  if (!row) return ''
  const lines = [`${row.date} · 共 ${row.total} 次`]
  if (row.students !== undefined) lines.push(`活跃学生 ${row.students} 人`)
  lines.push(...(row.entries.length ? row.entries : ['无计入统计的学习事件']))
  return lines.map(escapeHtml).join('<br/>')
}
