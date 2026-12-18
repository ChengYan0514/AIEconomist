import { FolderOpen, HardDrive, ListTree, RefreshCw } from "lucide-react"
import { dateLabel, useQuery } from "./api"
import { Loading, Notice, StatusBadge, useTableDensity } from "./components/shared"
import { Button } from "./components/ui/button"
import { SectionHeader } from "./components/workspace"
import "./inventory.css"

const directories = {
  root: ["论文文件根目录", "由 PAPERFLOW_STORAGE 决定。迁移前排空任务，核对历史挂载，保留相对路径和权限。改启动环境后重启 Java。"],
  originals: ["论文原件", "按 UUID 保存上传和替换的原件。v2_paper.original_path 指向当前文件，长期保留。"],
  parsed: ["解析产物", "按解析 ID 保存全文、图片和隐藏清单。已登记的产物长期保留，备份整个目录。"],
  imports: ["导入包", "按导入任务保存 batch.zip。重试可能复用原包，由应用清理确认无引用的包。"],
  staging: ["解析暂存", "需与解析产物同盘。两处仅自动清理有写入标记超过 24 小时、可独占锁定且无引用的 UUID 目录。"],
  historicalOriginal: ["历史原件", "旧版 OpenAlex 论文原件。按数据库引用保留，核对共享挂载及样本文件。"],
  historicalParsed: ["历史解析产物", "旧版 OpenAlex 全文及图片。按 text_file.file_path 保留，独立于新版解析目录。"],
  shared: ["其他共享路径", "与 openalex_rs 分开核对。需由宿主机确认挂载和归属，禁止按目录名清理。"],
  temp: ["Java 临时目录", "由 java.io.tmpdir 决定。向量切片超出内存预算时写入，关闭缓冲区时删除。上传还可能使用 Servlet 临时目录。"],
}
const states = {
  READ_WRITE: ["可读写", "green"], READ_ONLY: ["只读", "blue"], MISSING: ["目录不存在", "neutral"],
  TIMEOUT: ["检查超时", "amber"], UNAVAILABLE: ["不可访问", "red"],
}
type Location = {
  id: keyof typeof directories; path: string; state: keyof typeof states
  mountPoint: string | null; filesystem: string | null; volume: string | null; totalBytes: number | null; usableBytes: number | null
}
type Report = { checkedAt: string; locations: Location[] }

function capacity(bytes: number) {
  const unit = bytes >= 2 ** 40 ? 4 : bytes >= 2 ** 30 ? 3 : 2
  return (bytes / 1024 ** unit).toFixed(1) + " " + ["", "", "MiB", "GiB", "TiB"][unit]
}

function localWarnings(paths: Location[]) {
  const warnings = []
  const staging = paths.find(p => p.id === "staging")
  const parsed = paths.find(p => p.id === "parsed")
  if (parsed?.volume && staging?.volume && parsed.volume !== staging.volume) {
    warnings.push("解析暂存与产物位于不同文件系统，无法保证原子发布。请核对挂载。")
  }
  if (staging?.usableBytes != null && staging.usableBytes < 2 ** 31) {
    warnings.push("暂存盘可用空间不足 2 GiB，系统会暂缓解析。")
  }
  const unavailable = paths.filter(p => ["root", "originals", "parsed", "imports", "staging", "temp"].includes(p.id)
    && p.state !== "READ_WRITE" && (p.state !== "MISSING" || ["root", "temp"].includes(p.id)))
  if (unavailable.length) warnings.push("请检查目录和写权限　" + unavailable.map(p => directories[p.id][0]).join("、"))
  const root = paths.find(p => p.id === "root")
  if (paths.some(p => ["historicalOriginal", "shared"].includes(p.id) && p.volume && p.volume === root?.volume && p.mountPoint !== p.path)) {
    warnings.push("历史原件或共享路径与根目录位于同一文件系统。若预期独立挂载，请在宿主机核实。")
  }
  return warnings
}

function LocalPaths({ report }: { report: Report }) {
  const [density] = useTableDensity()
  const paths = report.locations
  const volumes = paths.filter((p, i) => p.volume && paths.findIndex(v => v.volume === p.volume) === i)
  return <>
    {localWarnings(paths).map(message => <Notice key={message} error>{message}</Notice>)}
    <section className="panel" aria-label="本机文件系统">
      <div className="panel-bar">
        <div className="panel-title"><HardDrive size={16} /><strong>文件系统容量</strong></div>
        <span className="muted text-xs">同盘只列一次 · 检查于 {dateLabel(report.checkedAt)}</span>
      </div>
      {volumes.length ? <div className="inventory-volumes">
        {volumes.map((p, i) => <div key={p.volume}>
          <div className="flex items-center justify-between flex-wrap gap-2">
            <strong>{i + 1} 号盘 · {p.filesystem}</strong>
            {p.usableBytes != null && p.totalBytes != null && <span className="tabular-nums">可用 {capacity(p.usableBytes)} / {capacity(p.totalBytes)}</span>}
          </div>
          {p.usableBytes != null && p.totalBytes != null && p.totalBytes > 0 &&
            <progress aria-label={"可用容量 " + (i + 1) + " 号盘"} max={p.totalBytes} value={p.usableBytes} />}
          <span className="muted text-xs">{paths.filter(v => v.volume === p.volume).map(v => directories[v.id][0]).join("、")}</span>
        </div>)}
      </div> : <p className="p-4 muted">未取得容量信息，请核对挂载与目录权限。</p>}
    </section>
    <section className="panel">
      <div className="panel-bar">
        <div className="panel-title"><FolderOpen size={16} /><strong>本实例目录</strong></div>
        <a href="/configuration-overview?q=PAPERFLOW_STORAGE" className="inline-link text-sm">查看根目录配置</a>
      </div>
      <table className="data-table inventory-table path-table" data-density={density} aria-label="存储目录">
        <thead><tr><th>用途与绝对路径</th><th>访问状态</th><th>保留与清理</th></tr></thead>
        <tbody>{paths.map(p => <tr key={p.id}>
          <th scope="row">{directories[p.id][0]}<small className="mono">{p.path}</small></th>
          <td data-title="访问状态"><StatusBadge tone={states[p.state][1]} label={states[p.state][0]} />
            {p.volume && <small>{volumes.findIndex(v => v.volume === p.volume) + 1} 号盘 · {p.filesystem}</small>}
            {p.volume && <small>{p.mountPoint ? p.mountPoint === p.path ? "此处挂载" : "挂载点 " + p.mountPoint : "挂载点待核对"}</small>}</td>
          <td data-title="保留与清理">{directories[p.id][1]}</td>
        </tr>)}</tbody>
      </table>
      <p className="muted text-xs leading-relaxed p-4">业务目录可能按需创建。权限来自只读检查，目录存在也可能是挂载掉线后留下的空目录。请在宿主机用 findmnt -T 跟上绝对路径核对挂载，再抽查文件。<a className="inline-link" href="/system-status">系统状态</a> 可验证根目录实际写入。</p>
    </section>
  </>
}

const external = [
  ["因果引擎", "Compose 将项目 var/causal-engine/ 挂到 /data/causal-engine/。直接启动 Python 默认用 causal-engine/var/，可改 CAUSAL_ENGINE_WORK_DIR。runs/ 的终态产物默认保留 168 小时，下次提交时清理。stw_cache/ 独立保留。", "CAUSAL_ENGINE_RETENTION_HOURS"],
  ["MinerU", "解析任务临时文件在容器内，重建前排空任务。多进程样例从宿主机只读挂载到 /samples。", "PAPERFLOW_MINERU_SAMPLE_DIR"],
  ["本地嵌入服务", "默认模型在 /root/servers/embeddings/Qwen3-Embedding-8B。脚本日志和 PID 默认在项目 var/services/，由 LOG_FILE 和 PID_FILE 覆盖。"],
  ["PostgreSQL", "主库存业务记录、服务配置和 OpenAlex 快照，因果事实库可单独配置。物理数据目录由数据库部署管理。", "JDBC_URL"],
  ["Milvus", "全文向量写入指定数据库和集合，数据卷在 Milvus 部署端管理。", "MILVUS"],
  ["浏览器", "写作草稿、引文交接与界面偏好在当前站点 localStorage。清除前先导出草稿，下载文件由浏览器管理。"],
]

export function StorageManagement() {
  const { data, error, loading, reload } = useQuery<Report>("/storage-management", 8000)
  return <>
    <SectionHeader title="存储管理" description="只读检查 Java 可见的固定路径与可用容量。不会遍历文件、写入探针或清理数据。"
      actions={<>
        <Button asChild variant="outline"><a href="/configuration-overview"><ListTree size={15} />配置总览</a></Button>
        <Button onClick={reload} disabled={loading}><RefreshCw size={15} className={loading ? "animate-spin" : ""} />重新检查</Button>
      </>} />
    <div className="grid gap-4 min-w-0">
      {error && <Notice error>{data ? "刷新失败，保留上次结果。" : "无法检查存储，请重试。"}</Notice>}
      {loading && !data && <Loading />}
      {data && <LocalPaths report={data} />}
      <section className="panel">
        <div className="panel-bar"><strong>其他存储位置</strong><span className="muted text-xs">部署参考 · 需到对应进程或设备确认</span></div>
        <dl className="inventory-other">{external.map(([name, info, key]) =>
          <div key={name}><dt>{name}</dt><dd>{info} {key && <a href={"/configuration-overview?q=" + key} className="inline-link">查看相关配置</a>}</dd></div>)}</dl>
      </section>
    </div>
  </>
}
