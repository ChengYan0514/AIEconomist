import {
  Archive, BookOpen, BookOpenCheck, ClipboardList, Database, ExternalLink, Eye, FileText, Network,
  Play, Plus, ScanText, Search, SlidersHorizontal, Sparkles, Upload, Workflow, X,
} from "lucide-react"
import { useEffect, useState, type FormEvent, type MouseEvent } from "react"
import { api, dateLabel, errorMessage, jobPath, paperPath, params, useQuery } from "../api"
import {
  extractionEntryHref, paperClaimsPath, type CausalPaperSummary, type PaperCausalStatusInfo, type PaperCausalStatusType,
} from "../causal/types"
import { Drawer } from "../components/drawer"
import {
  Chip, CopyButton, Empty, isUnparsedPaperTitle, JobChip, jobKinds, Loading, Modal, Notice, Pagination,
  shortId, SourceField, StatusBadge, TableDensityControl, TableSkeleton, useTableDensity, paperLabels,
} from "../components/shared"
import { Button } from "../components/ui/button"
import { PageHeader } from "../components/workspace"
import { usePermissions } from "../permissions"
import { navigate, useLocation } from "../router"
import type { Job, JobKind, Page, Paper, PaperBlock, PaperJobRecord, PaperStatus } from "../types"
import { VectorBadge, VectorOverview, VectorSearch, vectorLabels, type VectorStatus } from "./vector"
import { PaperCsvExport } from "./export"
import { ArchiveUpload, MetadataForm, ProcessPapers } from "./forms"

const size = 20
const initial = { q: "", sourceId: "", yearFrom: "", yearTo: "", status: "", causalStatus: "", vectorStatus: "" }
type FilterState = typeof initial

export const CAUSAL_STATUS_LABELS: Record<string, [string, string]> = {
  NOT_EXTRACTED: ["未抽取", "neutral"],
  EXTRACTING: ["抽取中", "processing"],
  PENDING_REVIEW: ["待审核", "warning"],
  EXTRACTED: ["已抽取", "success"],
  EXTRACTED_NO_CAUSAL: ["已抽取（无因果）", "neutral"],
  FAILED: ["抽取失败", "error"],
  PREREQUISITE_MISSING: ["前置未完成", "neutral"],
}

function causalStatusTooltip(status: PaperCausalStatusType): string | undefined {
  if (status === "PREREQUISITE_MISSING") return "需先完成全文发布并关联 OpenAlex 作品，方可发起因果抽取"
  if (status === "FAILED") return "因果抽取异常失败，点击该行查看失败日志或重试"
  if (status === "PENDING_REVIEW") return "抽取已完成，等待人工审核确认后入库"
  return undefined
}

function parseUrl(search: string): { filter: FilterState; archived: boolean } {
  const sp = new URLSearchParams(search)
  const rawStatus = sp.get("status") ?? ""
  const rawCausal = sp.get("causalStatus") ?? ""
  const rawVector = sp.get("vectorStatus") ?? ""
  return {
    filter: {
      q: sp.get("q") ?? "",
      sourceId: sp.get("sourceId") ?? "",
      yearFrom: sp.get("yearFrom") ?? "",
      yearTo: sp.get("yearTo") ?? "",
      status: Object.hasOwn(paperLabels, rawStatus) ? rawStatus : "",
      causalStatus: Object.hasOwn(CAUSAL_STATUS_LABELS, rawCausal) ? rawCausal : "",
      vectorStatus: Object.hasOwn(vectorLabels, rawVector) ? rawVector : "",
    },
    archived: sp.get("archived") === "true",
  }
}

export function Library() {
  const loc = useLocation()
  const { can, canJob, canProcess } = usePermissions()
  const canWrite = can("PAPER_WRITE")
  const canCausalExtract = can("CAUSAL_EXTRACT")
  const initialState = parseUrl(loc.search)
  const [filter, setFilter] = useState<FilterState>(initialState.filter)
  const [draft, setDraft] = useState<FilterState>(initialState.filter)
  const [archived, setArchived] = useState(initialState.archived)
  const [showMoreFilters, setShowMoreFilters] = useState(
    () => Boolean(initialState.filter.sourceId || initialState.filter.yearFrom || initialState.filter.yearTo),
  )
  const canSelect = !archived && (canProcess || canCausalExtract)
  const [page, setPage] = useState(0)
  const [selected, setSelected] = useState<Map<string, Paper>>(new Map())
  const [dialog, setDialog] = useState<"upload" | "archive" | "process" | "confirm-causal" | "vector-overview" | "vector-search" | null>(null)
  const [previewPaper, setPreviewPaper] = useState<Paper | null>(null)
  const [density, setDensity] = useTableDensity()

  const [optimisticCausalStatus, setOptimisticCausalStatus] = useState<Record<string, PaperCausalStatusType>>({})
  const [causalLaunchNotice, setCausalLaunchNotice] = useState<string>("")
  const [extractingDirectly, setExtractingDirectly] = useState(false)

  useEffect(() => {
    const parsed = parseUrl(loc.search)
    setFilter(parsed.filter)
    setDraft(parsed.filter)
    setArchived(parsed.archived)
    if (parsed.filter.sourceId || parsed.filter.yearFrom || parsed.filter.yearTo) {
      setShowMoreFilters(true)
    }
    setPage(0)
    setSelected(new Map())
  }, [loc.search])

  const query = params({ q: filter.q, sourceId: filter.sourceId, yearFrom: filter.yearFrom,
    yearTo: filter.yearTo, status: filter.status, causalStatus: filter.causalStatus, archived })
  const result = useQuery<Page<Paper>>("/papers" + params({ ...filter, archived, page, size }))
  const rows = result.data?.items ?? []

  useEffect(() => {
    setOptimisticCausalStatus({})
  }, [result.data])

  function resolveCausalStatus(paper: Paper): PaperCausalStatusType {
    return optimisticCausalStatus[paper.paperId]
      ?? paper.causalStatus
      ?? (paper.status === "PUBLISHED" && paper.matchedWorkId ? "NOT_EXTRACTED" : "PREREQUISITE_MISSING")
  }

  function partitionSelectedForCausal() {
    const executable: string[] = []
    let skippedCount = 0
    for (const [id, selectedPaper] of selected) {
      const paper = rows.find((row) => row.paperId === id) ?? selectedPaper
      const st = resolveCausalStatus(paper)
      const eligible = !paper.archived && paper.status === "PUBLISHED" && Boolean(paper.matchedWorkId)
      if (eligible && (st === "NOT_EXTRACTED" || st === "FAILED")) {
        executable.push(id)
      } else {
        skippedCount++
      }
    }
    return { executable, skippedCount }
  }

  async function launchDirectCausalExtraction() {
    if (selected.size === 0) return
    setExtractingDirectly(true)
    setCausalLaunchNotice("")
    const { executable, skippedCount } = partitionSelectedForCausal()

    if (executable.length === 0) {
      setCausalLaunchNotice(`所选 ${selected.size} 篇论文均不满足抽取条件（需已关联 OpenAlex、已发布全文且未处于抽取中），已跳过。`)
      setExtractingDirectly(false)
      setDialog(null)
      return
    }

    try {
      await api<{ batchId: string }>("/causal/extractions", {
        method: "POST",
        body: JSON.stringify({
          target: { mode: "PAPER_IDS", paperIds: executable },
          ingestionMode: "RAW",
          reviewPolicy: "MANUAL_REVIEW",
        }),
      })
      const notice = skippedCount > 0
        ? `正在对 ${executable.length} 篇论文发起因果抽取（自动跳过 ${skippedCount} 篇不可抽取论文）。`
        : `正在对 ${executable.length} 篇论文发起因果抽取。`
      setCausalLaunchNotice(notice)
      setSelected(new Map())
      setOptimisticCausalStatus((prev) => {
        const next = { ...prev }
        executable.forEach((id) => { next[id] = "EXTRACTING" })
        return next
      })
      setDialog(null)
    } catch (err: any) {
      setCausalLaunchNotice("发起因果抽取失败：" + (err?.message || "网络或服务端错误"))
      setDialog(null)
    } finally {
      setExtractingDirectly(false)
    }
  }

  function syncUrl(nextFilter: FilterState, nextArchived: boolean) {
    const search = params({
      q: nextFilter.q || undefined,
      sourceId: nextFilter.sourceId || undefined,
      yearFrom: nextFilter.yearFrom || undefined,
      yearTo: nextFilter.yearTo || undefined,
      status: nextFilter.status || undefined,
      causalStatus: nextFilter.causalStatus || undefined,
      vectorStatus: nextFilter.vectorStatus || undefined,
      archived: nextArchived ? "true" : undefined,
    })
    const target = "/papers" + search
    if (target !== window.location.pathname + window.location.search) {
      navigate(target, { replace: true })
    }
  }

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    applyFilter(draft)
  }

  function applyFilter(next: FilterState, nextArchived = archived) {
    syncUrl(next, nextArchived)
    setPage(0)
    setSelected(new Map())
    setFilter(next)
    setDraft(next)
    setArchived(nextArchived)
  }

  function switchArchive(value: boolean) {
    syncUrl(filter, value)
    setArchived(value)
    setPage(0)
    setSelected(new Map())
  }

  function toggle(paper: Paper) {
    setSelected((current) => {
      const next = new Map(current)
      if (next.has(paper.paperId)) next.delete(paper.paperId)
      else next.set(paper.paperId, paper)
      return next
    })
  }
  const allChecked = rows.length > 0 && rows.every((paper) => selected.has(paper.paperId))
  function togglePage() {
    setSelected((current) => {
      const next = new Map(current)
      rows.forEach((paper) => allChecked ? next.delete(paper.paperId) : next.set(paper.paperId, paper))
      return next
    })
  }
  function update(key: keyof FilterState, value: string) {
    setDraft((old) => ({ ...old, [key]: value }))
  }

  function onRowClick(event: MouseEvent<HTMLTableRowElement>, paper: Paper) {
    const target = event.target as HTMLElement
    if (target.closest("a, button, input, label")) return
    setPreviewPaper(paper)
  }

  const secondaryCount = Number(Boolean(draft.sourceId)) + Number(Boolean(draft.yearFrom || draft.yearTo))

  const activeChips: { key: string; label: string; clear: () => void }[] = []
  if (filter.q) activeChips.push({ key: "q", label: `关键词：${filter.q}`, clear: () => applyFilter({ ...filter, q: "" }) })
  if (filter.sourceId) activeChips.push({ key: "source", label: `出版来源：${filter.sourceId}`, clear: () => applyFilter({ ...filter, sourceId: "" }) })
  if (filter.yearFrom || filter.yearTo) {
    const label = filter.yearFrom && filter.yearTo ? `年份：${filter.yearFrom}–${filter.yearTo}` :
      filter.yearFrom ? `年份：${filter.yearFrom} 起` : `年份：截至 ${filter.yearTo}`
    activeChips.push({ key: "year", label, clear: () => applyFilter({ ...filter, yearFrom: "", yearTo: "" }) })
  }
  if (filter.status) {
    const statusLabel = paperLabels[filter.status as PaperStatus]?.[0] ?? filter.status
    activeChips.push({ key: "status", label: `状态：${statusLabel}`, clear: () => applyFilter({ ...filter, status: "" }) })
  }
  if (filter.causalStatus) {
    const causalLabel = CAUSAL_STATUS_LABELS[filter.causalStatus]?.[0] ?? filter.causalStatus
    activeChips.push({ key: "causalStatus", label: `因果抽取状态：${causalLabel}`, clear: () => applyFilter({ ...filter, causalStatus: "" }) })
  }

  if (filter.vectorStatus) activeChips.push({ key: "vectorStatus",
    label: `向量状态：${vectorLabels[filter.vectorStatus as VectorStatus][0]}`,
    clear: () => applyFilter({ ...filter, vectorStatus: "" }) })

  const causalPartition = dialog === "confirm-causal" ? partitionSelectedForCausal() : null

  return <>
    <PageHeader title="论文库" description="按书目、出版来源、发表年份与全文阶段检索典藏文献，点击行即可侧滑预览详情并支持批量处理。" actions={<>
      <Button type="button" variant="outline" onClick={() => setDialog("vector-overview")}><Database size={15} aria-hidden="true" />向量概览</Button>
      {can("CONTENT_READ") && <Button type="button" variant="outline" onClick={() => setDialog("vector-search")}><Search size={15} aria-hidden="true" />试搜正文</Button>}
      {can("PAPER_CSV_EXPORT") && <PaperCsvExport query={query} />}
      {canWrite && <Button type="button" variant="outline" onClick={() => setDialog("upload")}><Plus size={15} aria-hidden="true" />上传单篇</Button>}
      {canJob("ORIGINAL_IMPORT") && <Button type="button" onClick={() => setDialog("archive")}><Upload size={15} aria-hidden="true" />批量导入</Button>}
    </>} />

    <form className="panel filter-deck" onSubmit={apply}>
      <div className="filter-bar">
        <label className="search-box">
          <Search size={15} aria-hidden="true" />
          <input className="field" type="search" value={draft.q} placeholder="搜索标题、作者、DOI 或论文 ID" aria-label="搜索论文" onChange={(e) => update("q", e.target.value)} />
        </label>
        <select className="field" aria-label="处理状态" value={draft.status} onChange={(e) => update("status", e.target.value)}>
          <option value="">全文状态</option>
          <option value="PUBLISHED">已发布全文</option>
          {(archived || draft.status === "READY" || filter.status === "READY") && <option value="READY">历史待发布</option>}
          <option value="UNPROCESSED">待解析</option>
          <option value="FAILED">处理失败</option>
          <option value="UNSUPPORTED">格式暂不支持</option>
        </select>
        <select className="field" aria-label="因果抽取状态" value={draft.causalStatus} onChange={(e) => update("causalStatus", e.target.value)}>
          <option value="">因果抽取状态</option>
          <option value="NOT_EXTRACTED">未抽取</option>
          <option value="EXTRACTED">已抽取（有因果）</option>
          <option value="EXTRACTED_NO_CAUSAL">已抽取（无因果）</option>
          <option value="FAILED">抽取失败</option>
          <option value="PREREQUISITE_MISSING">前置未完成</option>
          <option value="EXTRACTING">抽取中</option>
          <option value="PENDING_REVIEW">待审核</option>
        </select>
        <select className="field" aria-label="向量状态" value={draft.vectorStatus} onChange={(event) => update("vectorStatus", event.target.value)}>
          <option value="">向量状态</option>
          {Object.entries(vectorLabels).map(([status, [label]]) => <option key={status} value={status}>{label}</option>)}
        </select>
        <div className="filter-actions">
          <Button type="button" variant="ghost" size="sm" aria-expanded={showMoreFilters} onClick={() => setShowMoreFilters((v) => !v)}>
            <SlidersHorizontal size={14} aria-hidden="true" />
            更多筛选
            {secondaryCount > 0 && <span className="filter-more-count">{secondaryCount}</span>}
          </Button>
          <Button type="submit" variant="outline">查询</Button>
          {activeChips.length > 0 && <Button type="button" variant="ghost" onClick={() => applyFilter(initial)}>重置</Button>}
        </div>
      </div>

      {showMoreFilters && <div className="filter-bar-secondary">
        <label><span className="sr-only">出版来源</span><SourceField value={draft.sourceId} change={(value) => update("sourceId", value)} placeholder="出版来源（名称或 OpenAlex 来源 ID）" /></label>
        <div className="year-filter">
          <input className="field" type="number" min={1000} max={9999} aria-label="起始年份" placeholder="起始年" value={draft.yearFrom} onChange={(e) => update("yearFrom", e.target.value)} />
          <span aria-hidden="true">–</span>
          <input className="field" type="number" min={1000} max={9999} aria-label="结束年份" placeholder="结束年" value={draft.yearTo} onChange={(e) => update("yearTo", e.target.value)} />
        </div>
      </div>}
    </form>

    {activeChips.length > 0 && <div className="active-filters" aria-label="当前生效筛选">
      {activeChips.map((chip) => (
        <span key={chip.key} className="active-filter-chip">
          <span>{chip.label}</span>
          <button type="button" aria-label={"移除" + chip.label} onClick={chip.clear}><X size={12} aria-hidden="true" /></button>
        </span>
      ))}
    </div>}

    {!archived && filter.status === "READY" && (
      <div className="mb-3">
        <Notice>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span>系统已切换为「解析即发布」，未归档论文不再停留在待发布状态。历史归档中的待发布记录可在「归档」视图查看。</span>
            <span className="flex flex-wrap gap-2">
              <Button type="button" variant="outline" size="sm" onClick={() => applyFilter({ ...filter, status: "" })}>清空状态筛选</Button>
              <Button type="button" variant="outline" size="sm" onClick={() => switchArchive(true)}>查看归档</Button>
            </span>
          </div>
        </Notice>
      </div>
    )}

    {causalLaunchNotice && (
      <div className="mb-3">
        <Notice>{causalLaunchNotice}</Notice>
      </div>
    )}

    <section className="panel library-panel">
      <div className="panel-bar library-bar">
        <div className="panel-tabs" role="group" aria-label="论文库视图">
          <button type="button" aria-pressed={!archived} onClick={() => switchArchive(false)}><BookOpenCheck size={14} aria-hidden="true" />论文列表</button>
          <button type="button" aria-pressed={archived} onClick={() => switchArchive(true)}><Archive size={14} aria-hidden="true" />归档</button>
        </div>
        <div className="panel-bar-tools">
          <TableDensityControl value={density} onChange={setDensity} />
          {canProcess && !archived && selected.size === 0 && (
            <Button type="button" variant="outline" size="sm" onClick={() => setDialog("process")}>
              <Workflow size={14} aria-hidden="true" />批量处理
            </Button>
          )}
        </div>
      </div>

      {canSelect && selected.size > 0 && (
        <div className="bulk-bar">
          <div className="bulk-bar-left">
            <span role="status" className="bulk-bar-count">已选择 {selected.size} 篇</span>
            <Button type="button" variant="ghost" size="sm" onClick={() => setSelected(new Map())}>取消选择</Button>
          </div>
          <div className="bulk-bar-actions">
            {canProcess && (
              <Button type="button" size="sm" onClick={() => setDialog("process")}>
                <Workflow size={14} aria-hidden="true" />批量处理
              </Button>
            )}
            {canCausalExtract && (
              <Button type="button" variant={canProcess ? "outline" : "default"} size="sm" disabled={extractingDirectly} onClick={() => setDialog("confirm-causal")}>
                <Sparkles size={14} aria-hidden="true" />发起因果抽取
              </Button>
            )}
            {canCausalExtract && (
              <Button asChild variant="outline" size="sm">
                <a href={extractionEntryHref({ mode: "PAPER_IDS", ids: [...selected.keys()] })}><Play size={14} aria-hidden="true" />高级抽取</a>
              </Button>
            )}
          </div>
        </div>
      )}

      {result.error ? (
        <div className="p-5">
          <Notice error>{result.error.message}</Notice>
          <Button className="mt-3" variant="outline" onClick={result.reload}>重新加载</Button>
        </div>
      ) : result.loading && !rows.length ? (
        <TableSkeleton rows={7} label="正在加载论文列表…" />
      ) : !rows.length ? (
        <Empty
          variant={activeChips.length > 0 ? "search" : "empty"}
          title={archived ? "没有归档论文" : "没有找到论文"}
        >
          {canJob("ORIGINAL_IMPORT") ? "调整筛选条件，或通过批量导入添加原件。" : "调整筛选条件后重试。"}
        </Empty>
      ) : (
        <div className="table-scroll is-sticky-head" tabIndex={0} role="region" aria-label="论文列表表格">
          <table className="data-table paper-table" data-density={density}>
            <thead>
              <tr>
                {canSelect && (
                  <th className="check-cell">
                    <input type="checkbox" checked={allChecked} onChange={togglePage} aria-label="选择本页全部论文" />
                  </th>
                )}
                <th scope="col">论文</th>
                <th scope="col">出版来源</th>
                <th scope="col">年份</th>
                <th scope="col">全文状态</th>
                <th scope="col">因果抽取状态</th>
                <th scope="col">全文向量</th>
                <th scope="col">OpenAlex</th>
                <th scope="col" className="preview-col"><span className="sr-only">快览</span></th>
              </tr>
            </thead>
            <tbody>
              {rows.map((paper) => {
                const unparsed = isUnparsedPaperTitle(paper.title, paper.paperId)
                const titleText = unparsed ? "标题待解析" : paper.title!
                const cStatus = resolveCausalStatus(paper)
                const [cLabel, cTone] = CAUSAL_STATUS_LABELS[cStatus] ?? [cStatus, "neutral"]
                const claimCount = paper.causalClaimCount ?? 0
                const displayLabel = cStatus === "EXTRACTED" && claimCount > 0 ? `已抽取（${claimCount}条）` : cLabel
                const isSelected = selected.has(paper.paperId) || previewPaper?.paperId === paper.paperId

                return <tr
                  key={paper.paperId}
                  className={"is-clickable" + (isSelected ? " row-selected" : "")}
                  onClick={(e) => onRowClick(e, paper)}
                >
                  {canSelect && (
                    <td className="check-cell">
                      <input
                        type="checkbox"
                        checked={selected.has(paper.paperId)}
                        onChange={() => toggle(paper)}
                        aria-label={"选择 " + (paper.title || paper.paperId)}
                      />
                    </td>
                  )}
                  <td className="title-cell">
                    <a href={paperPath(paper.paperId)} className={unparsed ? "paper-title-unparsed" : undefined}>
                      {titleText}
                    </a>
                    <div className="paper-subline">
                      <span>{paper.authors?.replaceAll(";", " · ") || "作者未登记"}</span>
                      {unparsed && (
                        <span className="paper-id-chip" title={paper.paperId}>
                          <span>{shortId(paper.paperId)}</span>
                          <CopyButton value={paper.paperId} label="复制论文 ID" compact />
                        </span>
                      )}
                    </div>
                  </td>
                  <td className="source-cell">
                    {paper.sourceId ? (
                      <a className="source-jump" href={"/journals" + params({ journal: paper.sourceId })}>
                        {paper.sourceName || paper.sourceId}
                      </a>
                    ) : "—"}
                  </td>
                  <td className="year-cell">{paper.year ?? "—"}</td>
                  <td><Chip status={paper.status} /></td>
                  <td>
                    <StatusBadge
                      tone={cTone}
                      label={displayLabel}
                      pulse={cStatus === "EXTRACTING"}
                      tooltip={causalStatusTooltip(cStatus)}
                    />
                  </td>
                  <td><VectorBadge status={paper.vectorStatus} count={paper.vectorChunkCount} /></td>
                  <td className="association-cell">
                    {paper.matchedWorkId ? (
                      <>
                        <span className="assoc-linked">已关联</span>
                        <small className="mono">{paper.matchedWorkId}</small>
                      </>
                    ) : (
                      <span className="muted">未关联</span>
                    )}
                  </td>
                  <td className="preview-col">
                    <Button
                      type="button"
                      variant="ghost"
                      size="icon"
                      className="preview-trigger"
                      aria-label={"快览 " + (paper.title || paper.paperId)}
                      title="快速预览"
                      onClick={() => setPreviewPaper(paper)}
                    >
                      <Eye size={15} aria-hidden="true" />
                    </Button>
                  </td>
                </tr>
              })}
            </tbody>
          </table>
        </div>
      )}
      {result.data && !result.error && <Pagination page={page} size={size} total={result.data.total} change={setPage} />}
    </section>

    {previewPaper && <PaperQuickDrawer paper={previewPaper} onClose={() => setPreviewPaper(null)} />}
    {canWrite && dialog === "upload" && <MetadataForm close={() => setDialog(null)} done={(paper) => { setDialog(null); navigate(paperPath(paper.paperId)) }} />}
    {canJob("ORIGINAL_IMPORT") && dialog === "archive" && <ArchiveUpload close={() => setDialog(null)} />}
    {dialog === "vector-overview" && <Modal title="全文向量" onClose={() => setDialog(null)}>
      <div className="modal-body"><VectorOverview canSync={canJob("VECTOR_SYNC")} /></div>
    </Modal>}
    {dialog === "vector-search" && <Modal title="正文混合检索" onClose={() => setDialog(null)}><VectorSearch /></Modal>}
    {canProcess && dialog === "process" && <ProcessPapers ids={[...selected.keys()]} defaultSourceId={filter.sourceId} close={() => setDialog(null)} />}
    {canCausalExtract && dialog === "confirm-causal" && causalPartition && (
      <Modal
        title="确认发起批量因果抽取"
        description="将调用大语言模型对符合前置条件的所选论文发起因果主张抽取（默认采用人工审核后入库）。"
        onClose={() => { if (!extractingDirectly) setDialog(null) }}
        closeDisabled={extractingDirectly}
      >
        <div className="modal-body form-stack">
          <div className="info-box">
            <strong>
              已选 {selected.size} 篇 · 可立即抽取 {causalPartition.executable.length} 篇
              {causalPartition.skippedCount > 0 && ` · 自动跳过 ${causalPartition.skippedCount} 篇`}
            </strong>
            <span>仅对「未归档 + 已发布全文 + 已关联 OpenAlex + 未抽取/抽取失败」的论文发起任务。</span>
          </div>
          <div className="modal-actions">
            <Button type="button" variant="outline" disabled={extractingDirectly} onClick={() => setDialog(null)}>取消</Button>
            <Button type="button" disabled={extractingDirectly || causalPartition.executable.length === 0} onClick={launchDirectCausalExtraction}>
              <Sparkles size={14} aria-hidden="true" />
              {extractingDirectly ? "正在提交…" : `确认抽取 ${causalPartition.executable.length} 篇`}
            </Button>
          </div>
        </div>
      </Modal>
    )}
  </>
}

type DrawerTab = "metadata" | "text" | "causal" | "openalex" | "logs"

function PaperQuickDrawer({ paper, onClose }: { paper: Paper; onClose: () => void }) {
  const { can, canJob } = usePermissions()
  const canReadContent = can("CONTENT_READ")
  const canReadCausal = can("CAUSAL_READ")
  const canReadLogs = can("PAPER_READ") && can("JOB_READ")

  const [tab, setTab] = useState<DrawerTab>("metadata")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")

  const path = paperPath(paper.paperId)
  const unparsed = isUnparsedPaperTitle(paper.title, paper.paperId)

  const blocks = useQuery<Page<PaperBlock>>(
    tab === "text" && canReadContent ? path + "/blocks" + params({ page: 0, size: 15, revision: paper.revision }) : null,
  )
  const causalStatus = useQuery<PaperCausalStatusInfo>(
    tab === "causal" && canReadCausal ? "/causal/papers/status/" + encodeURIComponent(paper.paperId) : null,
  )
  const causalSummary = useQuery<CausalPaperSummary>(
    tab === "causal" && canReadCausal && paper.matchedWorkId ? "/causal/papers/" + encodeURIComponent(paper.matchedWorkId) + "/summary" : null,
  )
  const logs = useQuery<Page<PaperJobRecord>>(
    tab === "logs" && canReadLogs ? path + "/jobs" + params({ page: 0, size: 15 }) : null,
  )

  async function run(kind: JobKind) {
    setBusy(true)
    setError("")
    try {
      const job = await api<Job>("/jobs", { method: "POST", body: JSON.stringify({ kind, paperIds: [paper.paperId] }) })
      onClose()
      navigate(jobPath(job.jobId))
    } catch (reason) {
      setError(errorMessage(reason))
    } finally {
      setBusy(false)
    }
  }

  const tabs: { id: DrawerTab; label: string; icon: typeof FileText; show: boolean }[] = [
    { id: "metadata", label: "元数据", icon: FileText, show: true },
    { id: "text", label: "全文", icon: BookOpen, show: canReadContent },
    { id: "causal", label: "因果关系", icon: Network, show: canReadCausal },
    { id: "openalex", label: "OpenAlex", icon: Database, show: true },
    { id: "logs", label: "日志", icon: ClipboardList, show: canReadLogs },
  ]

  return <Drawer
    title={unparsed ? "标题待解析" : paper.title!}
    subtitle={
      <span className="inline-flex flex-wrap items-center gap-x-2 gap-y-1">
        <span>{paper.authors?.replaceAll(";", " · ") || "作者未登记"}</span>
        <span className="paper-id-chip" title={paper.paperId}>
          <span>{shortId(paper.paperId)}</span>
          <CopyButton value={paper.paperId} label="复制论文 ID" compact />
        </span>
      </span>
    }
    onClose={onClose}
    width="md"
    tabs={
      <>
        {tabs.filter((t) => t.show).map(({ id, label, icon: Icon }) => (
          <button
            key={id}
            type="button"
            role="tab"
            aria-selected={tab === id}
            onClick={() => setTab(id)}
          >
            <Icon size={13.5} aria-hidden="true" />
            {label}
          </button>
        ))}
      </>
    }
    footer={<div className="drawer-action-row">
      <Button asChild size="sm">
        <a href={path} onClick={onClose}>打开完整详情页<ExternalLink size={13} aria-hidden="true" /></a>
      </Button>
      {!paper.archived && canJob("PARSE") && paper.hasOriginal && paper.originalType === "PDF" && (
        <Button type="button" variant="outline" size="sm" disabled={busy} onClick={() => run("PARSE")}>
          <ScanText size={13.5} aria-hidden="true" />{paper.status === "PUBLISHED" || paper.latestParseId ? "重新解析" : "开始解析"}
        </Button>
      )}
      {!paper.archived && canJob("MATCH") && !paper.matchedWorkId && (
        <Button type="button" variant="outline" size="sm" disabled={busy} onClick={() => run("MATCH")}>
          <Database size={13.5} aria-hidden="true" />匹配 OpenAlex
        </Button>
      )}
    </div>}
  >
    <div className="drawer-stack">
      {error && <Notice error>{error}</Notice>}

      {tab === "metadata" && (
        <>
          <div className="drawer-chip-row">
            <Chip status={paper.status} />
            {paper.archived && <span className="role-pill">已归档</span>}
            {paper.legacy && <span className="role-pill">历史接续</span>}
          </div>
          <dl className="drawer-facts">
            <div>
              <dt>出版来源</dt>
              <dd>
                {paper.sourceName || paper.sourceId || "—"}
                {paper.sourceName && paper.sourceId && <small className="block mono muted">{paper.sourceId}</small>}
              </dd>
            </div>
            <div><dt>发表年份</dt><dd className="tabular-nums">{paper.year ?? "—"}</dd></div>
            <div>
              <dt>DOI</dt>
              <dd className="copyable-value">
                {paper.doi ? <><span className="mono">{paper.doi}</span><CopyButton value={paper.doi} label="复制 DOI" compact /></> : "—"}
              </dd>
            </div>
            <div><dt>原件格式</dt><dd className="mono">{paper.originalType || "—"} · Rev. {paper.revision}</dd></div>
            <div><dt>采集平台</dt><dd>{paper.provider || "—"}</dd></div>
            <div><dt>最近更新</dt><dd className="tabular-nums">{dateLabel(paper.updatedAt)}</dd></div>
            <div className="drawer-fact-wide">
              <dt>论文 ID</dt>
              <dd className="copyable-value">
                <code className="id-plate mono break-all">{paper.paperId}</code>
                <CopyButton value={paper.paperId} label="复制论文 ID" />
              </dd>
            </div>
          </dl>
        </>
      )}

      {tab === "text" && (
        blocks.error ? <Notice error>{blocks.error.message}</Notice> :
        blocks.loading && !blocks.data ? <Loading label="正在加载全文预览…" /> :
        !blocks.data?.total ? (
          <Empty title="暂无已发布全文">发起文件解析，解析成功后将自动发布结构化正文。</Empty>
        ) : (
          <div className="drawer-stack">
            <div className="drawer-section-title">
              <h3>全文片段预览</h3>
              <span className="muted text-xs tabular-nums">共 {blocks.data.total.toLocaleString()} 个内容块 · 展示前 {blocks.data.items.length} 块</span>
            </div>
            <div className="drawer-reader-list">
              {blocks.data.items.map((block) => (
                <div key={block.sequence} className="drawer-reader-block">
                  {block.type === "title" ? <h4>{block.text}</h4> : block.text ? <p>{block.text}</p> : <p className="muted text-xs">[图表 / 公式资源 · 第 {block.page + 1} 页]</p>}
                </div>
              ))}
            </div>
          </div>
        )
      )}

      {tab === "causal" && (
        causalStatus.error ? <Notice error>{causalStatus.error.message}</Notice> :
        causalStatus.loading && !causalStatus.data ? <Loading label="正在读取因果抽取状态…" /> : (
          <div className="drawer-stack">
            {(() => {
              const st = causalStatus.data?.status ?? paper.causalStatus ?? (paper.status === "PUBLISHED" && paper.matchedWorkId ? "NOT_EXTRACTED" : "PREREQUISITE_MISSING")
              const [label, tone] = CAUSAL_STATUS_LABELS[st] ?? [st, "neutral"]
              return <>
                <div className="drawer-chip-row">
                  <StatusBadge tone={tone} label={label} pulse={st === "EXTRACTING"} tooltip={causalStatusTooltip(st)} />
                </div>
                {st === "PREREQUISITE_MISSING" && (
                  <p className="muted text-sm m-0">需先完成全文发布并关联 OpenAlex 作品，方可发起因果抽取。</p>
                )}
                {st === "FAILED" && causalStatus.data?.causalLog && (
                  <div className="log-box is-error">{causalStatus.data.causalLog}</div>
                )}
                {(st === "EXTRACTED" || (causalSummary.data?.claimRecordCount ?? 0) > 0) && (
                  <div className="drawer-status-grid">
                    <div className="drawer-stat-tile"><span>声明记录</span><strong>{causalSummary.data?.claimRecordCount ?? causalStatus.data?.claimCount ?? 0}</strong></div>
                    <div className="drawer-stat-tile"><span>标准关系</span><strong>{causalSummary.data?.standardClaimCount ?? 0}</strong></div>
                    <div className="drawer-stat-tile"><span>涉及变量</span><strong>{causalSummary.data?.variableCount ?? 0}</strong></div>
                    <div className="drawer-stat-tile"><span>OpenAlex Work</span><strong className="mono text-xs">{paper.matchedWorkId || "—"}</strong></div>
                  </div>
                )}
                {paper.matchedWorkId && (
                  <div>
                    <Button asChild variant="outline" size="sm">
                      <a href={paperClaimsPath(paper.matchedWorkId)} onClick={onClose}>
                        <Network size={14} aria-hidden="true" />查看论文因果声明
                      </a>
                    </Button>
                  </div>
                )}
              </>
            })()}
          </div>
        )
      )}

      {tab === "openalex" && (
        <div className="drawer-stack">
          <div className="drawer-chip-row">
            <StatusBadge tone={paper.matchedWorkId ? "success" : "neutral"} label={paper.matchedWorkId ? "已关联 OpenAlex" : "尚未关联"} />
          </div>
          <dl className="drawer-facts">
            <div className="drawer-fact-wide">
              <dt>OpenAlex 作品 ID</dt>
              <dd className="copyable-value">
                {paper.matchedWorkId ? (
                  <>
                    <code className="id-plate mono">{paper.matchedWorkId}</code>
                    <CopyButton value={paper.matchedWorkId} label="复制 OpenAlex Work ID" />
                  </>
                ) : <span className="muted">未关联</span>}
              </dd>
            </div>
            <div>
              <dt>出版来源 ID</dt>
              <dd className="mono">{paper.sourceId || "—"}</dd>
            </div>
            <div>
              <dt>DOI</dt>
              <dd className="mono">{paper.doi || "—"}</dd>
            </div>
          </dl>
          {!paper.matchedWorkId && (
            <p className="muted text-sm m-0">可通过下方「匹配 OpenAlex」按 DOI 与书目信息自动关联作品元数据。</p>
          )}
        </div>
      )}

      {tab === "logs" && (
        logs.error ? <Notice error>{logs.error.message}</Notice> :
        logs.loading && !logs.data ? <Loading label="正在加载处理日志…" /> :
        !logs.data?.total ? (
          <Empty title={paper.legacy ? "没有可查阅的新版任务" : "暂无处理记录"} />
        ) : (
          <div className="table-scroll">
            <table className="data-table" data-density="compact">
              <thead>
                <tr>
                  <th scope="col">任务</th>
                  <th scope="col">状态</th>
                  <th scope="col">时间</th>
                  <th scope="col">说明</th>
                </tr>
              </thead>
              <tbody>
                {logs.data.items.map((record) => (
                  <tr key={`${record.jobId}-${record.sequence}`}>
                    <td><a className="inline-link" href={jobPath(record.jobId)} onClick={onClose}>{jobKinds[record.kind]}</a></td>
                    <td><JobChip status={record.state} /></td>
                    <td className="table-date">{dateLabel(record.createdAt)}</td>
                    <td className="mono text-xs muted">{record.message || "—"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )
      )}
    </div>
  </Drawer>
}
