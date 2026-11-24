import { ApiClient } from './client'
import type { ApiResult, OperationSpec, RequestOptions } from './client'
import type { components, operations } from './generated/schema'

type Schemas = components['schemas']

/** 判题证据页（学生本人的当前生效证据）。 */
export type JudgingEvidencePageDTO = Schemas['JudgingEvidencePage']
export type JudgingEvidenceItemDTO = Schemas['JudgingEvidenceItem']
export type JudgingEvidenceSummaryDTO = Schemas['JudgingEvidenceSummary']
export type JudgingEvidenceMatrixDTO = Schemas['JudgingEvidenceMatrix']

export type JudgingEvidenceQuery = NonNullable<
  operations['listMyKnowledgeEvidence']['parameters']['query']
>
export type JudgingEvidenceRequestOptions = Pick<RequestOptions, 'signal'>

const SPEC: OperationSpec & { id: 'listMyKnowledgeEvidence'; path: string } = {
  id: 'listMyKnowledgeEvidence',
  method: 'GET',
  path: '/api/v1/me/knowledge-evidence',
  csrf: false,
}

function queryStrings(query: JudgingEvidenceQuery): Record<string, string> {
  const result: Record<string, string> = {}
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== null && value !== '') result[key] = String(value)
  }
  return result
}

/**
 * 学生本人的判题证据。只读、无写操作、不需要 CSRF。
 *
 * 契约标注 `x-permission: 学生本人`：服务端只按会话身份查询，
 * 前端既没有、也不接受任何可以指定他人身份的入参。
 */
export class EvidenceApi {
  constructor(private readonly client: ApiClient) {}

  listMyKnowledgeEvidence(
    query: JudgingEvidenceQuery = {},
    options: JudgingEvidenceRequestOptions = {}
  ): Promise<ApiResult<JudgingEvidencePageDTO>> {
    return this.client.request<JudgingEvidencePageDTO>(SPEC, {
      ...options,
      query: queryStrings(query),
    })
  }
}

/**
 * 按运行模式构造。与 `createDefault*Api` 同构：mock 分支用动态导入，
 * 生产构建由 Rollup 消除（`scripts/check-no-mock.mjs` 兜底扫描）。
 */
export async function createDefaultEvidenceApi(): Promise<EvidenceApi> {
  if (import.meta.env.VITE_API_MODE === 'mock') {
    const { mockTransport } = await import('../mocks/index')
    return new EvidenceApi(new ApiClient(mockTransport))
  }
  const { realTransport } = await import('./real-transport')
  return new EvidenceApi(new ApiClient(realTransport))
}

let pending: Promise<EvidenceApi> | null = null

/** 页面级懒加载单例：避免每个组件各自重建客户端。 */
export function evidenceApi(): Promise<EvidenceApi> {
  pending ??= createDefaultEvidenceApi()
  return pending
}
