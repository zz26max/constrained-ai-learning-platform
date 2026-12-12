<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import AppIcon from '../../components/AppIcon.vue'
import AiAssistantPanel from './AiAssistantPanel.vue'
import { useAiStore } from './use-ai-store'

defineProps<{ inHeader?: boolean }>()
const store = useAiStore()
const launcher = ref<HTMLButtonElement | null>(null)
const drawer = ref<HTMLElement | null>(null)
const visible = computed(() => store.context !== null && !store.context.inline)
const docked = computed(() => !store.expanded)
const compact = ref(false)
const modal = computed(() => !docked.value || compact.value)

function mediaChanged(event: MediaQueryListEvent): void { compact.value = event.matches }
function onKeydown(event: KeyboardEvent): void {
  // Native modal dialogs (including a citation opened from this panel) own
  // Escape and focus navigation until they close.
  if (!store.open || event.defaultPrevented || document.querySelector('dialog[open]')) return
  if (event.key === 'Escape') {
    event.preventDefault()
    const menu = drawer.value?.querySelector<HTMLDetailsElement>('details[data-ai-menu][open]')
    if (menu) {
      menu.open = false
      menu.querySelector('summary')?.focus()
      return
    }
    if (store.expanded) {
      store.toggleExpanded()
      void nextTick(() => drawer.value?.querySelector<HTMLElement>('.ai-expand')?.focus())
      return
    }
    store.closePanel()
    void nextTick(() => launcher.value?.focus())
    return
  }
  if (!modal.value || event.key !== 'Tab' || drawer.value === null) return
  const focusable = [...drawer.value.querySelectorAll<HTMLElement>('a[href], button:not(:disabled), textarea:not(:disabled), select:not(:disabled), input:not(:disabled), summary, [tabindex="0"]')]
    .filter(element => element.getClientRects().length > 0)
  if (focusable.length === 0) return
  const first = focusable[0]!
  const last = focusable[focusable.length - 1]!
  if (!drawer.value.contains(document.activeElement)) { event.preventDefault(); (event.shiftKey ? last : first).focus() }
  else if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus() }
  else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus() }
}

function close(): void {
  store.closePanel()
  void nextTick(() => launcher.value?.focus())
}

watch([() => store.open, modal], async ([open, isModal]) => {
  if (!open || !isModal) return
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
    <Transition v-if="docked" name="ai-host-backdrop">
      <div v-show="store.open" class="ai-host-backdrop" aria-hidden="true" @click="close"></div>
    </Transition>
    <Transition name="ai-host">
      <aside v-show="store.open" id="ai-assistant-panel" ref="drawer" class="ai-host-panel" :class="{ 'ai-host-docked': docked }" role="dialog" :aria-modal="modal && store.open ? 'true' : 'false'" :aria-hidden="!store.open" :inert="!store.open" aria-label="学习助手">
        <AiAssistantPanel expandable :fullscreen="!docked" @close="close" />
      </aside>
    </Transition>
    <Teleport to="#ai-header-slot" :disabled="!inHeader">
      <Transition name="ai-launcher">
        <button ref="launcher" class="ai-launcher" v-show="!store.open" type="button" aria-expanded="false" aria-label="学习助手" title="学习助手" aria-controls="ai-assistant-panel" @click="store.openPanel()">
          <AppIcon name="spark" :size="inHeader ? 20 : 24" /><span v-if="inHeader">学习助手</span>
        </button>
      </Transition>
    </Teleport>
  </div>
</template>
