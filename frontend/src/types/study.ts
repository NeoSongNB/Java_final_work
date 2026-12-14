export type TaskStatus = 'PENDING' | 'COMPLETED'
export type ProposalStatus = 'PENDING' | 'APPLIED' | 'REJECTED' | 'SUPERSEDED'
export type ProposalKind = 'CREATE' | 'UPDATE' | 'REPLAN'
export type ReplyKind = 'QUESTION' | 'PROPOSAL' | 'PLAN' | 'PROGRESS' | 'MESSAGE'

export interface Availability {
  weekdayMinutes: number
  weekendMinutes: number
}
export interface Constraints extends Availability {
  goal: string
  startDate: string
  examDate: string
  preferences: string[]
}
export interface Task {
  id: string
  planId: string | null
  title: string
  date: string
  estimatedMinutes: number
  sourceRef: string
  status: TaskStatus
  completedAt: string | null
  overdue: boolean
}
export interface Plan extends Constraints {
  id: string
  version: number
  tasks: Task[]
}
export interface Progress {
  total: number
  completed: number
  pending: number
  overdue: number
  completionRate: number
}
export interface Change {
  taskId: string
  title: string
  oldDate: string | null
  newDate: string | null
  estimatedMinutes: number
  type: 'ADDED' | 'REMOVED' | 'UPDATED'
  before: Task | null
  after: Task | null
}
export interface Proposal {
  id: string
  proposalId: string
  planId: string | null
  baseVersion: number | null
  kind: ProposalKind
  status: ProposalStatus
  candidate: { constraints: Constraints; tasks: Task[]; summary: string }
  tasks: Task[]
  summary: string
  changes: Change[]
  beforeSummary: Progress
  afterSummary: Progress
  validation: { valid: boolean; warnings: string[] }
}
export interface ChatReply {
  kind: ReplyKind
  message: string
  missingFields?: string[]
  proposal?: Proposal
  plan?: Plan
  progress?: Progress
}
export interface Schedule {
  content: string
  synced: boolean
  message: string
}
export interface MaterialSummary {
  ref: string
  chapter: string
  title: string
  summary: string
}
export interface Material extends MaterialSummary { content: string }
export interface Confirmation {
  proposalId: string
  status: ProposalStatus
  alreadyApplied: boolean
  plan: Plan
  scheduleSynced: boolean
  message: string
}
export interface Completion {
  task: Task
  planVersion: number
  alreadyCompleted: boolean
  scheduleSynced: boolean
  message: string
}
export interface TaskFilter {
  status?: TaskStatus
  overdue?: boolean
}
export type Message = { role: 'user'; message: string } | ({ role: 'assistant' } & ChatReply)
