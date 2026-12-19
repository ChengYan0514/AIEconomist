import { CheckCircle2, XCircle } from "lucide-react"
import { useState } from "react"
import { api, errorMessage } from "../api"
import { settingsPayload, type ProbeResult, type SettingsDraft } from "./draft"

type ProbeKind = "mineru" | "causal-engine" | "chat" | "embedding" | "vector-embedding" | "milvus"

export function useServiceProbes(draft: SettingsDraft, onStart: () => void) {
  const [probing, setProbing] = useState<ProbeKind | null>(null)
  const [probes, setProbes] = useState<Partial<Record<ProbeKind, ProbeResult>>>({})

  async function runProbe(kind: ProbeKind) {
    setProbing(kind)
    onStart()
    const { mineru, causal, chat, embedding, vector } = settingsPayload(draft)
    const bodies = {
      mineru: { url: mineru.url },
      "causal-engine": { url: causal.url },
      chat,
      embedding,
      "vector-embedding": vector,
      milvus: undefined,
    }
    try {
      const res = await api<ProbeResult>(`/service-settings/test/${kind}`, {
        method: "POST",
        body: JSON.stringify(bodies[kind]),
      })
      setProbes((prev) => ({ ...prev, [kind]: res }))
    } catch (err) {
      setProbes((prev) => ({
        ...prev,
        [kind]: { ok: false, latencyMs: 0, message: "测试请求失败", detail: errorMessage(err) },
      }))
    } finally {
      setProbing(null)
    }
  }

  return { probing, probes, runProbe }
}

export type ServiceProbes = ReturnType<typeof useServiceProbes>

export function ProbeBanner({ result }: { result?: ProbeResult }) {
  if (!result) return null
  return (
    <div className={"probe-banner " + (result.ok ? "is-ok" : "is-error")}>
      {result.ok
        ? <CheckCircle2 size={16} className="shrink-0 mt-0.5" aria-hidden="true" />
        : <XCircle size={16} className="shrink-0 mt-0.5" aria-hidden="true" />}
      <div className="min-w-0">
        <div className="font-medium">
          {result.message}{result.latencyMs > 0 && <span className="ml-2 text-xs opacity-75 mono tabular-nums">{result.latencyMs} ms</span>}
        </div>
        {result.detail && <div className="mono text-xs mt-1 break-all opacity-90">{result.detail}</div>}
      </div>
    </div>
  )
}
