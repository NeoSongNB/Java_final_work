<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ArrowUp, BookOpenCheck, Bot, ChevronRight, ClipboardList, LoaderCircle, Plus, Sparkles } from '@lucide/vue'
import type { ChatTarget } from '../composables/useStudy'
import type { Message } from '../types/study'

const props = defineProps<{
  messages: Message[]; busy: string; session: boolean; pending: boolean; target: ChatTarget
}>()
const emit = defineEmits<{ send: [text: string]; create: []; structured: []; target: [value: ChatTarget]; proposal: [] }>()
const input = defineModel<string>('text', { required: true })
const panel = ref<HTMLElement>()
const composer = ref<HTMLTextAreaElement>()
const starters = [
  { title: '制定复习计划', text: '下周考 Java，工作日每天只有45分钟', icon: ClipboardList },
  { title: '查看学习进度', text: '查看当前计划的学习进度', icon: BookOpenCheck },
]
const placeholder = computed(() => props.target === 'draft' ? '描述想调整的任务和日期…'
  : props.target === 'plan' ? '说明想怎样修改正式计划…' : '输入复习目标或调整要求…')

function submit() {
  const text = input.value.trim()
  if (text && !props.busy) emit('send', text)
}
function keydown(event: KeyboardEvent) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing && event.keyCode !== 229) {
    event.preventDefault()
    submit()
  }
}
function fill(text: string) {
  input.value = text
  composer.value?.focus()
}
defineExpose({ focus: () => composer.value?.focus() })
watch(() => [props.messages.length, props.busy], async () => {
  await nextTick()
  if (panel.value) panel.value.scrollTop = panel.value.scrollHeight
}, { flush: 'post' })
</script>

<template>
  <section class="panel chat-panel" aria-labelledby="chat-title">
    <header class="panel-head">
      <div class="panel-identity"><div class="panel-symbol"><Sparkles :size="19" /></div><div>
        <h2 id="chat-title">AI 对话</h2><p>{{ session ? '当前会话' : '复习计划、任务与进度' }}</p>
      </div></div>
      <button type="button" class="button quiet small" :disabled="!!busy" @click="emit('create')"><Plus :size="16" /> 新建会话</button>
    </header>
    <div ref="panel" class="chat-scroll" aria-live="polite">
      <div v-if="!messages.length" class="chat-empty">
        <div class="assistant-mark"><Bot :size="27" /></div>
        <h3>今天想复习什么？</h3>
        <p>告诉我考试时间、每天可以学习多久，以及想重点复习的章节。</p>
        <div class="starters">
          <button v-for="item in starters" :key="item.title" type="button" :disabled="!!busy" @click="fill(item.text)">
            <component :is="item.icon" :size="17" /><span>{{ item.title }}</span><ChevronRight :size="15" />
          </button>
        </div>
      </div>
      <div v-for="(item, index) in messages" :key="index" :class="['chat-entry', item.role]">
        <span v-if="item.role === 'assistant'" class="chat-avatar" aria-hidden="true"><Sparkles :size="15" /></span>
        <div class="chat-bubble">
          <p>{{ item.message }}</p>
          <button v-if="item.role === 'assistant' && item.kind === 'PROPOSAL' && pending" type="button"
            class="text-button" @click="emit('proposal')">查看待确认方案 <ChevronRight :size="15" /></button>
          <p v-if="item.role === 'assistant' && item.kind === 'PLAN' && item.plan" class="reply-detail">
            {{ item.plan.goal }}，共 {{ item.plan.tasks.length }} 项任务
          </p>
          <p v-if="item.role === 'assistant' && item.kind === 'PROGRESS' && item.progress" class="reply-detail">
            已完成 {{ item.progress.completed }} / {{ item.progress.total }}，逾期 {{ item.progress.overdue }}
          </p>
        </div>
      </div>
      <div v-if="busy.includes('助理') || busy.includes('生成') || busy.includes('重排')" class="typing">
        <LoaderCircle :size="16" class="spinning" /> {{ busy }}…
      </div>
    </div>
    <form class="composer" @submit.prevent="submit">
      <div v-if="target !== 'assistant'" class="composer-scope">
        {{ target === 'draft' ? '正在修改候选方案' : '正在修改正式计划' }}
        <button class="text-button" type="button" :disabled="!!busy" @click="emit('target', 'assistant')">返回对话</button>
      </div>
      <textarea ref="composer" v-model="input" maxlength="4000" rows="3" :placeholder="placeholder"
        aria-label="复习对话输入" @keydown="keydown"></textarea>
      <div class="composer-actions">
        <button type="button" class="text-button dim" :disabled="!!busy" @click="emit('structured')">
          <ClipboardList :size="16" /> 按条件生成
        </button>
        <button type="submit" aria-label="发送消息" title="发送消息" class="send" :disabled="!!busy || !input.trim()">
          <ArrowUp :size="20" />
        </button>
      </div>
    </form>
  </section>
</template>
