import type { Task } from '../types/study'

const chineseDate = new Intl.DateTimeFormat('zh-CN', { month: 'long', day: 'numeric', weekday: 'short', timeZone: 'Asia/Shanghai' })
export const shortDate = (date: string) => chineseDate.format(new Date(date + 'T00:00:00+08:00'))
export const daySpan = (tasks: Task[]) => {
  const byDay = new Map<string, Task[]>()
  for (const task of tasks) byDay.set(task.date, [...(byDay.get(task.date) ?? []), task])
  return [...byDay.entries()].sort(([left], [right]) => left.localeCompare(right))
}
export const totalMinutes = (tasks: Task[]) => tasks.reduce((sum, task) => sum + task.estimatedMinutes, 0)
export const todayInShanghai = () => new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
}).format(new Date())
