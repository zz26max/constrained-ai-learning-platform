import { onBeforeUnmount, watch } from 'vue'
import { useAiStore, type AiPageContext } from './use-ai-store'

export function useAiScope(getContext: () => AiPageContext | null): void {
  const store = useAiStore()
  let previous: AiPageContext | null = null
  watch(getContext, next => {
    if (next !== null) store.registerPage(next)
    else if (previous !== null) store.removePage(previous)
    previous = next
  }, { immediate: true, deep: true })
  onBeforeUnmount(() => {
    if (previous !== null) store.removePage(previous)
  })
}
