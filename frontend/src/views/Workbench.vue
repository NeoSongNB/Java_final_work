<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ArrowDown, ArrowRight, Bell, BookOpen, BookOpenCheck, CalendarDays, ChartNoAxesColumnIncreasing, Check, CircleAlert, Clock, LibraryBig, ListTodo, Pencil, RefreshCw, Search, Sparkles, TriangleAlert, Workflow } from '@lucide/vue'
import ChatPanel from '../components/ChatPanel.vue'
import PanelDialog from '../components/PanelDialog.vue'
import ProposalPanel from '../components/ProposalPanel.vue'
import TaskGroups from '../components/TaskGroups.vue'
import { shortDate, todayInShanghai, totalMinutes } from '../composables/studyFormat'
import { useStudy, type ChatTarget } from '../composables/useStudy'
import { studyApi } from '../api/study'
import type { Material, MaterialSummary } from '../types/study'

const { activeId, planList, plan, tasks, progress, reminders, proposal, schedule, connection, session,
  messages, busy, error, notice, warning, stale, retry, connect, send, newSession, createDraft, replan,
  confirm, reject, complete, readSchedule, syncSchedule, selectPlan, refreshProposal } = useStudy()
const chat = ref<InstanceType<typeof ChatPanel>>()
const text = ref('')
const target = ref<ChatTarget>('assistant')
const modal = ref<'materials' | 'schedule' | 'reminders' | 'replan' | 'draft'>()
const material = ref<Material>()
const materials = ref<MaterialSummary[]>([])
const resourceError = ref('')
const loadingMaterial = ref(false)
const search = ref('')
let materialRequest = 0

const status = ref<'all' | 'pending' | 'completed' | 'overdue'>('all')
const day = ref('')
const statusOptions = [
  { value: 'all', label: '全部任务' },
  { value: 'pending', label: '未完成' },
  { value: 'completed', label: '已完成' },
  { value: 'overdue', label: '逾期' },
] as const
const filtered = computed(() => tasks.value.filter(task => (!day.value || task.date === day.value)
  && (status.value === 'all' || (status.value === 'overdue' ? task.overdue
    : task.status === (status.value === 'pending' ? 'PENDING' : 'COMPLETED')))))
const days = computed(() => [...new Set(tasks.value.map(task => task.date))].sort())
const percent = computed(() => Math.round((progress.value?.completionRate ?? 0) * 100))
const stats = computed(() => [
  { label: '总任务', value: progress.value?.total, icon: ListTodo, color: 'violet' },
  { label: '已完成', value: progress.value?.completed, icon: Check, color: 'green' },
  { label: '未完成', value: progress.value?.pending, icon: Clock, color: 'blue' },
  { label: '逾期', value: progress.value?.overdue, icon: CircleAlert, color: 'orange' },
])
const filteredMaterials = computed(() => {
  const needle = search.value.trim().toLowerCase()
  return materials.value.filter(item => !needle || [item.ref, item.chapter, item.title].some(s => s.toLowerCase().includes(needle)))
})
const scheduleRows = computed(() => (schedule.value?.content ?? '').trim().split(/\r?\n/).slice(1)
  .map(row => row.split('\t')).filter(fields => fields.length === 7))
const draft = ref({ goal: '', startDate: todayInShanghai(), examDate: '', weekdayMinutes: 45, weekendMinutes: 60, preferences: '' })
const replanInput = ref({ instruction: '', weekdayMinutes: 45, weekendMinutes: 60 })
onMounted(connect)

function close() {
  modal.value = undefined
  ++materialRequest
  resourceError.value = ''
  loadingMaterial.value = false
}
function edit(value: ChatTarget) {
  target.value = value
  chat.value?.focus()
}
function focusProposal() {
  document.getElementById('pending-proposal')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}
async function submit(textValue: string) {
  const submitted = target.value
  text.value = ''
  const sent = await send(textValue, submitted)
  if (sent && submitted !== 'assistant') target.value = 'assistant'
  if (!sent && !text.value) text.value = textValue
}
async function startSession() {
  if (await newSession()) {
    text.value = ''
    edit('assistant')
  }
}
async function switchPlan(event: Event) {
  const key = (event.target as HTMLSelectElement).value
  day.value = ''
  status.value = 'all'
  target.value = 'assistant'
  await selectPlan(key)
}
function openReplan() {
  if (!plan.value) return
  replanInput.value = { instruction: '', weekdayMinutes: plan.value.weekdayMinutes, weekendMinutes: plan.value.weekendMinutes }
  modal.value = 'replan'
}
async function submitReplan() {
  const { instruction, weekdayMinutes, weekendMinutes } = replanInput.value
  if (await replan(instruction.trim() || undefined, { weekdayMinutes, weekendMinutes })) {
    close()
    await nextTick()
    focusProposal()
  }
}
async function submitDraft() {
  const { preferences, ...fields } = draft.value
  if (await createDraft({ ...fields, preferences: preferences.trim() ? [preferences.trim()] : [] })) {
    close()
    await nextTick()
    focusProposal()
  }
}
function regenerate() {
  if (proposal.value?.kind === 'REPLAN') openReplan()
  else if (proposal.value?.kind === 'UPDATE') edit('plan')
  else modal.value = 'draft'
}
async function seeMaterials(refId?: string) {
  modal.value = 'materials'
  const request = ++materialRequest
  material.value = undefined
  search.value = ''
  resourceError.value = ''
  loadingMaterial.value = true
  try {
    if (refId) {
      const result = await studyApi.material(refId)
      if (request === materialRequest) material.value = result
    } else {
      const result = await studyApi.materials()
      if (request === materialRequest) materials.value = result
    }
  } catch (cause) {
    if (request === materialRequest) resourceError.value = (cause as Error).message
  } finally {
    if (request === materialRequest) loadingMaterial.value = false
  }
}
async function seeSchedule() {
  modal.value = 'schedule'
  await readSchedule()
}
</script>

<template>
  <header class="topbar">
    <div class="top-inner">
      <div class="brand"><div class="brand-mark"><BookOpenCheck :size="23" /></div><span>AI 学习任务助理</span></div>
      <div class="top-plan" v-if="plan"><span>{{ plan.goal }}</span><span class="top-percent">{{ percent }}%</span></div>
      <div class="top-actions">
        <button class="nav-button" type="button" aria-label="课程资料" @click="seeMaterials()"><LibraryBig :size="17" /><span>课程资料</span></button>
        <button class="nav-button" type="button" aria-label="本地日程" :disabled="!!busy" @click="seeSchedule"><CalendarDays :size="17" /><span>本地日程</span></button>
        <button class="nav-button reminders" type="button" aria-label="逾期提醒" title="逾期提醒" @click="modal = 'reminders'">
          <Bell :size="18" /><i v-if="reminders.length"></i>
        </button>
        <button class="connection" type="button" :class="connection" :disabled="!!busy" title="重新检查服务" @click="connect">
          <i></i>{{ connection === 'online' ? '服务在线' : connection === 'offline' ? '连接失败' : '连接中' }}
        </button>
      </div>
    </div>
  </header>

  <main class="workspace">
    <section class="banner">
      <div class="banner-content">
        <div class="banner-kicker"><CalendarDays :size="16" /> Java 考试复习</div>
        <h1>学习工作台</h1>
        <p>{{ plan ? plan.goal : '制定计划，逐项完成；进度变化时，重新安排剩余任务。' }}</p>
      </div>
      <div class="banner-side" v-if="plan">
        <span>考试日期</span><strong>{{ shortDate(plan.examDate) }}</strong>
      </div>
      <div v-else class="banner-art" aria-hidden="true">
        <div class="art-back"></div><div class="art-front"><BookOpen :size="49" /><i></i><i></i></div><Sparkles :size="29" />
      </div>
    </section>

    <div v-if="error || notice || warning" class="feedback" aria-live="polite">
      <div v-if="error" class="inline-alert" role="alert"><TriangleAlert :size="18" /><span>{{ error }}</span>
        <button v-if="retry" class="button quiet small" :disabled="!!busy" @click="retry?.()">重试</button>
      </div>
      <div v-if="notice" class="inline-alert success"><Check :size="18" /><span>{{ notice }}</span></div>
      <div v-if="warning" class="inline-alert"><TriangleAlert :size="18" /><span>{{ warning }}</span>
        <button class="button quiet small" :disabled="!!busy" @click="syncSchedule">重试同步</button>
      </div>
    </div>

    <div class="work-grid">
      <ChatPanel ref="chat" v-model:text="text" :messages="messages" :busy="busy" :session="!!session" :pending="!!proposal"
        :target="target" @send="submit" @create="startSession" @target="target = $event" @proposal="focusProposal"
        @structured="modal = 'draft'" />

      <div class="right-column">
        <section class="panel overview" aria-labelledby="progress-title">
          <header class="panel-head">
            <div class="panel-identity"><div class="panel-symbol green"><ChartNoAxesColumnIncreasing :size="19" /></div>
              <div><h2 id="progress-title">学习进度</h2><p>{{ plan ? '当前计划的完成情况' : '确认计划后开始记录进度' }}</p></div>
            </div>
            <span class="overview-ratio" v-if="progress">{{ percent }}<small>%</small></span>
          </header>
          <div class="overview-content">
            <progress aria-label="学习完成率" :value="percent" max="100"></progress>
            <div class="stats-grid">
              <div v-for="stat in stats" :key="stat.label" class="stat">
                <div :class="['stat-icon', stat.color]"><component :is="stat.icon" :size="16" /></div>
                <div><strong>{{ stat.value ?? '—' }}</strong><span>{{ stat.label }}</span></div>
              </div>
            </div>
          </div>
        </section>

        <ProposalPanel v-if="proposal" :proposal="proposal" :stale="stale" :busy="!!busy" @confirm="confirm" @reject="reject"
          @reload="refreshProposal" @edit="edit('draft')" @regenerate="regenerate" @material="seeMaterials" />

        <section class="panel plan-panel" aria-labelledby="plan-title">
          <header class="panel-head">
            <div class="panel-identity"><div class="panel-symbol peach"><ListTodo :size="20" /></div>
              <div><h2 id="plan-title">正式复习计划</h2><p>{{ plan ? plan.goal : '已确认的计划和任务会显示在这里' }}</p></div>
            </div>
            <label v-if="planList.length" class="plan-picker"><span class="sr-only">当前复习计划</span>
              <select :value="activeId" :disabled="!!busy" @change="switchPlan">
                <option v-for="item in planList" :key="item.id" :value="item.id">{{ item.goal }}</option>
              </select>
            </label>
          </header>
          <div v-if="plan" class="plan-body">
            <div class="plan-facts">
              <span><CalendarDays :size="15" />考试 {{ shortDate(plan.examDate) }}</span>
              <span><Clock :size="15" />工作日 {{ plan.weekdayMinutes }} 分钟</span>
              <span>周末 {{ plan.weekendMinutes }} 分钟</span><span>预计共 {{ totalMinutes(tasks) }} 分钟</span>
            </div>
            <div class="plan-tools">
              <div class="filters" aria-label="任务状态筛选">
                <button v-for="option in statusOptions" :key="option.value" type="button" :aria-pressed="status === option.value"
                  :class="{ selected: status === option.value }" @click="status = option.value">{{ option.label }}</button>
              </div>
              <select v-model="day" aria-label="按日期筛选"><option value="">所有日期</option>
                <option v-for="date in days" :key="date" :value="date">{{ shortDate(date) }}</option>
              </select>
            </div>
            <TaskGroups :tasks="filtered" :busy="!!busy" @material="seeMaterials" @complete="complete" />
            <footer class="plan-actions">
              <button type="button" class="button quiet" :disabled="!!busy" @click="edit('plan')"><Pencil :size="16" /> 修改计划</button>
              <button type="button" class="button primary" :disabled="!!busy || progress?.pending === 0" @click="openReplan">
                <Workflow :size="17" /> 重新安排剩余任务
              </button>
            </footer>
          </div>
          <div v-else class="plan-empty">
            <div class="empty-illustration"><CalendarDays :size="34" /></div>
            <h3>还没有正式计划</h3>
            <p>先请 AI 生成复习方案，确认后即可在这里管理任务。</p>
            <button class="text-button" type="button" @click="edit('assistant')">开始规划 <ArrowRight :size="16" /></button>
          </div>
        </section>
      </div>
    </div>

    <PanelDialog v-if="modal === 'materials'" :title="material ? '知识点详情' : '课程资料'" @close="close">
      <p v-if="loadingMaterial" class="empty-small" role="status">正在读取资料…</p>
      <p v-else-if="resourceError" class="inline-alert" role="alert">{{ resourceError }}</p>
      <article v-else-if="material" class="material-detail">
        <div class="detail-meta">{{ material.chapter }} <span>{{ material.ref }}</span></div>
        <h3>{{ material.title }}</h3><p>{{ material.summary }}</p><p>{{ material.content }}</p>
        <button class="button outline" type="button" @click="seeMaterials()">查看全部资料 <ArrowRight :size="15" /></button>
      </article>
      <template v-else>
        <label class="search"><Search :size="18" /><input v-model="search" placeholder="搜索章节、标题或出处" aria-label="搜索课程资料"></label>
        <div class="material-list">
          <button v-for="item in filteredMaterials" :key="item.ref" type="button" @click="seeMaterials(item.ref)">
            <div><strong>{{ item.title }}</strong><p>{{ item.summary }}</p></div><span>{{ item.chapter }}</span><ArrowRight :size="16" />
          </button>
          <p v-if="!filteredMaterials.length" class="empty-small">没有匹配的知识点。</p>
        </div>
      </template>
    </PanelDialog>

    <PanelDialog v-if="modal === 'schedule'" title="本地日程" wide @close="close">
      <p v-if="error" class="inline-alert" role="alert">{{ error }}</p>
      <div v-if="schedule" class="schedule-meta"><span class="pill" :class="schedule.synced ? 'done' : 'late'">
        {{ schedule.synced ? '已同步' : '文件未同步' }}</span><span>{{ schedule.message }}</span>
        <button class="button outline small" type="button" :disabled="!!busy" @click="syncSchedule"><RefreshCw :size="15" />
          {{ schedule.synced ? '同步日程' : '重试同步' }}</button></div>
      <div class="schedule-table" v-if="scheduleRows.length"><table><thead><tr>
        <th>任务</th><th>日期</th><th>分钟</th><th>资料</th><th>状态</th>
      </tr></thead><tbody><tr v-for="row in scheduleRows" :key="row[1]">
        <td>{{ row[2] }}</td><td>{{ row[3] }}</td><td>{{ row[4] }}</td><td><button class="ref-link" type="button" @click="seeMaterials(row[5])">{{ row[5] }}</button></td>
        <td>{{ row[6] === 'COMPLETED' ? '已完成' : '未完成' }}</td>
      </tr></tbody></table></div>
      <p v-else class="empty-small">{{ busy ? '正在读取日程…' : '当前没有已确认的日程任务。' }}</p>
    </PanelDialog>

    <PanelDialog v-if="modal === 'reminders'" title="逾期提醒" @close="close">
      <TaskGroups v-if="reminders.length" :tasks="reminders" :busy="!!busy" @material="seeMaterials" @complete="complete" />
      <p v-else class="empty-small">当前没有逾期任务。</p>
    </PanelDialog>

    <PanelDialog v-if="modal === 'replan'" title="重新安排剩余任务" @close="close">
      <p class="form-hint">保留 {{ progress?.completed ?? 0 }} 项已完成任务，只调整 {{ progress?.pending ?? 0 }} 项剩余任务。</p>
      <form class="app-form" @submit.prevent="submitReplan">
        <div class="form-pair">
          <label>工作日可用分钟<input v-model.number="replanInput.weekdayMinutes" type="number" min="0" max="1440" required></label>
          <label>周末可用分钟<input v-model.number="replanInput.weekendMinutes" type="number" min="0" max="1440" required></label>
        </div>
        <label>调整要求<textarea v-model="replanInput.instruction" rows="3" maxlength="4000" placeholder="例如：优先安排逾期任务"></textarea></label>
        <div v-if="error" class="inline-alert" role="alert"><TriangleAlert :size="17" />{{ error }}</div>
        <button type="submit" class="button primary form-submit" :disabled="!!busy"><Sparkles :size="17" />{{ busy || '生成重排方案' }}</button>
      </form>
    </PanelDialog>

    <PanelDialog v-if="modal === 'draft'" title="按条件生成计划" @close="close">
      <form class="app-form" @submit.prevent="submitDraft">
        <label>复习目标<input v-model="draft.goal" maxlength="500" placeholder="例如：复习集合、并发和 JDBC" required></label>
        <div class="form-pair"><label>开始日期<input v-model="draft.startDate" type="date" required></label>
          <label>考试日期<input v-model="draft.examDate" type="date" required></label></div>
        <div class="form-pair"><label>工作日可用分钟<input v-model.number="draft.weekdayMinutes" type="number" min="0" max="1440" required></label>
          <label>周末可用分钟<input v-model.number="draft.weekendMinutes" type="number" min="0" max="1440" required></label></div>
        <label>学习偏好<textarea v-model="draft.preferences" rows="2" maxlength="500" placeholder="可选"></textarea></label>
        <p v-if="error" class="inline-alert" role="alert">{{ error }}</p>
        <button type="submit" class="button primary form-submit" :disabled="!!busy"><ArrowDown :size="17" />{{ busy || '生成复习方案' }}</button>
      </form>
    </PanelDialog>
  </main>
</template>
