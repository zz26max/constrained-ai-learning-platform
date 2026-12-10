<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { buildWebPreview, previewMessage } from './web-preview'
import { trackLearningEvent } from '../analytics/reporter'
const props = defineProps<{ files: Record<string, string>; offeringId?: string; assignmentId?: string; mobile?: boolean }>()
const frame = ref<HTMLIFrameElement | null>(null), source = ref(''), nonce = ref(''), message = ref('')
function preview(): void {
  nonce.value = crypto.randomUUID(); source.value = buildWebPreview(props.files, nonce.value); message.value = '正在加载预览…'
  if (props.offeringId !== undefined && props.assignmentId !== undefined) {
    trackLearningEvent({ type: 'preview_opened', offeringId: props.offeringId, assignmentId: props.assignmentId, viewport: props.mobile ? 'mobile' : 'desktop' })
  }
}
function reset(): void { source.value = ''; nonce.value = ''; message.value = '' }
function receive(event: MessageEvent): void {
  if (!source.value || event.source !== frame.value?.contentWindow) return
  const text = previewMessage(event.data, nonce.value)
  if (text !== null) message.value = text
}
window.addEventListener('message', receive)
onBeforeUnmount(() => { window.removeEventListener('message', receive); reset() })
defineExpose({ run: preview })
</script>
<template>
  <section class="preview" aria-label="Web 隔离预览">
    <p v-if="message" class="meta preview-status" role="status">{{ message }}</p>
    <div v-if="source" class="preview-viewport">
      <iframe
        :key="nonce"
        ref="frame"
        :class="{ 'is-mobile': mobile }"
        title="学生作品隔离预览"
        sandbox="allow-scripts"
        referrerpolicy="no-referrer"
        :srcdoc="source"
      />
    </div>
  </section>
</template>
<style scoped>
.preview { display: flex; flex: 1; flex-direction: column; min-height: 0; }
.preview-status { margin: 0; padding: var(--space-1) var(--space-3); }
.preview-viewport { display: flex; flex: 1; min-height: 0; overflow: auto; background: var(--sunken); }
.preview-viewport iframe { display: block; flex: none; width: 100%; height: 100%; margin-inline: auto; border: 0; background: #fff; }
.preview-viewport iframe.is-mobile { width: 390px; }
</style>
