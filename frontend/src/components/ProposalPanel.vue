<script setup lang="ts">
import { ArrowRight, Check, ChevronDown, GitCompareArrows, ListChecks, Pencil, RefreshCw, TriangleAlert } from '@lucide/vue'
import TaskGroups from './TaskGroups.vue'
import { shortDate } from '../composables/studyFormat'
import type { Proposal } from '../types/study'

defineProps<{ proposal: Proposal; stale: boolean; busy: boolean }>()
const emit = defineEmits<{ confirm: []; reject: []; edit: []; reload: []; regenerate: []; material: [ref: string] }>()
</script>

<template>
  <section id="pending-proposal" class="panel proposal-panel" aria-labelledby="proposal-title">
    <header class="panel-head">
      <div class="panel-identity"><div class="panel-symbol purple"><GitCompareArrows :size="19" /></div><div>
        <h2 id="proposal-title">{{ proposal.kind === 'REPLAN' ? '剩余任务重排' : '复习计划预览' }}</h2>
        <p>{{ proposal.candidate.constraints.goal }}</p>
      </div></div>
      <span class="pill" :class="stale ? 'late' : 'review'">{{ stale ? '方案已过期' : '待确认' }}</span>
    </header>
    <div class="proposal-body">
      <div v-if="stale" class="inline-alert" role="alert"><TriangleAlert :size="17" /> 当前计划已更新，请重新生成方案。</div>
      <div v-for="warning in proposal.validation.warnings" :key="warning" class="inline-alert"><TriangleAlert :size="17" /> {{ warning }}</div>
      <div class="proposal-facts">
        <span><ListChecks :size="15" /> {{ proposal.tasks.length }} 项任务</span>
        <span>考试 {{ shortDate(proposal.candidate.constraints.examDate) }}</span>
        <span>工作日 {{ proposal.candidate.constraints.weekdayMinutes }} 分钟 / 周末 {{ proposal.candidate.constraints.weekendMinutes }} 分钟</span>
        <span :class="proposal.validation.valid ? 'valid' : ''"><Check v-if="proposal.validation.valid" :size="15" />
          {{ proposal.validation.valid ? '方案校验通过' : '方案校验未通过' }}</span>
      </div>
      <div v-if="proposal.changes.length && (proposal.kind !== 'CREATE' || proposal.changes.some(change => change.oldDate))"
        class="change-list" aria-label="方案差异">
        <h3>方案差异</h3>
        <div v-for="change in proposal.changes" :key="change.taskId" class="change">
          <span>{{ change.title }}</span>
          <div v-if="change.type === 'UPDATED'" class="date-change">
            <span>{{ change.oldDate ? shortDate(change.oldDate) : '—' }}</span><ArrowRight :size="15" />
            <strong>{{ change.newDate ? shortDate(change.newDate) : '—' }}</strong>
          </div>
          <span v-else class="pill" :class="change.type === 'REMOVED' ? 'late' : 'review'">{{ change.type === 'REMOVED' ? '移除' : '新增' }}</span>
        </div>
      </div>
      <details class="proposal-tasks" open>
        <summary>候选任务与每日用时 <ChevronDown :size="17" /></summary>
        <TaskGroups :tasks="proposal.tasks" preview :locked="proposal.kind === 'REPLAN'" @material="emit('material', $event)" />
      </details>
    </div>
    <footer class="proposal-actions">
      <button type="button" class="button quiet small" :disabled="busy" @click="emit('reload')" aria-label="刷新方案" title="刷新方案"><RefreshCw :size="16" /></button>
      <button type="button" class="button quiet" :disabled="busy" @click="emit('reject')">拒绝方案</button>
      <button v-if="stale" type="button" class="button outline" :disabled="busy" @click="emit('regenerate')">重新生成</button>
      <button v-else type="button" class="button outline" :disabled="busy" @click="emit('edit')"><Pencil :size="15" /> 修改方案</button>
      <button type="button" class="button primary" :disabled="busy || stale || !proposal.validation.valid"
        @click="emit('confirm')"><Check :size="17" /> 确认方案</button>
    </footer>
  </section>
</template>
