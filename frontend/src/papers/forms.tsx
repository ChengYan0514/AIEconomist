import { Download, FileArchive, FileText, UploadCloud } from "lucide-react"
import { useState, type FormEvent } from "react"
import { api, errorMessage, jobPath, paperPath, params } from "../api"
import { Modal, Notice, SourceField, jobKinds } from "../components/shared"
import { Button } from "../components/ui/button"
import { usePermissions } from "../permissions"
import { navigate } from "../router"
import type { Job, JobKind, Paper } from "../types"

export function MetadataForm({ paper, close, done }: { paper?: Paper; close: () => void; done: (paper: Paper) => void }) {
  const [source, setSource] = useState(paper?.sourceId ?? "")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    form.set("sourceId", source)
    setBusy(true); setError("")
    try {
      const result = paper ? await api<Paper>(paperPath(paper.paperId), {
        method: "PATCH", body: JSON.stringify({ ...Object.fromEntries(form), year: Number(form.get("year")), version: paper.version }),
      }) : await api<Paper>("/papers", { method: "POST", body: form })
      done(result)
    } catch (reason) { setError(errorMessage(reason)) }
    finally { setBusy(false) }
  }

  return <Modal title={paper ? "编辑论文" : "上传单篇论文"} description={paper ? "保存后沿用已登记的论文 ID。" : "填写 4 项必填书目信息，上传 PDF 原件。"} onClose={close}>
    <form className="modal-body form-stack" onSubmit={submit}>
      {error && <Notice error>{error}</Notice>}
      <label>论文标题<input className="field" name="title" defaultValue={paper?.title ?? ""} required maxLength={2000} /></label>
      <div className="field-grid">
        <label>出版来源<SourceField value={source} change={setSource} required /></label>
        <label>发表年份<input className="field" name="year" type="number" defaultValue={paper?.year ?? ""} min={1000} max={9999} required /></label>
      </div>
      <label>作者<input className="field" name="authors" defaultValue={paper?.authors ?? ""} placeholder="按原顺序输入，多名作者用英文分号隔开" required maxLength={2000} /></label>
      <div className="field-grid">
        <label>DOI<input className="field" name="doi" defaultValue={paper?.doi ?? ""} placeholder="选填" /></label>
        <label>采集平台<input className="field" name="provider" defaultValue={paper?.provider ?? ""} placeholder="选填" /></label>
      </div>
      <label>原始链接<input className="field" name="url" type="url" defaultValue={paper?.url ?? ""} placeholder="选填" /></label>
      {!paper && <UploadField name="file" accept=".pdf,application/pdf" label="选择 PDF 原件" description="单个文件最多 100 MiB" />}
      <div className="modal-actions"><Button type="button" variant="outline" onClick={close}>取消</Button><Button disabled={busy}>{busy ? "正在保存…" : paper ? "保存变更" : "上传论文"}</Button></div>
    </form>
  </Modal>
}

const CSV_TEMPLATE = "\uFEFF" + [
  "source_id,year,paper_title,authors,file_path,doi,url,provider",
  "S181171746,2024,Example paper title,Alice Smith;Bob Lee,files/paper_1.pdf,10.1000/example,https://example.org/paper,springer",
].join("\n") + "\n"

function downloadCsvTemplate() {
  const blob = new Blob([CSV_TEMPLATE], { type: "text/csv;charset=utf-8" })
  const url = URL.createObjectURL(blob)
  const link = document.createElement("a")
  link.href = url
  link.download = "paperflow-import-template.csv"
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}

export function ArchiveUpload({ close }: { close: () => void }) {
  const [error, setError] = useState("")
  const [busy, setBusy] = useState(false)
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data = new FormData(event.currentTarget)
    setBusy(true); setError("")
    try {
      const job = await api<Job>("/imports", { method: "POST", body: data })
      close()
      navigate(jobPath(job.jobId))
    } catch (reason) { setError(errorMessage(reason)) }
    finally { setBusy(false) }
  }
  return <Modal title="批量导入原件" description="上传 ZIP，先核对预检结果，再确认导入。" onClose={close}>
    <form className="modal-body form-stack" onSubmit={submit}>
      {error && <Notice error>{error}</Notice>}
      <UploadField name="file" accept=".zip,application/zip" label="选择 ZIP 导入包" description="包含 1 个 UTF-8 CSV 和对应原件，单包 ≤ 256 MiB" zip />
      <div className="info-box import-guide">
        <div className="import-guide-head">
          <strong>ZIP 与 CSV 格式要求</strong>
          <Button type="button" variant="outline" size="sm" onClick={downloadCsvTemplate}>
            <Download size={13.5} aria-hidden="true" />下载 CSV 模板
          </Button>
        </div>
        <ul className="import-guide-list">
          <li><strong>必填列：</strong><code>source_id</code>（OpenAlex 来源 ID，如 <code>S181171746</code>）、<code>year</code>（4 位年份）、<code>paper_title</code>、<code>authors</code>（多人用英文分号 <code>;</code> 分隔）、<code>file_path</code>（包内 <code>/</code> 相对路径，禁止 <code>\</code> 或 <code>..</code>）。</li>
          <li><strong>选填列：</strong><code>doi</code>、<code>url</code>（<code>http://</code> 或 <code>https://</code>）、<code>provider</code>。</li>
          <li><strong>编码与数量：</strong>包内有且仅有 1 个 <strong>UTF-8</strong> CSV（≤ 8 MiB，≤ 3,000 行，避免 GBK 或打入 <code>__MACOSX</code>）；ZIP 整包 ≤ 256 MiB、解压 ≤ 3 GiB、条目 ≤ 10,000 且文件名须为 UTF-8。</li>
          <li><strong>原件文件：</strong>支持 <code>.pdf</code>、<code>.xml</code>、<code>.html</code> / <code>.htm</code>，单文件 ≤ 100 MiB 且校验真实文件头（后续解析目前支持 PDF）。</li>
        </ul>
        <details className="import-guide-example">
          <summary>查看推荐包内目录结构</summary>
          <pre><code>{`batch.zip
├── manifest.csv
└── files/
    ├── paper_1.pdf
    └── paper_2.html`}</code></pre>
        </details>
      </div>
      <div className="modal-actions"><Button type="button" variant="outline" onClick={close}>取消</Button><Button disabled={busy}>{busy ? "正在预检…" : "开始预检"}</Button></div>
    </form>
  </Modal>
}

export function ReplaceOriginal({ paper, close, done }: { paper: Paper; close: () => void; done: (paper: Paper) => void }) {
  const [error, setError] = useState("")
  const [busy, setBusy] = useState(false)
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data = new FormData(event.currentTarget)
    setBusy(true); setError("")
    try {
      done(await api<Paper>(paperPath(paper.paperId) + "/file" + params({ version: paper.version }), { method: "PUT", body: data }))
    } catch (reason) { setError(errorMessage(reason)) }
    finally { setBusy(false) }
  }
  return <Modal title="更换原件" description="新原件需要重新解析，解析成功后将自动发布全文。" onClose={close}>
    <form className="modal-body form-stack" onSubmit={submit}>
      {error && <Notice error>{error}</Notice>}
      <UploadField name="file" accept=".pdf,application/pdf" label="选择新的 PDF" description="单个文件最多 100 MiB" />
      <div className="modal-actions"><Button type="button" variant="outline" onClick={close}>取消</Button><Button disabled={busy}>{busy ? "正在替换…" : "保存新原件"}</Button></div>
    </form>
  </Modal>
}

export function ProcessPapers({ ids, defaultSourceId = "", close }: { ids: string[]; defaultSourceId?: string; close: () => void }) {
  const { canJob } = usePermissions()
  const stages = (["PARSE", "MATCH", "VECTORIZE"] as const).filter(canJob)
  const [kind, setKind] = useState<JobKind>(stages[0] ?? "VECTORIZE")
  const [byRange, setByRange] = useState(ids.length === 0)
  const [source, setSource] = useState(defaultSourceId)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    const force = kind === "VECTORIZE" && fields.get("force") === "on"
    const from = fields.get("yearFrom")
    const to = fields.get("yearTo")
    const scope = byRange ? { sourceId: source, yearFrom: from ? Number(from) : undefined, yearTo: to ? Number(to) : undefined } : { paperIds: ids }
    const payload = kind === "VECTORIZE" ? { kind, ...scope, force } : { kind, ...scope }
    setBusy(true); setError("")
    try {
      const job = await api<Job>("/jobs", { method: "POST", body: JSON.stringify(payload) })
      close()
      navigate(jobPath(job.jobId))
    } catch (reason) { setError(errorMessage(reason)) }
    finally { setBusy(false) }
  }
  return <Modal title="提交论文处理" description="选择阶段和目标。提交后，可在「导入与处理」查看逐项结果。" onClose={close}>
    <form className="modal-body form-stack" onSubmit={submit}>
      {error && <Notice error>{error}</Notice>}
      <label>处理阶段<select className="field" name="kind" value={kind} onChange={(event) => setKind(event.target.value as JobKind)}>{stages.map((kind) => <option key={kind} value={kind}>{jobKinds[kind]}</option>)}</select></label>
      {kind === "PARSE" && <p className="muted text-xs m-0">解析成功后将自动发布全文；相同 PDF 与解析配置会自动复用已有核验产物。</p>}
      {kind === "VECTORIZE" && <label className="flex gap-2 items-center"><input type="checkbox" name="force" />强制重算已有向量</label>}
      <div className="segmented">
        <button type="button" aria-pressed={!byRange} onClick={() => setByRange(false)} disabled={!ids.length}>所选论文 {ids.length > 0 && <>({ids.length})</>}</button>
        <button type="button" aria-pressed={byRange} onClick={() => setByRange(true)}>按期刊处理</button>
      </div>
      {byRange && <>
        <label>出版来源<SourceField value={source} change={setSource} required /></label>
        <div className="field-grid">
          <label>起始年份<input className="field" type="number" name="yearFrom" min={1000} max={9999} placeholder="不限" /></label>
          <label>结束年份<input className="field" type="number" name="yearTo" min={1000} max={9999} placeholder="不限" /></label>
        </div>
      </>}
      <div className="modal-actions"><Button type="button" variant="outline" onClick={close}>取消</Button><Button disabled={busy}>{busy ? "正在提交…" : "提交任务"}</Button></div>
    </form>
  </Modal>
}

function UploadField({ name, accept, label, description, zip }: { name: string; accept: string; label: string; description: string; zip?: boolean }) {
  const [filename, setFilename] = useState("")
  const Icon = filename ? (zip ? FileArchive : FileText) : UploadCloud
  return <label className="upload-field">
    <input name={name} type="file" accept={accept} onChange={(event) => setFilename(event.target.files?.[0]?.name ?? "")} required />
    <span className="upload-icon"><Icon size={23} /></span>
    <strong>{filename || label}</strong><span>{description}</span>
  </label>
}
