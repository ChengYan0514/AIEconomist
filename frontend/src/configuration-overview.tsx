import { ArrowUpRight, HardDrive, ListFilter, RefreshCw, Server, Settings2, SlidersHorizontal } from "lucide-react"
import { useState } from "react"
import { dateLabel, useQuery } from "./api"
import { Loading, Notice, StatusBadge, useTableDensity } from "./components/shared"
import { Button } from "./components/ui/button"
import { SectionHeader } from "./components/workspace"
import "./inventory.css"

const layers = [
  { name: "部署", title: "基础部署", icon: Server, hint: "数据库、路径、端口和部署身份" },
  { name: "服务", title: "服务与模型", icon: Settings2, hint: "保存五组配置，本实例随即生效" },
  { name: "调优", title: "调优与可选模块", icon: SlidersHorizontal, hint: "并发、超时、缓存和客户端能力" },
] as const

type Item = {
  key: string; label: string; module: string; layer: string; target: string
  value: string; source: string; startup?: string | null
}
type Report = { checkedAt: string; savedAt?: string | null; items: Item[]; warnings: string[] }

function ChangeEntry({ item }: { item: Item }) {
  const origin = item.source.split(" · ")[0]
  if (item.layer === "服务") return <>
    <a className="inline-link" href={"/service-settings?group=" + item.target} aria-label={"修改" + item.label}>
      服务配置 <ArrowUpRight size={14} aria-hidden="true" />
    </a>
    <small>{item.target === "mineru" && item.key.endsWith("_URL") ? "同步启动地址与部署版本" : "保存后生效"}</small>
  </>
  switch (item.target) {
    case "vite": return <>frontend/.env.local<small>重启 Vite</small></>
    case "mineru-compose":
    case "causal-compose":
      return <>根 .env · Compose<small>重新应用 {item.target === "mineru-compose" ? "MinerU" : "causal-engine"} 部署</small></>
  }
  if (item.source === "未采用") return <>见当前值所示入口<small>修改此项不会生效</small></>
  if (item.source === "主库参数拼接") return <>主库主机、端口、库名和模式<small>改启动环境并重启 Java</small></>
  if (item.key === "VECTOR_EMBEDDING_DIM") return <>版本固定<small>不支持切换维度</small></>
  if (["DATA_ROOT", "PAPERFLOW_LEGACY_STORAGE"].includes(item.key)) return <>旧变量<small>统一到 PAPERFLOW_STORAGE</small></>
  return <>
    {["进程环境", "JVM 参数", "启动命令", "Spring 配置", ".env"].includes(origin) ? origin : "根 .env 或启动环境"}
    <small>{item.key.includes("ADMIN_") ? "仅初始化账号" : "重启 Java"}</small>
    {item.key === "PAPERFLOW_STORAGE" && <a href="/storage-management" className="inline-link">查看目录</a>}
  </>
}

export function ConfigurationOverview() {
  const { data, error, loading, reload } = useQuery<Report>("/configuration-overview")
  const [density] = useTableDensity()
  const [query, setQuery] = useState(() => new URLSearchParams(window.location.search).get("q") ?? "")
  const [layer, setLayer] = useState("")
  const [module, setModule] = useState("")
  const [source, setSource] = useState("")
  const items = data?.items ?? []
  const envFiles = new Set(items.map(i => i.source.split(" · ")[1]).filter(path => path?.endsWith("/.env")))
  const commonFile = envFiles.size === 1 ? [...envFiles][0] : undefined
  const matches = items.filter(item => (!layer || item.layer === layer) && (!module || item.module === module)
    && (!source || item.source.split(" · ")[0] === source) && [item.key, item.label, item.module, item.value, item.source, item.startup ?? ""]
      .some(text => text.toLowerCase().includes(query.trim().toLowerCase())))
  function clearFilters() {
    setLayer("")
    setQuery("")
    setModule("")
    setSource("")
  }
  return <>
    <SectionHeader title="配置总览" description="查看当前 Java 实例的生效值与修改入口。密码、账号和密钥只显示设置状态。"
      actions={<>
        <Button asChild variant="outline"><a href="/storage-management"><HardDrive size={15} />存储管理</a></Button>
        <Button onClick={reload} disabled={loading}><RefreshCw size={15} className={loading ? "animate-spin" : ""} />刷新</Button>
      </>} />
    <div className="grid gap-4 min-w-0">
      {error && <Notice error>{data ? "刷新失败，保留上次结果。" : "无法取得配置，请重试。"}</Notice>}
      {loading && !data && <Loading />}
      {data && <>
        <div className="inventory-layers" role="group" aria-label="按配置层筛选">
          {layers.map(({ name, title, hint, icon: Icon }) =>
            <button key={name} className="panel" aria-pressed={layer === name} onClick={() => setLayer(name === layer ? "" : name)}>
              <span className="panel-title"><Icon size={16} /><strong>{title}</strong>
                <span className="ml-auto tabular-nums">{items.filter(item => item.layer === name).length} 项</span>
              </span>
              <span className="muted text-xs">{hint}</span>
            </button>)}
        </div>
        {data.warnings.map(warning => <Notice key={warning} error>{warning}</Notice>)}
        <section className="panel" aria-label="配置清单" aria-busy={loading}>
          <div className="panel-bar">
            <div className="panel-title"><ListFilter size={16} /><strong aria-live="polite">{matches.length} / {items.length} 项</strong></div>
            <div className="muted text-xs">检查于 {dateLabel(data.checkedAt)}　{data.savedAt ? "服务配置保存于 " + dateLabel(data.savedAt) : "服务配置使用启动值"}</div>
          </div>
          <div className="inventory-filter">
            <input type="search" className="field" placeholder="搜索变量名、用途或当前值" aria-label="搜索配置" value={query} onChange={e => setQuery(e.target.value)} />
            <select className="field" aria-label="配置模块" value={module} onChange={e => setModule(e.target.value)}>
              <option value="">全部模块</option>
              {[...new Set(items.map(i => i.module))].map(name => <option key={name}>{name}</option>)}
            </select>
            <select className="field" aria-label="配置来源" value={source} onChange={e => setSource(e.target.value)}>
              <option value="">全部来源</option>
              {[...new Set(items.map(i => i.source.split(" · ")[0]))].map(name => <option key={name}>{name}</option>)}
            </select>
            <Button variant="outline" onClick={clearFilters}>重置</Button>
          </div>
          <p className="muted text-xs px-4 pb-3 leading-relaxed">
            数据库值优先于服务启动值。刷新读取本实例缓存，多实例需分别核对。容器参数请在宿主机核实，前端代理请在 Vite 进程核实。
          </p>
          {commonFile && <p className="muted text-xs px-4 pb-3">配置文件　<code className="break-all">{commonFile}</code></p>}
          {matches.length === 0 ? <div className="empty-state">没有匹配的配置。<button className="inline-link" onClick={clearFilters}>清除筛选</button></div> :
            <div className="inventory-list">
              <table className="data-table inventory-table" data-density={density} aria-label="当前配置">
                <thead><tr><th>配置项</th><th>当前值</th><th>来源</th><th>修改与生效</th></tr></thead>
                <tbody>{matches.map(item => <tr key={item.key}>
                  <th scope="row">{item.label} <span className="muted text-xs font-normal">· {item.module}</span>
                    <small className="mono">{item.key}</small></th>
                  <td data-title="当前值"><span className="mono">{item.value}</span>
                    {item.startup && <small>启动值　{item.startup}</small>}</td>
                  <td data-title="来源"><StatusBadge label={item.source.split(" · ")[0]}
                    tone={item.source === "数据库" ? "blue" : item.source === "外部进程" ? "amber" : "neutral"} />
                    {item.source.split(" · ").slice(1).filter(detail => detail !== commonFile)
                      .map(detail => <small key={detail}>{detail}</small>)}</td>
                  <td data-title="修改与生效"><ChangeEntry item={item} /></td>
                </tr>)}</tbody>
              </table>
            </div>}
        </section>
      </>}
    </div>
  </>
}
