<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { X } from '@lucide/vue'

defineProps<{ title: string; wide?: boolean }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
onMounted(() => dialog.value?.showModal())
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" class="dialog" :class="{ wide }" aria-labelledby="dialog-title"
      @cancel.prevent="emit('close')" @click.self="emit('close')">
      <section>
        <header class="dialog-header"><h2 id="dialog-title">{{ title }}</h2>
          <button type="button" class="icon-button" aria-label="关闭" @click="emit('close')"><X :size="20" /></button>
        </header>
        <div class="dialog-content"><slot /></div>
      </section>
    </dialog>
  </Teleport>
</template>
