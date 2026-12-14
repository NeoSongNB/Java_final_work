<script setup lang="ts">
import { computed } from 'vue'
import { BookOpen, Check, CircleCheck, Clock, LockKeyhole } from '@lucide/vue'
import { daySpan, shortDate, totalMinutes } from '../composables/studyFormat'
import type { Task } from '../types/study'

const props = defineProps<{ tasks: Task[]; preview?: boolean; locked?: boolean; busy?: boolean }>()
const emit = defineEmits<{ material: [ref: string]; complete: [task: Task] }>()
const groups = computed(() => daySpan(props.tasks))
</script>

<template>
  <div class="task-groups">
    <section v-for="[day, list] in groups" :key="day" class="day-group">
      <div class="day-head"><h4>{{ shortDate(day) }}</h4><span><Clock :size="14" /> {{ totalMinutes(list) }} 分钟</span></div>
      <article v-for="task in list" :key="task.id" class="task-row" :class="{ 'task-overdue': task.overdue }">
        <button v-if="!preview && task.status !== 'COMPLETED'" type="button" class="task-check"
          :aria-label="'完成 ' + task.title" :disabled="busy" @click="emit('complete', task)"><Check :size="14" /></button>
        <span v-else-if="task.status === 'COMPLETED'" class="task-check done" aria-hidden="true">
          <LockKeyhole v-if="preview && locked" :size="14" /><Check v-else :size="15" />
        </span>
        <span v-else class="task-dot" aria-hidden="true"></span>
        <div class="task-content">
          <strong>{{ task.title }}</strong>
          <div class="task-meta"><span><Clock :size="13" />{{ task.estimatedMinutes }} 分钟</span>
            <button type="button" class="ref-link" @click="emit('material', task.sourceRef)" :aria-label="'查看资料 ' + task.sourceRef">
              <BookOpen :size="13" />{{ task.sourceRef }}
            </button>
          </div>
        </div>
        <span v-if="task.status === 'COMPLETED'" class="pill done">
          <LockKeyhole v-if="preview && locked" :size="13" /><CircleCheck v-else :size="13" />
          {{ preview && locked ? '已完成 · 锁定' : '已完成' }}
        </span>
        <span v-else class="pill" :class="task.overdue && !preview ? 'late' : 'pending'">{{ task.overdue && !preview ? '逾期' : preview ? '待确认' : '未完成' }}</span>
      </article>
    </section>
    <p v-if="!groups.length" class="empty-small">当前筛选条件下没有任务。</p>
  </div>
</template>
