<template>
  <div class="log-viewer">
    <div class="toolbar">
      <div class="breadcrumb">{{ t('log.title') }}</div>
      <div class="toolbar-actions">
        <n-button size="small" @click="clearLogs">{{ t('log.clear') }}</n-button>
        <n-button size="small" @click="emit('back')">{{ t('node.back') }}</n-button>
      </div>
    </div>
    <div class="log-scroll">
      <n-virtual-list
        v-if="logs.length"
        ref="listRef"
        :items="logs"
        :item-size="20"
        :item-resizable="true"
        key-field="id"
        class="log-virtual"
      >
        <template #default="{ item }">
          <div class="log-line">{{ item.text }}</div>
        </template>
      </n-virtual-list>
      <div v-else class="log-empty">{{ t('log.empty') }}</div>
      <div class="log-status">{{ statusText }}</div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { NButton, NVirtualList } from 'naive-ui'
import { t } from '../i18n.ts'
import { api } from '../api.ts'

const emit = defineEmits(['back'])
const MAX_LINES = 10000
const POLL_INTERVAL_MS = 1000

const logs = ref<{ id: number; text: string }[]>([])
const status = ref<'connecting' | 'streaming' | 'retrying'>('connecting')
const listRef = ref<any>(null)

// Byte offset of the log file that we already rendered. -1 asks the backend
// for the newest lines, which is also what happens after a log rotation.
let offset = -1
let timer: ReturnType<typeof setInterval> | null = null
let nextId = 0
let disposed = false
let polling = false

const statusText = computed(() => {
  if (status.value === 'streaming') return t('log.streaming')
  if (status.value === 'retrying') return t('log.retrying')
  return t('log.connecting')
})

onMounted(() => {
  void poll()
  timer = setInterval(() => void poll(), POLL_INTERVAL_MS)
})

onUnmounted(() => {
  disposed = true
  if (timer) {
    clearInterval(timer)
    timer = null
  }
})

async function poll() {
  if (disposed || polling) return
  polling = true
  try {
    const result = await api.tailLogs(offset)
    if (disposed) return
    if (result?.reset) {
      logs.value = []
    }
    const incoming: string[] = result?.lines ?? []
    if (incoming.length) {
      for (const text of incoming) {
        logs.value.push({ id: ++nextId, text })
      }
      if (logs.value.length > MAX_LINES) {
        logs.value.splice(0, logs.value.length - MAX_LINES)
      }
      await nextTick()
      listRef.value?.scrollTo?.({ position: 'bottom' })
    }
    if (typeof result?.offset === 'number') {
      offset = result.offset
    }
    status.value = 'streaming'
  } catch {
    // The service is starting up or went away; keep the last offset so the
    // next poll resumes exactly where this one stopped.
    if (!disposed) status.value = 'retrying'
  } finally {
    polling = false
  }
}

function clearLogs() {
  logs.value = []
}
</script>

<style scoped>
.log-viewer {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.toolbar {
  display: flex;
  align-items: center;
  padding: 8px 12px;
  background: var(--bg-secondary);
  border-bottom: 1px solid var(--border-color);
  gap: 8px;
  min-height: 40px;
  flex-shrink: 0;
}
.breadcrumb {
  font-size: 13px;
  color: var(--text-secondary);
  flex: 1;
}
.toolbar-actions {
  display: flex;
  gap: 4px;
}
.log-scroll {
  flex: 1;
  min-height: 0;
  position: relative;
  background: var(--bg-primary);
}
.log-virtual {
  height: 100%;
}
.log-line {
  padding: 0 8px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 20px;
  white-space: pre-wrap;
  word-break: break-all;
  color: var(--text-primary);
}
.log-empty {
  padding: 24px;
  text-align: center;
  color: var(--text-muted);
  font-size: 12px;
}
.log-status {
  position: absolute;
  left: 8px;
  bottom: 4px;
  padding: 2px 7px;
  border-radius: 4px;
  background: var(--bg-secondary);
  color: var(--text-muted);
  font-size: 10px;
  pointer-events: none;
}
</style>
