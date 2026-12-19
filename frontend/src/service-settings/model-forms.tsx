import { Bot, Cpu, Eraser, PlugZap, Sliders } from "lucide-react"
import { Button } from "../components/ui/button"
import type { ServiceSettingsView, SettingsDraft, ThinkingStyle } from "./draft"
import { ProbeBanner, type ServiceProbes } from "./probes"

const THINKING_STYLES: { value: ThinkingStyle; label: string }[] = [
  { value: "AUTO", label: "自动按厂商识别（推荐）" },
  { value: "THINKING_OBJECT", label: "DeepSeek / 火山方舟 / 智谱（thinking.type）" },
  { value: "ENABLE_THINKING", label: "阿里云百炼 / 硅基流动（enable_thinking）" },
  { value: "CHAT_TEMPLATE_KWARGS", label: "本地 vLLM / SGLang（chat_template_kwargs.enable_thinking）" },
  { value: "OLLAMA_THINK", label: "本地 Ollama（think）" },
  { value: "REASONING_EFFORT", label: "OpenAI / Gemini 推理模型（reasoning_effort）" },
  { value: "NONE", label: "不发送思考参数（普通非推理模型）" },
]

const CHAT_PRESETS = [
  { label: "DeepSeek 官网", baseUrl: "https://api.deepseek.com/v1", model: "deepseek-chat", style: "THINKING_OBJECT" as ThinkingStyle, keyless: false },
  { label: "硅基流动", baseUrl: "https://api.siliconflow.cn/v1", model: "deepseek-ai/DeepSeek-V3", style: "ENABLE_THINKING" as ThinkingStyle, keyless: false },
  { label: "阿里云百炼", baseUrl: "https://dashscope.aliyuncs.com/compatible-mode/v1", model: "qwen3-max", style: "ENABLE_THINKING" as ThinkingStyle, keyless: false },
  { label: "本地 vLLM", baseUrl: "http://host.docker.internal:8000/v1", model: "Qwen/Qwen3-14B", style: "CHAT_TEMPLATE_KWARGS" as ThinkingStyle, keyless: true },
  { label: "本地 Ollama", baseUrl: "http://host.docker.internal:11434/v1", model: "qwen3:14b", style: "OLLAMA_THINK" as ThinkingStyle, keyless: true },
]

const EMBEDDING_PRESETS = [
  { label: "硅基流动", baseUrl: "https://api.siliconflow.cn/v1", model: "BAAI/bge-m3", keyless: false },
  { label: "阿里云百炼", baseUrl: "https://dashscope.aliyuncs.com/compatible-mode/v1", model: "text-embedding-v4", keyless: false },
  { label: "本地 vLLM / Xinference", baseUrl: "http://host.docker.internal:8001/v1", model: "BAAI/bge-m3", keyless: true },
  { label: "本地 Ollama", baseUrl: "http://host.docker.internal:11434/v1", model: "bge-m3", keyless: true },
]


function ModelKeyField({ value, saved, update }: {
  value: { apiKey: string; clearApiKey: boolean }
  saved: { apiKeyConfigured: boolean; apiKeyMask: string }
  update: (change: Partial<{ apiKey: string; clearApiKey: boolean }>) => void
}) {
  return <div className="flex gap-2">
    <input className="field mono flex-1" type="password" autoComplete="new-password" value={value.apiKey}
      onChange={(event) => update({ apiKey: event.target.value, clearApiKey: event.target.value ? false : value.clearApiKey })}
      placeholder={value.clearApiKey ? "已标记清空，保存后切换为免密本地模式" : saved.apiKeyConfigured ? `已配置（${saved.apiKeyMask}），留空保持不变` : "未配置密钥（免密本地模型可留空）"} />
    {(saved.apiKeyConfigured || value.apiKey) && !value.clearApiKey &&
      <Button type="button" variant="outline" size="sm" onClick={() => update({ apiKey: "", clearApiKey: true })}
        title="清空密钥（切换为本地免密模型）"><Eraser size={14} aria-hidden="true" />清空</Button>}
  </div>
}

export function ChatModelForm({ value, change, probe, saved }: {
  value: SettingsDraft["chat"]
  change: (next: SettingsDraft["chat"]) => void
  saved: ServiceSettingsView["chat"]
  probe: ServiceProbes
}) {
  const { probing, probes, runProbe } = probe

  return <section id="service-chat" tabIndex={-1} className="panel scroll-mt-20">
    <div className="panel-bar">
      <div className="panel-title"><Bot size={16} strokeWidth={1.7} aria-hidden="true" /><strong>对话大模型（Chat LLM）</strong></div>
      <Button type="button" variant="outline" size="sm" disabled={probing === "chat"} onClick={() => runProbe("chat")}>
        <PlugZap size={14} aria-hidden="true" />{probing === "chat" ? "测试中…" : "测试对话模型"}
      </Button>
    </div>
    <div className="causal-create-body">
      <div className="flex flex-wrap items-center gap-2">
        <span className="text-xs muted">快捷预设：</span>
        {CHAT_PRESETS.map((preset) => (
          <Button key={preset.label} type="button" variant="outline" size="sm" onClick={() => {
          change({
            ...value, baseUrl: preset.baseUrl, model: preset.model,
            thinkingStyle: preset.style, enableThinking: false,
            ...(preset.keyless ? { apiKey: "", clearApiKey: true } : {}),
          })
        }}>
            {preset.label}
          </Button>
        ))}
      </div>
      <div className="causal-create-row">
        <label>
          <span>OpenAI 兼容 Base URL</span>
          <input className="field mono" value={value.baseUrl} onChange={(e) => change({ ...value, baseUrl: e.target.value })} placeholder="https://api.deepseek.com/v1 或 http://host.docker.internal:8000/v1" />
        </label>
        <label>
          <span>模型名称（Model ID）</span>
          <input className="field mono" value={value.model} onChange={(e) => change({ ...value, model: e.target.value })} placeholder="deepseek-chat / qwen3-max / 本地模型名" />
        </label>
      </div>
      <div className="causal-create-row">
        <label>
          <span>API Key（本地部署无密钥时可留空）</span>
          <ModelKeyField value={value} saved={saved}
            update={(credentials) => change({ ...value, ...credentials })} />
        </label>
        <label>
          <span>思考模式控制协议</span>
          <select className="field" value={value.thinkingStyle} onChange={(e) => change({ ...value, thinkingStyle: e.target.value as ThinkingStyle })}>
            {THINKING_STYLES.map((opt) => <option key={opt.value} value={opt.value}>{opt.label}</option>)}
          </select>
        </label>
      </div>
      <div className="setting-toggle-row">
        <div>
          <div className="font-medium text-sm flex items-center gap-1.5">
            <Sliders size={14} aria-hidden="true" />思考模式（默认关闭）
          </div>
          <div className="text-xs muted mt-0.5">
            统一适配 DeepSeek（<code className="mono">thinking.type</code>）、百炼/硅基流动（<code className="mono">enable_thinking</code>）、本地 vLLM（<code className="mono">chat_template_kwargs</code>）、Ollama（<code className="mono">think</code>）及 OpenAI 推理模型。
            {value.thinkingStyle === "AUTO" && <> 当前生效协议：<code className="mono">{saved.effectiveThinkingStyle}</code></>}
          </div>
        </div>
        <label className="flex items-center gap-2 cursor-pointer" style={{ display: "inline-flex" }}>
          <input type="checkbox" checked={value.enableThinking} onChange={(e) => change({ ...value, enableThinking: e.target.checked })} />
          <span className="text-sm font-medium">{value.enableThinking ? "已开启思考" : "已关闭思考（推荐）"}</span>
        </label>
      </div>
      <ProbeBanner result={probes["chat"]} />
    </div>
  </section>

}

export function EmbeddingModelForm({ value, change, probe, saved }: {
  value: SettingsDraft["embedding"]
  change: (next: SettingsDraft["embedding"]) => void
  saved: ServiceSettingsView["embedding"]
  probe: ServiceProbes
}) {
  const { probing, probes, runProbe } = probe

  return <section id="service-embedding" tabIndex={-1} className="panel scroll-mt-20">
    <div className="panel-bar">
      <div className="panel-title"><Cpu size={16} strokeWidth={1.7} aria-hidden="true" /><strong>嵌入模型（Embedding Model）</strong></div>
      <Button type="button" variant="outline" size="sm" disabled={probing === "embedding"} onClick={() => runProbe("embedding")}>
        <PlugZap size={14} aria-hidden="true" />{probing === "embedding" ? "测试中…" : "测试嵌入模型"}
      </Button>
    </div>
    <div className="causal-create-body">
      <div className="flex flex-wrap items-center gap-2">
        <span className="text-xs muted">快捷预设：</span>
        {EMBEDDING_PRESETS.map((preset) => (
          <Button key={preset.label} type="button" variant="outline" size="sm" onClick={() => {
          change({
            ...value, baseUrl: preset.baseUrl, model: preset.model,
            ...(preset.keyless ? { apiKey: "", clearApiKey: true } : {}),
          })
        }}>
            {preset.label}
          </Button>
        ))}
      </div>
      <div className="causal-create-row">
        <label>
          <span>OpenAI 兼容 Base URL</span>
          <input className="field mono" value={value.baseUrl} onChange={(e) => change({ ...value, baseUrl: e.target.value })} placeholder="https://api.siliconflow.cn/v1 或 http://host.docker.internal:8001/v1" />
        </label>
        <label>
          <span>嵌入模型名称（Model ID）</span>
          <input className="field mono" value={value.model} onChange={(e) => change({ ...value, model: e.target.value })} placeholder="BAAI/bge-m3 / text-embedding-v4" />
        </label>
      </div>
      <div className="causal-create-row">
        <label>
          <span>API Key（本地部署无密钥时可留空）</span>
          <ModelKeyField value={value} saved={saved}
            update={(credentials) => change({ ...value, ...credentials })} />
        </label>
        <div className="flex items-end text-sm muted">
          若引擎运行在 Docker 容器中且调用宿主机本地模型，主机请填写 <code className="mono">host.docker.internal</code>。
        </div>
      </div>
      <ProbeBanner result={probes["embedding"]} />
    </div>
  </section>
}
