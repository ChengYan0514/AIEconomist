import { PlugZap, Server, Sparkles } from "lucide-react"
import { Button } from "../components/ui/button"
import type { SettingsDraft } from "./draft"
import { ProbeBanner, type ServiceProbes } from "./probes"

export function MineruForm({ value, change, probe }: {
  value: SettingsDraft["mineru"]
  change: (next: SettingsDraft["mineru"]) => void
  probe: ServiceProbes
}) {
  const { probing, probes, runProbe } = probe

  return <section id="service-mineru" tabIndex={-1} className="panel scroll-mt-20">
    <div className="panel-bar">
      <div className="panel-title"><Server size={16} strokeWidth={1.7} aria-hidden="true" /><strong>MinerU 解析服务</strong></div>
      <Button type="button" variant="outline" size="sm" disabled={probing === "mineru"} onClick={() => runProbe("mineru")}>
        <PlugZap size={14} aria-hidden="true" />{probing === "mineru" ? "测试中…" : "测试 MinerU 连接"}
      </Button>
    </div>
    <div className="causal-create-body">
      <div className="causal-create-row">
        <label>
          <span>服务地址（含端口）</span>
          <input className="field mono" value={value.url} onChange={(e) => change({ ...value, url: e.target.value })} placeholder="http://127.0.0.1:18002" required />
        </label>
        <label>
          <span>默认解析档位</span>
          <select className="field" value={value.tier} onChange={(e) => change({ ...value, tier: e.target.value })}>
            <option value="">默认（由服务端决定）</option>
            <option value="flash">flash</option>
            <option value="basic">basic</option>
            <option value="standard">standard</option>
            <option value="advanced">advanced</option>
          </select>
        </label>
      </div>
      <div className="causal-create-row">
        <label>
          <span>解析超时时间（秒）</span>
          <input className="field tabular-nums" type="number" min={10} max={86400} value={value.timeoutSeconds} onChange={(e) => change({ ...value, timeoutSeconds: e.target.value })} />
        </label>
        <div className="flex items-end text-sm muted">
          解析地址须与后端启动地址一致。切换前请排空任务，同步后端地址和已核验的部署版本并重启后端。
        </div>
      </div>
      <ProbeBanner result={probes["mineru"]} />
    </div>
  </section>
}

export function CausalEngineForm({ value, change, probe }: {
  value: SettingsDraft["causal"]
  change: (next: SettingsDraft["causal"]) => void
  probe: ServiceProbes
}) {
  const { probing, probes, runProbe } = probe

  return <section id="service-causal" tabIndex={-1} className="panel scroll-mt-20">
    <div className="panel-bar">
      <div className="panel-title"><Sparkles size={16} strokeWidth={1.7} aria-hidden="true" /><strong>因果抽取引擎（Causal Engine）</strong></div>
      <Button type="button" variant="outline" size="sm" disabled={probing === "causal-engine"} onClick={() => runProbe("causal-engine")}>
        <PlugZap size={14} aria-hidden="true" />{probing === "causal-engine" ? "测试中…" : "测试引擎连接"}
      </Button>
    </div>
    <div className="causal-create-body">
      <div className="setting-toggle-row">
        <div>
          <div className="font-medium text-sm">启用因果抽取功能</div>
          <div className="text-xs muted mt-0.5">开启后允许在论文库、论文详情与因果抽取中心发起 LLM 因果抽取任务。</div>
        </div>
        <label className="flex items-center gap-2 cursor-pointer" style={{ display: "inline-flex" }}>
          <input type="checkbox" checked={value.enabled} onChange={(e) => change({ ...value, enabled: e.target.checked })} />
          <span className="text-sm font-medium">{value.enabled ? "已启用" : "已关闭"}</span>
        </label>
      </div>
      <div className="causal-create-row">
        <label>
          <span>引擎地址（含端口）</span>
          <input className="field mono" value={value.url} onChange={(e) => change({ ...value, url: e.target.value })} placeholder="http://127.0.0.1:18003" required />
        </label>
        <label>
          <span>默认入库模式</span>
          <select className="field" value={value.defaultMode} onChange={(e) => change({ ...value, defaultMode: e.target.value as "RAW" | "STANDARDIZED" })}>
            <option value="RAW">原始变量（RAW，默认）</option>
            <option value="STANDARDIZED">STW 标准变量（STANDARDIZED）</option>
          </select>
        </label>
      </div>
      <div className="causal-create-row">
        <label>
          <span>单篇模型调用上限</span>
          <input className="field tabular-nums" type="number" min={1} max={50000} value={value.maxCalls} onChange={(e) => change({ ...value, maxCalls: e.target.value })} />
        </label>
        <div className="flex items-end text-sm muted">
          通过 <code className="mono">docker compose up -d</code> 即可自动拉起引擎，无需在 <code className="mono">.env</code> 预置模型密钥。
        </div>
      </div>
      <ProbeBanner result={probes["causal-engine"]} />
    </div>
  </section>
}
