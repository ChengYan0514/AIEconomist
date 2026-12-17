import {
  AlertCircle, Check, ChevronLeft, ChevronRight, Copy, FolderOpen, LoaderCircle, SearchX, ShieldAlert, X,
} from "lucide-react"
import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from "react"
import { params, useQuery } from "../api"
import type { Job, JobItemState, JobKind, JobState, PaperStatus, Source } from "../types"
import { Button } from "./ui/button"

export type StatusTone = "success" | "processing" | "warning" | "error" | "neutral"

const legacyToneMap: Record<string, StatusTone> = {
  green: "success",
  blue: "processing",
  amber: "warning",
  red: "error",
  neutral: "neutral",
  success: "success",
  processing: "processing",
  warning: "warning",
  error: "error",
}

export const paperLabels: Record<PaperStatus, [string, string]> = {
  PUBLISHED: ["已发布全文", "green"],
  READY: ["历史待发布", "amber"],
  UNPROCESSED: ["待解析", "neutral"],
  FAILED: ["处理失败", "red"],
  UNSUPPORTED: ["格式暂不支持解析", "neutral"],
}

export const jobLabels: Record<JobState | JobItemState, [string, string]> = {
  READY: ["待确认", "amber"],
  QUEUED: ["排队中", "warning"],
  RUNNING: ["处理中", "blue"],
  SUCCEEDED: ["已完成", "green"],
  SKIPPED: ["已跳过", "neutral"],
  FAILED: ["失败", "red"],
  PARTIAL: ["部分完成", "amber"],
}

export const jobKinds: Record<JobKind, string> = {
  VECTORIZE: "全文向量化", VECTOR_SYNC: "向量存量对账",
  ORIGINAL_IMPORT: "原始文件导入",
  PARSE: "文件解析",
  PUBLISH: "全文导入（历史）",
  MATCH: "OpenAlex 匹配",
  METADATA: "OpenAlex 元数据导入",
}

export function StatusBadge({
  tone,
  label,
  pulse,
  tooltip,
  icon,
}: {
  tone: StatusTone | string
  label: string
  pulse?: boolean
  tooltip?: string
  icon?: ReactNode
}) {
  const tipId = useId()
  const resolvedTone = legacyToneMap[tone] ?? "neutral"
  const badge = (
    <span className={"status-chip status-" + resolvedTone} aria-describedby={tooltip ? tipId : undefined}>
      {icon ?? <span className={"status-dot" + (pulse ? " is-pulse" : "")} aria-hidden="true" />}
      {label}
    </span>
  )
  if (!tooltip) return badge
  return (
    <span className="causal-tip-wrap" tabIndex={0}>
      {badge}
      <span id={tipId} role="tooltip" className="causal-tip-bubble">{tooltip}</span>
    </span>
  )
}

export function Chip({ status, tooltip }: { status: PaperStatus | JobState; tooltip?: string }) {
  const [label, color] = (status in paperLabels ? paperLabels[status as PaperStatus] : jobLabels[status as JobState]) ?? ["待处理", "neutral"]
  const defaultTip = tooltip ?? (status === "FAILED" ? "处理过程出现异常，请点击查看处理记录定位原因" : undefined)
  return <StatusBadge tone={color} label={label} pulse={status === "RUNNING"} tooltip={defaultTip} />
}

export function JobChip({ status, tooltip }: { status: JobState | JobItemState; tooltip?: string }) {
  const [label, color] = jobLabels[status]
  return <StatusBadge tone={color} label={label} pulse={status === "RUNNING"} tooltip={tooltip} />
}

export function JobProgress({ job }: { job: Job }) {
  const complete = job.succeeded + job.skipped + job.failed
  return <div className="job-progress">
    <progress aria-label="处理进度" max={Math.max(job.total, 1)} value={complete} /><small>{complete} / {job.total}</small>
  </div>
}

export function Loading({ label = "正在加载…" }: { label?: string }) {
  return <div className="empty-state" role="status"><LoaderCircle size={18} className="animate-spin loading-spinner" /><p>{label}</p></div>
}

export function TableSkeleton({ rows = 6, label = "正在加载…" }: { rows?: number; label?: string }) {
  return <div className="skeleton-table" role="status" aria-label={label}>
    <span className="sr-only">{label}</span>
    {Array.from({ length: rows }).map((_, i) => (
      <div className="skeleton-row" key={i} aria-hidden="true">
        <div className="grid gap-1.5">
          <span className="skeleton-block" style={{ height: 14, width: `${72 + (i % 3) * 8}%` }} />
          <span className="skeleton-block" style={{ height: 11, width: `${38 + (i % 4) * 7}%` }} />
        </div>
        <span className="skeleton-block" style={{ height: 13, width: "70%" }} />
        <span className="skeleton-block" style={{ height: 13, width: "55%" }} />
        <span className="skeleton-block" style={{ height: 22, width: 76, borderRadius: 999 }} />
        <span className="skeleton-block" style={{ height: 22, width: 68, borderRadius: 999 }} />
      </div>
    ))}
  </div>
}

export function Notice({ error, children }: { error?: boolean; children: ReactNode }) {
  return <div className={"notice " + (error ? "notice-error" : "")} role={error ? "alert" : "status"}><AlertCircle size={15} aria-hidden="true" /><div>{children}</div></div>
}

export type EmptyVariant = "empty" | "search" | "permission" | "error"

export function Empty({ title, variant = "empty", children }: { title: string; variant?: EmptyVariant; children?: ReactNode }) {
  const Icon = variant === "search" ? SearchX : variant === "permission" ? ShieldAlert : variant === "error" ? AlertCircle : FolderOpen
  return <div className={"empty-state" + (variant !== "empty" ? ` is-${variant}` : "")}>
    <span className="empty-icon"><Icon size={19} strokeWidth={1.6} aria-hidden="true" /></span>
    <strong>{title}</strong>
    {children && <p>{children}</p>}
  </div>
}
export const EmptyState = Empty

export type TableDensity = "compact" | "default" | "comfortable"
const DENSITY_KEY = "aie.table.density"
const DENSITY_EVENT = "aie:densitychange"

function readTableDensity(): TableDensity {
  try {
    const raw = window.localStorage.getItem(DENSITY_KEY)
    if (raw === "compact" || raw === "default" || raw === "comfortable") return raw
  } catch {}
  return "default"
}

export function useTableDensity(): [TableDensity, (next: TableDensity) => void] {
  const [density, setDensityState] = useState<TableDensity>(readTableDensity)

  useEffect(() => {
    function sync() { setDensityState(readTableDensity()) }
    window.addEventListener(DENSITY_EVENT, sync)
    window.addEventListener("storage", sync)
    return () => {
      window.removeEventListener(DENSITY_EVENT, sync)
      window.removeEventListener("storage", sync)
    }
  }, [])

  const setDensity = useCallback((next: TableDensity) => {
    setDensityState(next)
    try { window.localStorage.setItem(DENSITY_KEY, next) } catch {}
    window.dispatchEvent(new CustomEvent(DENSITY_EVENT, { detail: next }))
  }, [])

  return [density, setDensity]
}

const DENSITY_OPTIONS: { value: TableDensity; label: string }[] = [
  { value: "compact", label: "紧凑" },
  { value: "default", label: "默认" },
  { value: "comfortable", label: "舒适" },
]

export function TableDensityControl({ value, onChange }: { value: TableDensity; onChange: (next: TableDensity) => void }) {
  return <div className="density-control" role="group" aria-label="表格密度">
    {DENSITY_OPTIONS.map((opt) => (
      <button key={opt.value} type="button" aria-pressed={value === opt.value} onClick={() => onChange(opt.value)}>
        {opt.label}
      </button>
    ))}
  </div>
}

export function isUnparsedPaperTitle(title: string | null | undefined, paperId: string): boolean {
  const trimmed = title?.trim()
  if (!trimmed) return true
  if (trimmed === paperId) return true
  if (/^[0-9a-f]{32,64}$/i.test(trimmed)) return true
  return false
}

export function shortId(id: string, head = 8, tail = 6): string {
  return id.length > head + tail + 3 ? `${id.slice(0, head)}…${id.slice(-tail)}` : id
}

export function CopyButton({ value, label, compact }: { value: string; label: string; compact?: boolean }) {
  const [copied, setCopied] = useState(false)
  async function copy(event: React.MouseEvent) {
    event.stopPropagation()
    try {
      await navigator.clipboard.writeText(value)
      setCopied(true)
      window.setTimeout(() => setCopied(false), 1600)
    } catch {}
  }
  return <button
    type="button"
    className={compact ? "paper-id-copy" : "copy-icon-btn"}
    aria-label={label}
    title={copied ? "已复制" : label}
    onClick={copy}
  >
    {copied ? <Check size={compact ? 11 : 13} aria-hidden="true" /> : <Copy size={compact ? 11 : 13} aria-hidden="true" />}
  </button>
}

export function Pagination({ page, size, total, change }: { page: number; size: number; total: number; change: (next: number) => void }) {
  const pages = Math.max(1, Math.ceil(total / size))
  return <div className="pagination">
    <span className="pagination-summary">共 <strong>{total.toLocaleString()}</strong> 条{total > 0 && <> · 第 {page + 1} / {pages} 页</>}</span>
    <div className="pagination-controls">
      <Button type="button" variant="outline" size="icon" disabled={page === 0} onClick={() => change(page - 1)} aria-label="上一页"><ChevronLeft size={16} /></Button>
      <Button type="button" variant="outline" size="icon" disabled={page + 1 >= pages} onClick={() => change(page + 1)} aria-label="下一页"><ChevronRight size={16} /></Button>
    </div>
  </div>
}

export function Modal({ title, description, children, onClose, closeDisabled }: {
  title: string; description?: string; children: ReactNode; onClose: () => void; closeDisabled?: boolean
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const id = useId()
  useEffect(() => { ref.current?.showModal() }, [])
  return <dialog ref={ref} className="modal" aria-labelledby={id} onCancel={(event) => { event.preventDefault(); if (!closeDisabled) onClose() }}>
    <div className="modal-heading">
      <div><h2 id={id}>{title}</h2>{description && <p>{description}</p>}</div>
      <Button type="button" variant="ghost" size="icon" onClick={onClose} aria-label="关闭" disabled={closeDisabled}><X size={18} /></Button>
    </div>
    {children}
  </dialog>
}

export function SourceField({ value, change, required, placeholder = "搜索期刊或输入来源 ID" }:
  { value: string; change: (value: string) => void; required?: boolean; placeholder?: string }) {
  const id = useId()
  const [search, setSearch] = useState(value)
  useEffect(() => {
    const timer = window.setTimeout(() => setSearch(value), 250)
    return () => window.clearTimeout(timer)
  }, [value])
  const options = useQuery<Source[]>(search.length >= 2 ? "/sources" + params({ q: search }) : null)
  return <>
    <input className="field" list={id} value={value} placeholder={placeholder} required={required}
      onChange={(event) => change(event.target.value)} autoComplete="off" />
    <datalist id={id}>{options.data?.map((source) => <option key={source.sourceId} value={source.sourceId}>{source.name}</option>)}</datalist>
  </>
}
