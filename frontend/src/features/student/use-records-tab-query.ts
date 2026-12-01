import { computed, ref, watch } from 'vue'
import { useAuthStore, type RequestPhase } from '../../stores/auth'
import { usePageQuery } from '../courses/use-page-query'

/** 仅在学习记录 Hub 的当前视图存续期间复用最近一次同键、同账号的结果。
 * 重新激活时仍以服务端刷新为准，换筛选/课程/分页不展示旧键的数据。
 */
export function useRecordsTabQuery<T>(
  active: () => boolean,
  key: () => string | null,
  loader: (signal: AbortSignal) => Promise<T>,
) {
  const auth = useAuthStore()
  const startedKey = ref<string | null>(null)
  const snapshotUsable = ref(false)
  const query = usePageQuery(async signal => {
    const requestedKey = key()
    if (requestedKey === null) throw new Error('链接无效')
    startedKey.value = requestedKey
    return { key: requestedKey, value: await loader(signal) }
  })
  // 权限/网络失败之后不得在下一次刷新中重新展示上一个成功快照。
  watch(query.status, phase => {
    if (phase === 'success') snapshotUsable.value = true
    else if (phase === 'error' || phase === 'idle') snapshotUsable.value = false
  }, { flush: 'sync' })
  const data = computed(() => {
    const result = query.data.value
    return snapshotUsable.value && result !== null && result.key === key() ? result.value : null
  })
  const refreshing = computed(() => startedKey.value === key() && query.status.value === 'loading' && data.value !== null)
  const status = computed<RequestPhase>(() => {
    if (key() === null) return 'idle'
    if (startedKey.value !== key() || query.status.value === 'idle') return 'loading'
    return refreshing.value ? 'success' : query.status.value
  })
  const error = computed(() => startedKey.value === key() ? query.error.value : null)

  watch([active, key, () => auth.identity?.id], ([visible, requestedKey, userId]) => {
    if (visible && requestedKey !== null && userId) void query.load()
    else query.cancelPending()
  }, { immediate: true, flush: 'post' })

  return { data, status, error, refreshing, load: query.load }
}
