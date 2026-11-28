import { onBeforeUnmount, shallowRef, watch } from 'vue'
import { useAiStore, type AiPageContext } from './use-ai-store'
import type { AiScopeRef } from '../../api/ai'

export function useAiScope(getContext: () => AiPageContext | null): void {
  const store = useAiStore()
  const previousScope = shallowRef<AiScopeRef | null>(store.context?.scopeRef ?? null)
  watch(getContext, next => {
    if (next === null) {
      if (previousScope.value !== null && store.context?.scopeRef === previousScope.value) store.clearContext()
      previousScope.value = null
      return
    }
    previousScope.value = next.scopeRef
    store.setContext(next)
  }, { immediate: true, deep: true })
  onBeforeUnmount(() => {
    if (previousScope.value !== null && store.context?.scopeRef === previousScope.value) store.clearContext()
  })
}
