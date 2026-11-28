<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import AppIcon from '../../components/AppIcon.vue'
import AiAssistantPanel from './AiAssistantPanel.vue'
import { useAiStore } from './use-ai-store'

const store = useAiStore()
const launcher = ref<HTMLButtonElement | null>(null)
const drawer = ref<HTMLElement | null>(null)
const compact = ref(false)
const visible = computed(() => store.context !== null && !store.context.inline)

function mediaChanged(event: MediaQueryListEvent): void { compact.value = event.matches }
function onKeydown(event: KeyboardEvent): void {
  // Native modal dialogs (including a citation opened from this panel) own
  // Escape and focus navigation until they close.
  if (!store.open || event.defaultPrevented || document.querySelector('dialog[open]')) return
  if (event.key === 'Escape') {
    event.preventDefault()
    store.closePanel()
    void nextTick(() => launcher.value?.focus())
    return
  }
  if (!compact.value || event.key !== 'Tab' || drawer.value === null) return
  const focusable = [...drawer.value.querySelectorAll<HTMLElement>('a[href], button:not(:disabled), textarea:not(:disabled), select:not(:disabled), input:not(:disabled), summary, [tabindex="0"]')]
    .filter(element => element.getClientRects().length > 0)
  if (focusable.length === 0) return
  const first = focusable[0]!
  const last = focusable[focusable.length - 1]!
  if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus() }
  else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus() }
}

function close(): void {
  store.closePanel()
  void nextTick(() => launcher.value?.focus())
}

watch(() => store.open, async open => {
  if (!open || !compact.value) return
  await nextTick()
  if (drawer.value?.contains(document.activeElement)) return
  drawer.value?.querySelector<HTMLElement>('a[href], button:not(:disabled), textarea:not(:disabled), select:not(:disabled), input:not(:disabled), summary, [tabindex="0"]')?.focus()
})

onMounted(() => {
  const media = window.matchMedia('(max-width: 1199px)')
  compact.value = media.matches
  if (typeof media.addEventListener === 'function') media.addEventListener('change', mediaChanged)
  else if (typeof media.addListener === 'function') media.addListener(mediaChanged)
  window.addEventListener('keydown', onKeydown)
  onBeforeUnmount(() => {
    if (typeof media.removeEventListener === 'function') media.removeEventListener('change', mediaChanged)
    else if (typeof media.removeListener === 'function') media.removeListener(mediaChanged)
    window.removeEventListener('keydown', onKeydown)
  })
})
</script>

<template>
  <div v-if="visible" class="ai-host">
    <Transition name="ai-host-backdrop">
      <div v-show="store.open" class="ai-host-backdrop" aria-hidden="true" @click="close"></div>
    </Transition>
    <Transition name="ai-host">
      <aside v-show="store.open" id="ai-assistant-panel" ref="drawer" class="ai-host-panel" role="dialog" :aria-modal="compact && store.open ? 'true' : 'false'" :aria-hidden="!store.open" :inert="!store.open" aria-label="学习助手">
        <AiAssistantPanel @close="close" />
      </aside>
    </Transition>
    <Transition name="ai-launcher">
      <button ref="launcher" class="ai-launcher" v-show="!store.open" type="button" aria-expanded="false" aria-label="学习助手" aria-controls="ai-assistant-panel" @click="store.openPanel()">
        <AppIcon name="spark" :size="20" />
        <span>学习助手</span>
      </button>
    </Transition>
  </div>
</template>
