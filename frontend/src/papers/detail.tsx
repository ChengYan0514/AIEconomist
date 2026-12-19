import {
  Archive,
  ArrowLeft,
  BookOpen,
  ClipboardList,
  Database,
  Download,
  ExternalLink,
  FileText,
  Pencil,
  RotateCcw,
  ScanText,
  UploadCloud,
} from "lucide-react"
import { useState } from "react"
import { api, dateLabel, errorMessage, jobPath, paperPath, params, useQuery } from "../api"
import { Chip, CopyButton, Empty, isUnparsedPaperTitle, Loading, Modal, Notice } from "../components/shared"
import { Button } from "../components/ui/button"
import { PageHeader } from "../components/workspace"
import { usePermissions } from "../permissions"
import { navigate } from "../router"
import type { Job, JobKind, Page, Paper, PaperBlock, PaperJobRecord } from "../types"
import { MetadataForm, ReplaceOriginal } from "./forms"
import { PaperVectorPanel } from "./vector"
import { OriginalPreview } from "./original-preview"

import { CausalPaperCard } from "./causal-card"
import { PaperHistory } from "./history"
import { Reader } from "./reader"

export function PaperDetail({ id }: { id: string }) {
  const { can, canJob } = usePermissions()
  const canWrite = can("PAPER_WRITE")
  const canReadContent = can("CONTENT_READ")
  const canReadHistory = can("PAPER_READ") && can("JOB_READ")
  const path = paperPath(id)
  const result = useQuery<Paper>(path)
  const [tab, setTab] = useState<"metadata" | "file" | "text" | "history">("metadata")
  const activeTab = (tab === "history" ? canReadHistory : tab === "metadata" || canReadContent) ? tab : "metadata"
  const [dialog, setDialog] = useState<"edit" | "replace" | "archive" | null>(null)
  const [error, setError] = useState("")
  const [busy, setBusy] = useState(false)
  const paper = result.data

  if (!paper) return result.error ? <Notice error>{result.error.message}</Notice> : <Loading />

  async function statusChange() {
    if (!paper) return
    setBusy(true); setError("")
    try {
      await api(path + "/archive" + params({ version: paper.version }), { method: paper.archived ? "DELETE" : "POST" })
      setDialog(null)
      result.reload()
    } catch (cause) { setError(errorMessage(cause)) }
    finally { setBusy(false) }
  }

  async function start(kind: JobKind) {
    setBusy(true); setError("")
    try {
      const job = await api<Job>("/jobs", { method: "POST", body: JSON.stringify({ kind, paperIds: [id] }) })
      navigate(jobPath(job.jobId))
    } catch (cause) { setError(errorMessage(cause)) }
    finally { setBusy(false) }
  }

  const changed = () => {
    result.reload()
    setDialog(null)
  }
  const safeUrl = paper.url && /^https?:\/\//i.test(paper.url) ? paper.url : null
  const displayTitle = isUnparsedPaperTitle(paper.title, paper.paperId) ? "标题待解析" : paper.title!
  return <>
    <PageHeader editorial title={displayTitle} description={paper.authors?.replaceAll(";", " · ") || "作者未登记"}
      back={<div className="flex flex-wrap items-center gap-x-4">
        <a href="/papers" className="back-link"><ArrowLeft size={14} aria-hidden="true" />返回论文库</a>
        {paper.sourceId && <a href={"/journals" + params({ journal: paper.sourceId })} className="back-link">查看所属期刊</a>}
      </div>}
      actions={<>
        {canWrite && !paper.archived && <Button type="button" variant="outline" onClick={() => setDialog("edit")}><Pencil size={15} aria-hidden="true" />编辑书目</Button>}
        {canWrite && !paper.archived && !canReadContent && <Button type="button" variant="outline" onClick={() => setDialog("replace")}><UploadCloud size={15} aria-hidden="true" />更换原件</Button>}
        {canWrite && <Button type="button" variant="outline" onClick={() => setDialog("archive")}>{paper.archived ? <RotateCcw size={15} aria-hidden="true" /> : <Archive size={15} aria-hidden="true" />}{paper.archived ? "恢复论文" : "归档"}</Button>}
      </>} />
    {error && dialog !== "archive" && <Notice error>{error}</Notice>}
    {paper.archived && <Notice>此论文已归档。恢复后可以继续处理。</Notice>}
    <div className="detail-grid">
      <section className="panel detail-body">
        <div className="underline-tabs detail-tabs" role="group" aria-label="论文详情">
          <button type="button" aria-pressed={activeTab === "metadata"} onClick={() => setTab("metadata")}><FileText size={15} aria-hidden="true" />书目信息</button>
          {canReadContent && <button type="button" aria-pressed={activeTab === "file"} onClick={() => setTab("file")}><Download size={15} aria-hidden="true" />原始文件</button>}
          {canReadContent && <button type="button" aria-pressed={activeTab === "text"} onClick={() => setTab("text")}><BookOpen size={15} aria-hidden="true" />全文阅读</button>}
          {canReadHistory && <button type="button" aria-pressed={activeTab === "history"} onClick={() => setTab("history")}><ClipboardList size={15} aria-hidden="true" />处理记录</button>}
        </div>
        {activeTab === "metadata" && <dl className="metadata-grid">
          <div><dt>出版来源</dt><dd>
            {paper.sourceId ? <a className="inline-link" href={"/journals" + params({ journal: paper.sourceId })}>{paper.sourceName || paper.sourceId}</a> : "—"}
            {paper.sourceName && paper.sourceId && <small className="mono">{paper.sourceId}</small>}
          </dd></div>
          <div><dt>发表年份</dt><dd className="tabular-nums">{paper.year ?? "—"}</dd></div>
          <div><dt>DOI</dt><dd className="copyable-value">{paper.doi ? <><span className="mono">{paper.doi}</span><CopyButton value={paper.doi} label="复制 DOI" /></> : "—"}</dd></div>
          <div><dt>采集平台</dt><dd>{paper.provider || "—"}</dd></div>
          <div className="span-two"><dt>论文 ID</dt><dd className="copyable-value"><code className="id-plate mono break-all">{paper.paperId}</code><CopyButton value={paper.paperId} label="复制论文 ID" /></dd></div>
          <div className="span-two"><dt>原始链接</dt><dd>{safeUrl ? <a href={safeUrl} target="_blank" rel="noreferrer" className="inline-link">访问原始页面 <ExternalLink size={14} aria-hidden="true" /></a> : "—"}</dd></div>
        </dl>}
        {activeTab === "file" && <div className="original-panel">
          <div className="original-heading"><div><FileText size={17} aria-hidden="true" /><span title={paper.originalName || undefined}>{paper.originalName || "未登记原件"}</span></div><div className="flex flex-wrap gap-2">
            {paper.hasOriginal && <Button asChild variant="outline" size="sm"><a href={"/api" + path + "/file"} target="_blank" rel="noreferrer"><Download size={14} aria-hidden="true" />打开原件</a></Button>}
            {canWrite && !paper.archived && <Button type="button" variant="outline" size="sm" onClick={() => setDialog("replace")}><UploadCloud size={14} aria-hidden="true" />更换原件</Button>}
          </div></div>
          {!paper.hasOriginal ? <Empty title="原件当前不可读取">历史正文仍可在全文阅读中查阅。</Empty> :
            <OriginalPreview fileUrl={"/api" + path + "/file"} originalType={paper.originalType} originalName={paper.originalName} revision={paper.revision} />}
        </div>}
        {activeTab === "text" && <Reader path={path} revision={paper.revision} />}
        {activeTab === "history" && <PaperHistory path={path} legacy={paper.legacy} />}
      </section>
      <aside className="detail-aside">
        <section className="panel detail-card">
          <div className="detail-card-title"><ScanText size={16} strokeWidth={1.7} aria-hidden="true" /><h2>全文处理</h2><Chip status={paper.status} /></div>
          <div className="small-facts">
            <div><span>当前原件</span><strong className="mono">{paper.originalType || "—"}</strong></div>
            <div><span>原件修订</span><strong className="tabular-nums">Rev. {paper.revision}</strong></div>
            <div><span>最近更新</span><strong className="tabular-nums">{dateLabel(paper.updatedAt)}</strong></div>
          </div>
          {!paper.archived && canJob("PARSE") && <>
            <div className="card-actions">
              <Button type="button" variant="default" disabled={busy || !paper.hasOriginal || paper.originalType !== "PDF"} onClick={() => start("PARSE")}><ScanText size={15} aria-hidden="true" />{paper.status === "PUBLISHED" || paper.latestParseId ? "重新解析" : "开始解析"}</Button>
            </div>
            <p className="muted text-xs mt-2 mb-0">解析成功后将自动发布全文；相同 PDF 与解析配置自动复用已有核验产物。</p>
          </>}
        </section>
        <section className="panel detail-card">
          <div className="detail-card-title"><Database size={16} strokeWidth={1.7} aria-hidden="true" /><h2>OpenAlex 关联</h2></div>
          {paper.matchedWorkId ? <div className="info-box"><strong>已关联</strong><code className="mono">{paper.matchedWorkId}</code></div> :
            <p className="muted text-sm leading-relaxed">可以使用所选期刊的作品元数据匹配此论文。</p>}
          {canJob("MATCH") && !paper.archived && !paper.matchedWorkId && <Button className="mt-3 w-full" type="button" variant="outline" disabled={busy} onClick={() => start("MATCH")}>匹配论文</Button>}
        </section>
        <PaperVectorPanel paper={paper} changed={result.reload} />
        {can("CAUSAL_READ") && <CausalPaperCard paper={paper} canExtract={can("CAUSAL_EXTRACT")} />}
      </aside>
    </div>
    {canWrite && dialog === "edit" && <MetadataForm paper={paper} close={() => setDialog(null)} done={changed} />}
    {canWrite && dialog === "replace" && <ReplaceOriginal paper={paper} close={() => setDialog(null)} done={changed} />}
    {canWrite && dialog === "archive" && <Modal title={paper.archived ? "恢复这篇论文？" : "归档这篇论文？"}
      description={paper.archived
        ? (paper.status === "READY"
          ? "恢复论文时将校验并自动发布该记录的历史待发布全文；若校验失败将保持归档。"
          : "论文会重新出现在论文库。")
        : "归档后仍可在归档视图查看和恢复，原件与全文会保留。"}
      onClose={() => { setError(""); setDialog(null) }}>
      <div className="modal-body form-stack">{error && <Notice error>{error}</Notice>}
        <div className="modal-actions"><Button type="button" variant="outline" onClick={() => { setError(""); setDialog(null) }}>取消</Button><Button type="button" disabled={busy} onClick={statusChange}>{paper.archived ? "恢复" : "确认归档"}</Button></div>
      </div>
    </Modal>}
  </>
}
