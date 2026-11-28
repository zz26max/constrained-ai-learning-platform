import { AiApi } from '../src/api/ai'
import { ApiClient } from '../src/api/client'
import { registerAiApi } from '../src/api'
import { mockTransport, resetMockAiState } from '../src/mocks'

resetMockAiState()
registerAiApi(new AiApi(new ApiClient(mockTransport)))
