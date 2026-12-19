import { Bot, Cpu, PlugZap, RefreshCw, Server, Settings2 } from "lucide-react"
import { useState, type ReactNode } from "react"
import { api, errorMessage, useQuery } from "./api"
import { Notice, StatusBadge, useTableDensity } from "./components/shared"
import { Button } from "./components/ui/button"
import { SectionHeader } from "./components/workspace"
import { VectorOverview } from "./papers/vector"
import { usePermissions } from "./permissions"
import type { ProbeResult } from "./service-settings/draft"
import { ProbeBanner } from "./service-settings/probes"

const dependencies = [
  ["POSTGRESQL", "PostgreSQL"],
  ["MINERU", "MinerU"],
  ["STORAGE", "文件存储"],
  ["OPENALEX_SNAPSHOT", "OpenAlex 快照"],
  ["CAUSAL_DATABASE", "因果知识库"],
  ["CAUSAL_ENGINE", "因果抽取引擎"],
  ["CAUSAL_CHAT_MODEL", "因果对话大模型"],
  ["CAUSAL_EMBEDDING_MODEL", "因果嵌入模型"],
  ["MILVUS", "Milvus"],
  ["VECTOR_EMBEDDING", "全文向量嵌入服务"],
] as const

const states = {
  HEALTHY: ["正常", "green"],
  UNAVAILABLE: ["不可用", "red"],
  NOT_CHECKED: ["未检查", "neutral"],
}

type SystemReport = {
  checks: {
    dependency: typeof dependencies[number][0]
    state: keyof typeof states
    checkedAt: string | null
    message: string
  }[]
  configuration: {
    version: string
    maxOriginalBytes: number
    maxZipBytes: number
    maxJobTargets: number
    causalEnabled: boolean
    causalDefaultMode: string
    causalMaxBatchTargets: number
    causalChatModel: string
    causalChatBaseUrl: string
    causalChatApiKeyConfigured: boolean
    causalChatLocal: boolean
    causalChatEnableThinking: boolean
    causalChatThinkingStyle: string
    causalEmbeddingModel: string
    causalEmbeddingBaseUrl: string
    causalEmbeddingApiKeyConfigured: boolean
    causalEmbeddingLocal: boolean
    vectorEnabled: boolean
    vectorCollectionName: string
    vectorModel: string
    vectorDimension: number
  }
}

const checkTime = new Intl.DateTimeFormat("zh-CN", { dateStyle: "medium", timeStyle: "medium", hour12: false })

export function SystemStatus() {
  const { data, error, loading, reload } = useQuery<SystemReport>("/system-status", 8000)
  const [density] = useTableDensity()
  const { can } = usePermissions()
  const [probingModel, setProbingModel] = useState<"chat" | "embedding" | null>(null)
  const [modelProbes, setModelProbes] = useState<Partial<Record<"chat" | "embedding", ProbeResult>>>({})
  const results = new Map(data?.checks.map((check) => [check.dependency, check]))
  const lastCheckedAt = data?.checks.reduce<string | null>((latest, { checkedAt }) =>
    checkedAt && (!latest || Date.parse(checkedAt) > Date.parse(latest)) ? checkedAt : latest, null)
  const configuration = data?.configuration

  async function probeModel(kind: "chat" | "embedding") {
    setProbingModel(kind)
    try {
      const res = await api<ProbeResult>(`/service-settings/test/${kind}`, {
        method: "POST",
        body: JSON.stringify({}),
      })
      setModelProbes((prev) => ({ ...prev, [kind]: res }))
    } catch (err) {
      setModelProbes((prev) => ({
        ...prev,
        [kind]: { ok: false, latencyMs: 0, message: "测试请求失败", detail: errorMessage(err) },
      }))
    } finally {
      setProbingModel(null)
    }
  }

  return <>
    <SectionHeader title="系统状态" description="核验数据库、MinerU 解析服务、文件存储、OpenAlex 快照、因果抽取引擎与大模型配置状态。"
      actions={<>
        <Button asChild variant="outline"><a href="/configuration-overview">配置总览</a></Button>
        <Button asChild variant="outline">
          <a href="/service-settings"><Settings2 size={15} aria-hidden="true" />服务配置</a>
        </Button>
        <Button type="button" onClick={reload} disabled={loading}>
          <RefreshCw size={15} className={loading ? "animate-spin" : undefined} aria-hidden="true" />
          {loading ? "正在检查…" : "重新检查"}
        </Button>
      </>} />
    {error && <div className="mb-4"><Notice error>{data ? "刷新失败，当前显示上次检查结果。" : "检查失败，请稍后重试。"}</Notice></div>}
    <section className="panel" aria-busy={loading}>
      <div className="panel-bar">
        <div className="panel-title"><Server size={17} strokeWidth={1.7} aria-hidden="true" /><strong>核心服务依赖</strong></div>
        <span className="muted text-sm tabular-nums" aria-live="polite">
          {lastCheckedAt ? <>上次检查 <CheckedTime value={lastCheckedAt} /></> : "尚未取得检查结果"}
        </span>
      </div>
      <div className="table-scroll" role="region" aria-label="依赖状态" tabIndex={0}>
        <table className="data-table system-status-table" data-density={density} aria-label="依赖检查结果">
          <thead><tr><th scope="col">依赖</th><th scope="col">状态</th><th scope="col">检查结果</th><th scope="col">检查时间</th></tr></thead>
          <tbody>{dependencies.map(([dependency, name]) => {
            const result = results.get(dependency)
            const [label, color] = states[result?.state ?? "NOT_CHECKED"]
            return <tr key={dependency}>
              <th scope="row">{name}</th>
              <td><StatusBadge tone={color} label={label} /></td>
              <td className="mono">{result?.message ?? "—"}</td>
              <td className="table-date">{result?.checkedAt ? <CheckedTime value={result.checkedAt} /> : "—"}</td>
            </tr>
          })}</tbody>
        </table>
      </div>
    </section>
    <section className="mt-7" aria-labelledby="causal-models-heading">
      <div className="overview-heading">
        <h2 id="causal-models-heading">因果大模型配置</h2>
        <span>自动轮询仅核验配置完整性（不消耗额度），点击「实测连通」可按需发起真实调用检测</span>
      </div>
      <div className="grid gap-4 md:grid-cols-2">
        <ModelStatusCard
          icon={<Bot size={16} strokeWidth={1.7} aria-hidden="true" />}
          title="对话大模型（Chat LLM）"
          model={configuration?.causalChatModel}
          baseUrl={configuration?.causalChatBaseUrl}
          apiKeyConfigured={configuration?.causalChatApiKeyConfigured}
          local={configuration?.causalChatLocal}
          extraLabel="思考模式"
          extraValue={configuration
            ? `${configuration.causalChatEnableThinking ? "已开启" : "已关闭"} · ${configuration.causalChatThinkingStyle}`
            : "—"}
          settingsHref="/service-settings?group=chat"
          probing={probingModel === "chat"}
          probeDisabled={!configuration?.causalChatModel || !configuration?.causalChatBaseUrl || probingModel !== null}
          probeResult={modelProbes.chat}
          onProbe={() => probeModel("chat")}
        />
        <ModelStatusCard
          icon={<Cpu size={16} strokeWidth={1.7} aria-hidden="true" />}
          title="因果嵌入模型（STW 映射）"
          model={configuration?.causalEmbeddingModel}
          baseUrl={configuration?.causalEmbeddingBaseUrl}
          apiKeyConfigured={configuration?.causalEmbeddingApiKeyConfigured}
          local={configuration?.causalEmbeddingLocal}
          extraLabel="适用模式"
          extraValue="仅 STW 标准变量模式调用（原始变量模式可留空）"
          settingsHref="/service-settings?group=embedding"
          probing={probingModel === "embedding"}
          probeDisabled={!configuration?.causalEmbeddingModel || !configuration?.causalEmbeddingBaseUrl || probingModel !== null}
          probeResult={modelProbes.embedding}
          onProbe={() => probeModel("embedding")}
        />
      </div>
    </section>
    <section className="mt-7" aria-labelledby="effective-configuration">
      <div className="overview-heading">
        <h2 id="effective-configuration">有效配置</h2>
        <span>当前部署生效的只读配额与版本信息</span>
      </div>
      <dl className="panel system-status-configuration">
        <div className="config-cell"><dt>应用版本</dt><dd className="mono">{configuration?.version ?? "—"}</dd></div>
        <div className="config-cell"><dt>单文件上限</dt><dd className="tabular-nums">{byteLimit(configuration?.maxOriginalBytes)}</dd></div>
        <div className="config-cell"><dt>ZIP 上限</dt><dd className="tabular-nums">{byteLimit(configuration?.maxZipBytes)}</dd></div>
        <div className="config-cell"><dt>每任务论文上限</dt><dd className="tabular-nums">{configuration ? configuration.maxJobTargets.toLocaleString("zh-CN") + " 篇" : "—"}</dd></div>
        <div className="config-cell"><dt>因果抽取开关</dt><dd>{configuration ? (configuration.causalEnabled ? "已启用" : "已关闭") : "—"}</dd></div>
        <div className="config-cell"><dt>因果默认模式</dt><dd>{configuration ? (configuration.causalDefaultMode === "STANDARDIZED" ? "STW 标准变量" : "原始变量") : "—"}</dd></div>
        <div className="config-cell"><dt>因果单批上限</dt><dd className="tabular-nums">{configuration ? configuration.causalMaxBatchTargets.toLocaleString("zh-CN") + " 篇" : "—"}</dd></div>
        <div className="config-cell"><dt>全文向量化开关</dt><dd>{configuration ? (configuration.vectorEnabled ? "已启用" : "已关闭") : "—"}</dd></div>
        <div className="config-cell"><dt>Milvus 集合</dt><dd className="mono">{configuration?.vectorCollectionName ?? "—"}</dd></div>
        <div className="config-cell"><dt>向量嵌入模型</dt><dd>{configuration ? `${configuration.vectorModel} · ${configuration.vectorDimension} 维` : "—"}</dd></div>
      </dl>
    </section>
    {can("PAPER_READ") && <div className="mt-7"><VectorOverview /></div>}
  </>
}

function ModelStatusCard({
  icon, title, model, baseUrl, apiKeyConfigured, local, extraLabel, extraValue, settingsHref,
  probing, probeDisabled, probeResult, onProbe,
}: {
  icon: ReactNode
  title: string
  model?: string
  baseUrl?: string
  apiKeyConfigured?: boolean
  local?: boolean
  extraLabel: string
  extraValue: string
  settingsHref: string
  probing: boolean
  probeDisabled: boolean
  probeResult?: ProbeResult
  onProbe: () => void
}) {
  const configured = Boolean(model && baseUrl)
  const deployBadge: [string, string] = !configured
    ? ["未配置", "neutral"]
    : local
      ? ["本地部署", "blue"]
      : ["云端官方 / 远程 API", "green"]
  const keyBadge: [string, string] = !configured
    ? ["—", "neutral"]
    : apiKeyConfigured
      ? ["已配 API Key", "green"]
      : local
        ? ["免密模式", "blue"]
        : ["缺少 API Key", "red"]

  return <section className="panel">
    <div className="panel-bar">
      <div className="panel-title">{icon}<strong>{title}</strong></div>
      <div className="flex items-center gap-2">
        <Button type="button" variant="outline" size="sm" onClick={onProbe} disabled={probeDisabled}>
          <PlugZap size={14} aria-hidden="true" />{probing ? "测试中…" : "实测连通"}
        </Button>
        <Button asChild variant="outline" size="sm">
          <a href={settingsHref}>修改配置</a>
        </Button>
      </div>
    </div>
    <div className="p-4 grid gap-3">
      <div className="flex flex-wrap items-center gap-2">
        <StatusBadge tone={deployBadge[1]} label={deployBadge[0]} />
        {configured && <StatusBadge tone={keyBadge[1]} label={keyBadge[0]} />}
      </div>
      <dl className="grid gap-2 text-sm m-0">
        <div className="grid grid-cols-[5.5rem_minmax(0,1fr)] gap-2">
          <dt className="muted">模型名称</dt>
          <dd className="m-0 mono font-medium break-all">{model || "未配置"}</dd>
        </div>
        <div className="grid grid-cols-[5.5rem_minmax(0,1fr)] gap-2">
          <dt className="muted">接口地址</dt>
          <dd className="m-0 mono break-all">{baseUrl || "未配置"}</dd>
        </div>
        <div className="grid grid-cols-[5.5rem_minmax(0,1fr)] gap-2">
          <dt className="muted">{extraLabel}</dt>
          <dd className="m-0 break-all">{extraValue}</dd>
        </div>
      </dl>
      <ProbeBanner result={probeResult} />
    </div>
  </section>
}

function CheckedTime({ value }: { value: string }) {
  return <time dateTime={value} title={value}>{checkTime.format(new Date(value))}</time>
}

function byteLimit(bytes?: number) {
  if (bytes === undefined) return "—"
  const mebibytes = bytes / (1024 * 1024)
  return Number.isInteger(mebibytes) ? mebibytes.toLocaleString("zh-CN") + " MiB" : bytes.toLocaleString("zh-CN") + " 字节"
}
