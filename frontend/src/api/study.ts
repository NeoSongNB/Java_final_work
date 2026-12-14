import type { Availability, ChatReply, Completion, Confirmation, Constraints, Material, MaterialSummary, Plan, Progress, Proposal, Schedule, Task, TaskFilter } from '../types/study'

export class StudyError extends Error {
  constructor(readonly status: number, readonly code: string, message: string, readonly details?: unknown) {
    super(message)
  }
}

async function request<T>(path: string, method = 'GET', body?: unknown): Promise<T> {
  let response: Response
  try {
    response = await fetch('/api' + path, {
      method,
      cache: 'no-store',
      headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body),
    })
  } catch {
    throw new StudyError(0, 'NETWORK', '无法连接后端，请检查服务后重试。')
  }
  const payload = await response.json().catch(() => null)
  if (!response.ok || !payload || typeof payload !== 'object' || !('data' in payload)) {
    throw new StudyError(response.status, payload?.code ?? 'NETWORK',
      payload?.message ?? '后端暂时无法连接，请检查服务后重试。', payload?.details)
  }
  return payload.data as T
}

const id = encodeURIComponent
const plan = (key: string) => '/plans/' + id(key)
const proposal = (key: string) => '/proposals/' + id(key)

export const studyApi = {
  health: () => request<{ status: string }>('/health'),
  materials: () => request<MaterialSummary[]>('/materials'),
  material: (ref: string) => request<Material>('/materials/' + id(ref)),
  createSession: () => request<{ sessionId: string }>('/chat/sessions', 'POST'),
  chat: (sessionId: string, message: string, planId?: string) =>
    request<ChatReply>('/chat', 'POST', { sessionId, message, planId }),
  plans: () => request<Plan[]>('/plans'),
  plan: (key: string) => request<Plan>(plan(key)),
  draft: (sessionId: string, constraints: Constraints) =>
    request<Proposal>('/plans/drafts', 'POST', { sessionId, constraints }),
  modifyPlan: (key: string, sessionId: string, instruction: string) =>
    request<Proposal | ChatReply>(plan(key) + '/modify', 'POST', { sessionId, instruction }),
  proposal: (key: string) => request<Proposal>(proposal(key)),
  modifyDraft: (key: string, sessionId: string, instruction: string) =>
    request<Proposal | ChatReply>(proposal(key) + '/modify', 'POST', { sessionId, instruction }),
  confirm: (key: string, sessionId: string, baseVersion: number | null) =>
    request<Confirmation>(proposal(key) + '/confirm', 'POST', { sessionId, confirmed: true, baseVersion }),
  reject: (key: string, sessionId: string) => request<Proposal>(proposal(key) + '/reject', 'POST', { sessionId }),
  tasks: (key: string, filter: TaskFilter = {}) => {
    const query = new URLSearchParams()
    if (filter.status) query.set('status', filter.status)
    if (filter.overdue !== undefined) query.set('overdue', String(filter.overdue))
    return request<Task[]>(plan(key) + '/tasks' + (query.size ? '?' + query : ''))
  },
  progress: (key: string) => request<Progress>(plan(key) + '/progress'),
  overdue: () => request<Task[]>('/reminders/overdue'),
  complete: (key: string) => request<Completion>('/tasks/' + id(key) + '/complete', 'PATCH'),
  replan: (key: string, sessionId: string, instruction?: string, availability?: Availability) =>
    request<Proposal>(plan(key) + '/replan', 'POST', { sessionId, instruction, availability }),
  schedule: () => request<Schedule>('/schedule'),
  sync: () => request<Schedule>('/schedule/sync', 'POST'),
}
