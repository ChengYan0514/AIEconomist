export type ThinkingStyle =
  | "AUTO"
  | "THINKING_OBJECT"
  | "ENABLE_THINKING"
  | "CHAT_TEMPLATE_KWARGS"
  | "OLLAMA_THINK"
  | "REASONING_EFFORT"
  | "NONE"

export interface ServiceSettingsView {
  mineru: { url: string; tier: string; timeoutSeconds: number }
  causal: { enabled: boolean; url: string; defaultMode: "RAW" | "STANDARDIZED"; maxCalls: number }
  chat: {
    baseUrl: string
    model: string
    apiKeyConfigured: boolean
    apiKeyMask: string
    enableThinking: boolean
    thinkingStyle: ThinkingStyle
    effectiveThinkingStyle: ThinkingStyle
  }
  embedding: {
    baseUrl: string
    model: string
    apiKeyConfigured: boolean
    apiKeyMask: string
  }
  vector: { enabled: boolean; baseUrl: string; model: string; dimension: number; apiKeyConfigured: boolean; apiKeyMask: string }
  updatedAt: string | null
  updatedBy: string | null
}

export interface ProbeResult {
  ok: boolean
  latencyMs: number
  message: string
  detail: string
}

type ModelCredentials = { baseUrl: string; model: string; apiKey: string; clearApiKey: boolean }

export type SettingsDraft = {
  mineru: { url: string; tier: string; timeoutSeconds: string }
  causal: { enabled: boolean; url: string; defaultMode: ServiceSettingsView["causal"]["defaultMode"]; maxCalls: string }
  chat: ModelCredentials & { enableThinking: boolean; thinkingStyle: ThinkingStyle }
  embedding: ModelCredentials
  vector: ModelCredentials & { enabled: boolean }
}

export function settingsDraft(view: ServiceSettingsView): SettingsDraft {
  const credentials = { apiKey: "", clearApiKey: false }
  return {
    mineru: { ...view.mineru, timeoutSeconds: String(view.mineru.timeoutSeconds) },
    causal: { ...view.causal, maxCalls: String(view.causal.maxCalls) },
    chat: { baseUrl: view.chat.baseUrl, model: view.chat.model,
      enableThinking: view.chat.enableThinking, thinkingStyle: view.chat.thinkingStyle, ...credentials },
    embedding: { baseUrl: view.embedding.baseUrl, model: view.embedding.model, ...credentials },
    vector: { enabled: view.vector.enabled, baseUrl: view.vector.baseUrl, model: view.vector.model, ...credentials },
  }
}

export function settingsPayload(draft: SettingsDraft) {
  const { mineru, causal, chat, embedding, vector } = draft
  return {
    mineru: { ...mineru, url: mineru.url.trim(), timeoutSeconds: Number(mineru.timeoutSeconds) || 3600 },
    causal: { ...causal, url: causal.url.trim(), maxCalls: Number(causal.maxCalls) || 2000 },
    chat: { ...chat, baseUrl: chat.baseUrl.trim(), model: chat.model.trim() },
    embedding: { ...embedding, baseUrl: embedding.baseUrl.trim(), model: embedding.model.trim() },
    vector,
  }
}
