import { Activity, RefreshCw, Save } from "lucide-react"
import { useEffect, useState, type FormEvent } from "react"
import { api, dateLabel, errorMessage, useQuery } from "./api"
import { Loading, Notice } from "./components/shared"
import { Button } from "./components/ui/button"
import { SectionHeader } from "./components/workspace"
import { settingsDraft, settingsPayload, type ServiceSettingsView, type SettingsDraft } from "./service-settings/draft"
import { CausalEngineForm, MineruForm } from "./service-settings/engine-forms"
import { ChatModelForm, EmbeddingModelForm } from "./service-settings/model-forms"
import { useServiceProbes } from "./service-settings/probes"
import { VectorForm } from "./service-settings/vector-form"

export function ServiceSettingsPage({ group }: { group: string | null }) {
  const query = useQuery<ServiceSettingsView>("/service-settings")
  const ready = Boolean(query.data)
  useEffect(() => {
    if (!ready || !group) return
    const section = document.getElementById("service-" + group)
    section?.focus({ preventScroll: true })
    section?.scrollIntoView({ block: "start" })
  }, [ready, group])

  return <>
    <SectionHeader
      title="服务配置"
      description="管理 MinerU、因果抽取和全文向量化。保存会更新本实例的全部服务配置，切换 MinerU 地址还需同步部署设置。"
      actions={<>
        <Button asChild variant="outline"><a href="/configuration-overview">配置总览</a></Button>
        <Button asChild variant="outline">
          <a href="/system-status"><Activity size={15} aria-hidden="true" />查看系统状态</a>
        </Button>
        <Button type="button" variant="outline" onClick={query.reload} disabled={query.loading}>
          <RefreshCw size={15} className={query.loading ? "animate-spin" : undefined} aria-hidden="true" />刷新
        </Button>
      </>}
    />

    {query.data ? <ServiceSettingsForm data={query.data} reload={query.reload} loadError={query.error} /> :
      query.error ? <Notice error>{query.error.message}</Notice> :
        <Loading label="正在加载服务配置…" />}
  </>
}

function ServiceSettingsForm({ data, reload, loadError }: {
  data: ServiceSettingsView
  reload: () => void
  loadError?: Error
}) {
  const [draft, setDraft] = useState(() => settingsDraft(data))
  const [saving, setSaving] = useState(false)
  const [saveNotice, setSaveNotice] = useState("")
  const [error, setError] = useState("")
  const probe = useServiceProbes(draft, () => setError(""))

  useEffect(() => setDraft(settingsDraft(data)), [data])

  function change<K extends keyof SettingsDraft>(group: K, value: SettingsDraft[K]) {
    setDraft((current) => ({ ...current, [group]: value }))
  }

  async function handleSave(event: FormEvent) {
    event.preventDefault()
    setSaving(true)
    setError("")
    setSaveNotice("")
    try {
      const updated = await api<ServiceSettingsView>("/service-settings", {
        method: "PUT",
        body: JSON.stringify(settingsPayload(draft)),
      })
      setSaveNotice(`配置已保存并立即生效${updated.updatedAt ? `（${dateLabel(updated.updatedAt)}）` : ""}。`)
      reload()
    } catch (err) {
      setError(errorMessage(err))
    } finally {
      setSaving(false)
    }
  }

  return <>
    {error && <div className="mb-4"><Notice error>{error}</Notice></div>}
    {saveNotice && <div className="mb-4"><Notice>{saveNotice}</Notice></div>}

    {loadError ? <Notice error>{loadError.message}</Notice> : <form onSubmit={handleSave} className="grid gap-5">
      <MineruForm value={draft.mineru} change={(value) => change("mineru", value)} probe={probe} />
      <CausalEngineForm value={draft.causal} change={(value) => change("causal", value)} probe={probe} />
      <ChatModelForm value={draft.chat} saved={data.chat} change={(value) => change("chat", value)} probe={probe} />
      <EmbeddingModelForm value={draft.embedding} saved={data.embedding} change={(value) => change("embedding", value)} probe={probe} />
      <VectorForm value={draft.vector} saved={data.vector} change={(value) => change("vector", value)} probe={probe} />
      <div className="panel p-4 flex flex-wrap items-center justify-between gap-3">
        <div className="text-sm muted">
          {data.updatedAt
            ? <>上次保存：{dateLabel(data.updatedAt)}{data.updatedBy ? ` · 操作人 ${data.updatedBy}` : ""}</>
            : "当前使用环境变量默认配置，尚未在管理台持久化覆盖。"}
        </div>
        <Button type="submit" disabled={saving}>
          <Save size={15} aria-hidden="true" />{saving ? "正在保存…" : "保存配置并立即生效"}
        </Button>
      </div>
    </form>}
  </>
}
