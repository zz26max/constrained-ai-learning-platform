import type { components, operations, paths } from './generated/schema'
import type { ApiClient, ApiResult, OperationSpec, RequestOptions } from './client'

type Schemas = components['schemas']

export type AiScopeRef = Schemas['AiScopeRef']
export type AiScopeType = Schemas['AiScopeType']
export type AiAction = Schemas['AiAction']
export type AiCapabilitiesDTO = Schemas['AiCapabilitiesDTO']
export type AiConversationDTO = Schemas['AiConversationDTO']
export type AiConversationPage = Schemas['AiConversationPage']
export type AiMessageDTO = Schemas['AiMessageDTO']
export type AiMessagePage = Schemas['AiMessagePage']
export type AiMessageWrite = Schemas['AiMessageWrite']
export type AiRequestDTO = Schemas['AiRequestDTO']
export type AiAcceptedDTO = Schemas['AiAcceptedDTO']

export type AiOperationId = keyof Pick<operations,
  | 'getAiCapabilities'
  | 'listAiConversations'
  | 'createAiConversation'
  | 'listAiMessages'
  | 'sendAiMessage'
  | 'getAiRequest'
>

type AiPayloads = { [K in AiOperationId]: Schemas[`Response_${K}`]['data'] }
type AiSpecs = { [K in AiOperationId]: OperationSpec & { id: K; path: keyof paths } }
export type AiRequestOptions = Pick<RequestOptions, 'signal' | 'csrfToken'>

export const AI_SPECS = {
  getAiCapabilities: { id: 'getAiCapabilities', method: 'GET', path: '/api/v1/ai/capabilities', csrf: false },
  listAiConversations: { id: 'listAiConversations', method: 'GET', path: '/api/v1/ai/conversations', csrf: false },
  createAiConversation: { id: 'createAiConversation', method: 'POST', path: '/api/v1/ai/conversations', csrf: true },
  listAiMessages: { id: 'listAiMessages', method: 'GET', path: '/api/v1/ai/conversations/{conversationRef}/messages', csrf: false },
  sendAiMessage: { id: 'sendAiMessage', method: 'POST', path: '/api/v1/ai/conversations/{conversationRef}/messages', csrf: true },
  getAiRequest: { id: 'getAiRequest', method: 'GET', path: '/api/v1/ai/requests/{requestRef}', csrf: false },
} satisfies AiSpecs

function pageQuery(query: { page?: number; pageSize?: number }): Record<string, string> {
  return {
    ...(query.page === undefined ? {} : { page: String(query.page) }),
    ...(query.pageSize === undefined ? {} : { pageSize: String(query.pageSize) }),
  }
}

export function aiScopeQuery(scope: AiScopeRef): Record<string, string> {
  const query: Record<string, string> = { scopeType: scope.scopeType }
  if (scope.objectId) query['objectId'] = scope.objectId
  if (scope.offeringId) query['offeringId'] = scope.offeringId
  return query
}

export class AiApi {
  constructor(private readonly client: ApiClient) {}

  private request<K extends AiOperationId>(
    operationId: K,
    options: AiRequestOptions,
    reference?: string,
    body?: unknown,
    query?: Record<string, string>,
  ): Promise<ApiResult<AiPayloads[K]>> {
    const spec = AI_SPECS[operationId]
    const path = reference === undefined ? spec.path : spec.path.replace(/\{[^}]+\}/, encodeURIComponent(reference))
    return this.client.request<AiPayloads[K]>({ ...spec, path }, {
      ...options,
      ...(body === undefined ? {} : { body }),
      ...(query === undefined ? {} : { query }),
    })
  }

  getCapabilities(scope: AiScopeRef, options: AiRequestOptions = {}): Promise<ApiResult<AiPayloads['getAiCapabilities']>> {
    return this.request('getAiCapabilities', options, undefined, undefined, aiScopeQuery(scope))
  }

  listConversations(scope: AiScopeRef, query: { page?: number; pageSize?: number } = {}, options: AiRequestOptions = {}): Promise<ApiResult<AiPayloads['listAiConversations']>> {
    return this.request('listAiConversations', options, undefined, undefined, { ...aiScopeQuery(scope), ...pageQuery(query) })
  }

  createConversation(scope: AiScopeRef, options: AiRequestOptions = {}): Promise<ApiResult<AiPayloads['createAiConversation']>> {
    return this.request('createAiConversation', options, undefined, { scopeRef: scope })
  }

  listMessages(conversationRef: string, query: { page?: number; pageSize?: number } = {}, options: AiRequestOptions = {}): Promise<ApiResult<AiPayloads['listAiMessages']>> {
    return this.request('listAiMessages', options, conversationRef, undefined, pageQuery(query))
  }

  sendMessage(conversationRef: string, body: AiMessageWrite, options: AiRequestOptions = {}): Promise<ApiResult<AiPayloads['sendAiMessage']>> {
    return this.request('sendAiMessage', options, conversationRef, body)
  }

  getRequest(requestRef: string, options: AiRequestOptions = {}): Promise<ApiResult<AiPayloads['getAiRequest']>> {
    return this.request('getAiRequest', options, requestRef)
  }
}
