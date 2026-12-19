import { DatabaseIcon, Eraser, PlugZap } from "lucide-react"
import { Button } from "../components/ui/button"
import type { ServiceSettingsView, SettingsDraft } from "./draft"
import { ProbeBanner, type ServiceProbes } from "./probes"

export function VectorForm({ value, change, probe, saved }: {
  value: SettingsDraft["vector"]
  change: (next: SettingsDraft["vector"]) => void
  saved: ServiceSettingsView["vector"]
  probe: ServiceProbes
}) {
  const { probing, probes, runProbe } = probe

  return <section id="service-vector" tabIndex={-1} className="panel scroll-mt-20">
    <div className="panel-bar">
      <div className="panel-title"><DatabaseIcon size={16} aria-hidden="true" /><strong>全文向量化</strong></div>
      <div className="flex flex-wrap gap-2">
        <Button type="button" variant="outline" size="sm" disabled={probing !== null} onClick={() => runProbe("vector-embedding")}>
          <PlugZap size={14} aria-hidden="true" />{probing === "vector-embedding" ? "测试中…" : "测试嵌入兼容性"}
        </Button>
        <Button type="button" variant="outline" size="sm" disabled={probing !== null} onClick={() => runProbe("milvus")}>
          <PlugZap size={14} aria-hidden="true" />{probing === "milvus" ? "测试中…" : "测试 Milvus"}
        </Button>
      </div>
    </div>
    <div className="causal-create-body">
      <label className="flex items-center gap-2">
        <input type="checkbox" checked={value.enabled} onChange={(event) => change({ ...value, enabled: event.target.checked })} />
        <span>启用全文向量化、存量对账与正文试搜</span>
      </label>
      <div className="causal-create-row">
        <label>OpenAI 兼容 Base URL<input className="field mono" type="url" required value={value.baseUrl}
          onChange={(event) => change({ ...value, baseUrl: event.target.value })} /></label>
        <label>嵌入模型<input className="field mono" required maxLength={128} value={value.model}
          onChange={(event) => change({ ...value, model: event.target.value })} /></label>
      </div>
      <div className="causal-create-row">
        <label>向量维度<input className="field mono" readOnly value={saved.dimension} /></label>
        <label>API Key
          <div className="flex gap-2">
            <input className="field mono flex-1" type="password" autoComplete="new-password" value={value.apiKey}
              placeholder={value.clearApiKey ? "保存时清空" : saved.apiKeyConfigured ? saved.apiKeyMask : "未配置"}
              onChange={(event) => change({ ...value, apiKey: event.target.value, clearApiKey: false })} />
            {(saved.apiKeyConfigured || value.apiKey) && !value.clearApiKey && <Button type="button" variant="outline" size="sm"
              onClick={() => change({ ...value, apiKey: "", clearApiKey: true })}><Eraser size={14} aria-hidden="true" />清空</Button>}
          </div>
        </label>
      </div>
      <ProbeBanner result={probes["vector-embedding"]} />
      <ProbeBanner result={probes["milvus"]} />
    </div>
  </section>

}
