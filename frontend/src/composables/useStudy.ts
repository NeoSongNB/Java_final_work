import { computed, ref, shallowRef } from 'vue'
import { StudyError, studyApi as api } from '../api/study'
import type { Availability, ChatReply, Constraints, Message, Plan, Progress, Proposal, Schedule, Task } from '../types/study'

const prefix = 'java-study.'
function stored(key: string) { return localStorage.getItem(prefix + key) ?? '' }
function save(key: string, value: string) {
  if (value) localStorage.setItem(prefix + key, value)
  else localStorage.removeItem(prefix + key)
}
type Job = () => Promise<void>
export type ChatTarget = 'assistant' | 'draft' | 'plan'

export function useStudy() {
  const connection = ref<'checking' | 'online' | 'offline'>('checking')
  const session = ref(stored('session'))
  const activeId = ref(stored('plan'))
  const planList = ref<Plan[]>([])
  const plan = ref<Plan>()
  const tasks = ref<Task[]>([])
  const progress = ref<Progress>()
  const reminders = ref<Task[]>([])
  const proposal = ref<Proposal>()
  const schedule = ref<Schedule>()
  const messages = ref<Message[]>([])
  const busy = ref('')
  const error = ref('')
  const notice = ref('')
  const warning = ref('')
  const invalidated = ref(false)
  const retry = shallowRef<Job>()
  const stale = computed(() => {
    const candidate = proposal.value
    if (invalidated.value) return true
    if (!candidate?.planId || candidate.baseVersion === null) return false
    const current = planList.value.find(item => item.id === candidate.planId)
    return !!current && current.version !== candidate.baseVersion
  })

  function explain(cause: unknown) {
    if (!(cause instanceof StudyError)) return '请求未完成，请重试。'
    if (cause.code === 'STALE_PROPOSAL') {
      invalidated.value = true
      return '计划已经更新，这份提案已过期。请根据当前进度重新生成方案。'
    }
    if (cause.details && typeof cause.details === 'object' && 'remainingMinutes' in cause.details
      && 'pendingMinutes' in cause.details) {
      return `剩余可安排 ${cause.details.remainingMinutes} 分钟，未完成任务需要 ${cause.details.pendingMinutes} 分钟。请调整可用时间。`
    }
    if (cause.status === 503 && cause.message.includes('未配置')) return '后端尚未配置模型。请设置模型凭据后重试。'
    return cause.message
  }

  async function run(label: string, job: Job, retryable = false): Promise<boolean> {
    if (busy.value) return false
    busy.value = label
    error.value = ''
    notice.value = ''
    retry.value = undefined
    try {
      await job()
      return true
    } catch (cause) {
      if (cause instanceof StudyError && cause.code === 'NETWORK') connection.value = 'offline'
      error.value = explain(cause)
      if (cause instanceof StudyError && cause.code === 'STALE_PROPOSAL') {
        // Another request may have advanced the official version. Keep the stale error visible.
        await loadWorkspace(proposal.value?.planId ?? activeId.value).catch(() => {})
      }
      if (retryable && (!(cause instanceof StudyError) || cause.status === 0 || cause.status >= 500)) {
        retry.value = async () => { await run(label, job, true) }
      }
      return false
    } finally {
      busy.value = ''
    }
  }

  function rememberProposal(next?: Proposal) {
    proposal.value = next
    invalidated.value = false
    save('proposal', next?.id ?? '')
  }

  async function ensureSession() {
    if (!session.value) {
      session.value = (await api.createSession()).sessionId
      save('session', session.value)
    }
    return session.value
  }

  async function loadPlan(key: string) {
    if (!key) {
      plan.value = undefined
      tasks.value = []
      progress.value = undefined
      activeId.value = ''
      save('plan', '')
      return
    }
    const [detail, list, totals] = await Promise.all([api.plan(key), api.tasks(key), api.progress(key)])
    plan.value = detail
    tasks.value = list
    progress.value = totals
    activeId.value = key
    save('plan', key)
  }

  async function loadWorkspace(preferred = activeId.value) {
    const [list, due] = await Promise.all([api.plans(), api.overdue()])
    planList.value = list
    reminders.value = due
    await loadPlan(list.some(item => item.id === preferred) ? preferred : list.at(-1)?.id ?? '')
  }

  async function connect() {
    await run('正在连接', async () => {
      connection.value = 'checking'
      try {
        const health = await api.health()
        connection.value = health.status === 'UP' ? 'online' : 'offline'
      } catch (cause) {
        connection.value = 'offline'
        throw cause
      }
      await loadWorkspace()
      const key = stored('proposal')
      if (!key || !session.value) return
      try {
        const next = await api.proposal(key)
        rememberProposal(next.status === 'PENDING' ? next : undefined)
      } catch (cause) {
        if (!(cause instanceof StudyError) || cause.status !== 404) throw cause
        rememberProposal()
      }
    }, true)
  }

  async function applyReply(reply: Proposal | ChatReply) {
    const next = 'proposalId' in reply ? reply : reply.proposal
    if (next?.planId && plan.value?.id === next.planId && plan.value.version !== next.baseVersion) {
      await loadWorkspace(next.planId)
    }
    if ('proposalId' in reply) {
      rememberProposal(reply)
      messages.value.push({ role: 'assistant', kind: 'PROPOSAL', message: reply.summary, proposal: reply })
      return
    }
    if (reply.proposal) rememberProposal(reply.proposal)
    messages.value.push({ role: 'assistant', ...reply })
    if (reply.plan && reply.plan.id !== activeId.value) await loadPlan(reply.plan.id)
  }

  async function send(text: string, target: ChatTarget) {
    const pending = proposal.value
    const key = plan.value?.id
    let appended = false
    return run('助理处理中', async () => {
      const currentSession = await ensureSession()
      if (!appended) {
        messages.value.push({ role: 'user', message: text })
        appended = true
      }
      try {
        const response = target === 'draft' && pending
          ? await api.modifyDraft(pending.id, currentSession, text)
          : target === 'plan' && key
            ? await api.modifyPlan(key, currentSession, text)
            : await api.chat(currentSession, text, pending ? undefined : key)
        await applyReply(response)
      } catch (cause) {
        if (cause instanceof StudyError && cause.status === 404 && cause.message.includes('会话')) {
          session.value = ''
          save('session', '')
          rememberProposal()
          throw new StudyError(404, 'NOT_FOUND', '原会话已不存在，请新建会话或重新发送。')
        }
        throw cause
      }
    }, true)
  }

  function newSession() {
    return run('正在建立会话', async () => {
      session.value = (await api.createSession()).sessionId
      save('session', session.value)
      rememberProposal()
      messages.value = []
      notice.value = '新会话已建立。'
    })
  }

  function createDraft(constraints: Constraints) {
    return run('正在生成计划', async () => {
      await applyReply(await api.draft(await ensureSession(), constraints))
    }, true)
  }

  function replan(instruction?: string, availability?: Availability) {
    const key = plan.value?.id
    if (!key) return Promise.resolve(false)
    return run('正在重排任务', async () => {
      await applyReply(await api.replan(key, await ensureSession(), instruction, availability))
    }, true)
  }

  function confirm() {
    const pending = proposal.value
    if (!pending || !session.value || stale.value) return
    return run('正在确认方案', async () => {
      const result = await api.confirm(pending.id, session.value, pending.baseVersion)
      rememberProposal()
      notice.value = result.alreadyApplied ? '方案此前已确认。' : '方案已确认。'
      warning.value = result.scheduleSynced ? '' : result.message
      await loadWorkspace(result.plan.id)
      schedule.value = await api.schedule()
    })
  }

  function reject() {
    const pending = proposal.value
    if (!pending || !session.value) return
    return run('正在拒绝方案', async () => {
      await api.reject(pending.id, session.value)
      rememberProposal()
      notice.value = '已拒绝这份方案。'
    })
  }

  function complete(task: Task) {
    return run('正在更新任务', async () => {
      const updated = await api.complete(task.id)
      notice.value = updated.alreadyCompleted ? '这项任务此前已完成。' : '已标记任务完成。'
      warning.value = updated.scheduleSynced ? '' : updated.message
      await loadWorkspace(task.planId ?? activeId.value)
    })
  }

  function readSchedule() {
    return run('正在读取日程', async () => { schedule.value = await api.schedule() })
  }

  function syncSchedule() {
    return run('正在同步日程', async () => {
      schedule.value = await api.sync()
      warning.value = schedule.value.synced ? '' : schedule.value.message
      if (schedule.value.synced) notice.value = '日程已同步。'
    })
  }

  return {
    activeId, planList, plan, tasks, progress, reminders, proposal, schedule,
    connection, session, messages, busy, error, notice, warning, stale, retry,
    connect, send, newSession, createDraft, replan, confirm, reject, complete, readSchedule, syncSchedule,
    selectPlan: (key: string) => run('正在读取计划', () => loadPlan(key)),
    refreshProposal: () => {
      const key = proposal.value?.id
      if (key) return run('正在读取方案', async () => {
        const fresh = await api.proposal(key)
        if (fresh.status !== 'PENDING') {
          rememberProposal()
          await loadWorkspace(fresh.planId ?? activeId.value)
          schedule.value = await api.schedule()
          notice.value = fresh.status === 'APPLIED' ? '这份方案已确认。' : '这份方案已处理。'
          return
        }
        const wasInvalidated = invalidated.value
        rememberProposal(fresh)
        invalidated.value = wasInvalidated
      })
    },
  }
}
