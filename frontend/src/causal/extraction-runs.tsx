import { ChevronDown, ChevronRight, Download } from "lucide-react"
import { Fragment } from "react"
import { paperPath, useQuery } from "../api"
import { Empty, isUnparsedPaperTitle, Pagination, StatusBadge, type TableDensity } from "../components/shared"
import { Button } from "../components/ui/button"
import { paperClaimsPath, type CausalArtifact, type CausalBatchDetail, type CausalRunView } from "./types"

const RUN_STATUS_FILTER = [
  ["", "全部"],
  ["PENDING_REVIEW", "待审核"],
  ["RUNNING", "运行中"],
  ["PUBLISHING", "发布中"],
  ["QUEUED", "排队中"],
  ["SUCCEEDED", "已完成"],
  ["FAILED", "失败"],
  ["SKIPPED", "已跳过"],
  ["CANCELLED", "已取消"],
] as const

const STAGE_LABEL: Record<CausalRunView["stage"], string> = {
  PREPARE: "块清洗准备",
  STAGE0: "Stage 0 章节筛选",
  STAGE1: "Stage 1 主张抽取",
  NORMALIZE: "字段规范化",
  MAP: "STW 向量映射",
  PUBLISH: "受控发布",
}

function RunStatusChip({ run }: { run: CausalRunView }) {
  if (run.status === "SUCCEEDED" && run.metrics.claimCount === 0) {
    return <StatusBadge tone="warning" label="已完成（未抽到关系）" />
  }
  const map: Record<CausalRunView["status"], [string, string]> = {
    QUEUED: ["排队中", "warning"],
    RUNNING: ["运行中", "processing"],
    PENDING_REVIEW: ["待审核", "warning"],
    PUBLISHING: ["发布中", "processing"],
    SUCCEEDED: ["已完成", "success"],
    SKIPPED: ["已跳过", "neutral"],
    FAILED: ["失败", "error"],
    CANCELLED: ["已取消", "neutral"],
  }
  const [label, tone] = map[run.status]
  return <StatusBadge tone={tone} label={label} pulse={run.status === "RUNNING" || run.status === "PUBLISHING"} />
}

export function ExtractionRuns({ detail, statusFilter, setStatusFilter, page, size, setPage, canExtract, onReview,
  density, expandedRun, setExpandedRun }: {
  detail: CausalBatchDetail
  statusFilter: string
  setStatusFilter: (status: string) => void
  page: number
  size: number
  setPage: (page: number) => void
  canExtract: boolean
  onReview: (runId: string) => void
  density: TableDensity
  expandedRun: string | null
  setExpandedRun: (runId: string | null) => void
}) {
  return <section className="panel">
    <div className="job-quick-pills" role="group" aria-label="按单篇运行状态筛选">
      {RUN_STATUS_FILTER.map(([value, label]) => (
        <button key={value || "ALL"} type="button" aria-pressed={statusFilter === value}
          className={"causal-chip-btn" + (statusFilter === value ? " is-selected" : "")}
          onClick={() => { setStatusFilter(value); setPage(0) }}>
          {label}
        </button>
      ))}
    </div>
    {detail.runs.length === 0 ? <Empty title="当前筛选下没有单篇运行记录" /> : <>
      <div className="table-scroll" tabIndex={0} role="region" aria-label="单篇抽取记录表">
        <table className="data-table" data-density={density}>
          <thead><tr>
            <th scope="col" className="w-9"><span className="sr-only">展开</span></th>
            <th scope="col">论文</th>
            <th scope="col">Work</th>
            <th scope="col">状态</th>
            <th scope="col">阶段</th>
            <th scope="col">因果关系 / 键冲突覆盖 / 调用</th>
            <th scope="col">原因</th>
          </tr></thead>
          <tbody>{detail.runs.map((run) => {
            const open = expandedRun === run.runId
            return <Fragment key={run.runId}>
              <tr>
                <td className="w-9">
                  <button type="button" className="causal-expand-btn" aria-expanded={open}
                    aria-label="展开产物与错误详情" onClick={() => setExpandedRun(open ? null : run.runId)}>
                    {open ? <ChevronDown size={15} /> : <ChevronRight size={15} />}
                  </button>
                </td>
                <td className="title-cell">
                  <a href={paperPath(run.paperId)} className={isUnparsedPaperTitle(run.paperTitle, run.paperId) ? "paper-title-unparsed" : undefined}>
                    {isUnparsedPaperTitle(run.paperTitle, run.paperId) ? "标题待解析" : run.paperTitle}
                  </a>
                  <small className="mono">{run.paperId}</small>
                </td>
                <td className="mono">
                  {run.workId ? <a className="inline-link" href={paperClaimsPath(run.workId)}>{run.workId}</a> : "—"}
                </td>
                <td>
                  <RunStatusChip run={run} />
                  {canExtract && run.status === "PENDING_REVIEW" && (
                    <Button type="button" size="sm" variant="outline" className="ml-2 text-xs py-0.5 px-1.5" onClick={() => onReview(run.runId)}>
                      审核入库
                    </Button>
                  )}
                </td>
                <td><span className="role-pill">{STAGE_LABEL[run.stage] ?? run.stage}</span></td>
                <td className="tabular-nums text-sm">
                  <strong>{run.metrics.claimCount}</strong> / {run.metrics.collisionCount} / {run.metrics.callsUsed}
                </td>
                <td className="text-sm text-danger">{run.errorCode || "—"}</td>
              </tr>
              {open && <tr className="causal-drawer-row">
                <td colSpan={7} className="p-0"><RunArtifactDrawer run={run} canDownload={canExtract} /></td>
              </tr>}
            </Fragment>
          })}</tbody>
        </table>
      </div>
      <Pagination page={page} size={size} total={detail.totalRuns} change={setPage} />
    </>}
  </section>
}

function RunArtifactDrawer({ run, canDownload }: { run: CausalRunView; canDownload: boolean }) {
  const artifacts = useQuery<CausalArtifact[]>(canDownload && run.hasArtifacts ? `/causal/runs/${encodeURIComponent(run.runId)}/artifacts` : null)
  return <div className="causal-evidence-drawer">
    {run.errorMessage && <div className="log-box is-error mb-2">{run.errorMessage}</div>}
    <div className="causal-artifact-bar">
      <strong>阶段产物：</strong>
      {!canDownload ? <span className="muted">需要「执行因果抽取」权限方可下载产物</span> :
        !run.hasArtifacts ? <span className="muted">尚未产生引擎产物</span> :
          artifacts.error ? <span className="text-danger">{artifacts.error.message}</span> :
            !artifacts.data ? <span className="muted">正在读取产物清单…</span> :
              artifacts.data.length === 0 ? <span className="muted">暂无可下载产物（可能已按保留期清理）</span> :
                <div className="causal-artifact-links">
                  {artifacts.data.map((a) => (
                    <a key={a.name} className="causal-artifact-pill" download
                      href={`/api/causal/runs/${encodeURIComponent(run.runId)}/artifacts/${encodeURIComponent(a.name)}`}>
                      <Download size={13} aria-hidden="true" />
                      <span className="mono">{a.name}</span>
                      <small className="muted">({formatBytes(a.sizeBytes)})</small>
                    </a>
                  ))}
                </div>}
    </div>
  </div>
}

function formatBytes(bytes: number) {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}
