import { Network } from "lucide-react"
import { dateLabel, jobPath, paperPath, params, useQuery } from "../api"
import { paperClaimsPath, type CausalPaperSummary, type PaperCausalStatusInfo } from "../causal/types"
import { Chip, CopyButton, Empty, JobChip, jobKinds, Loading, Notice, StatusBadge } from "../components/shared"
import { Button } from "../components/ui/button"
import type { Page, Paper, PaperBlock, PaperJobRecord } from "../types"
import { CAUSAL_STATUS_LABELS, causalStatusTooltip, paperCausalStatus } from "./causal-status"

export function DrawerMetadata({ paper }: { paper: Paper }) {
  return <>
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
}

export function DrawerText({ paper }: { paper: Paper }) {
  const blocks = useQuery<Page<PaperBlock>>(
    paperPath(paper.paperId) + "/blocks" + params({ page: 0, size: 15, revision: paper.revision }),
  )

  return blocks.error ? <Notice error>{blocks.error.message}</Notice> :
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
}

export function DrawerCausal({ paper, onClose }: { paper: Paper; onClose: () => void }) {
  const causalStatus = useQuery<PaperCausalStatusInfo>(
    "/causal/papers/status/" + encodeURIComponent(paper.paperId),
  )
  const causalSummary = useQuery<CausalPaperSummary>(
    paper.matchedWorkId ? "/causal/papers/" + encodeURIComponent(paper.matchedWorkId) + "/summary" : null,
  )

  const st = causalStatus.data?.status ?? paperCausalStatus(paper)
  const [label, tone] = CAUSAL_STATUS_LABELS[st] ?? [st, "neutral"]

  return causalStatus.error ? <Notice error>{causalStatus.error.message}</Notice> :
  causalStatus.loading && !causalStatus.data ? <Loading label="正在读取因果抽取状态…" /> : (
    <div className="drawer-stack">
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
      </div>
    )

}

export function DrawerOpenAlex({ paper }: { paper: Paper }) {
  return <div className="drawer-stack">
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
}

export function DrawerLogs({ paper, onClose }: { paper: Paper; onClose: () => void }) {
  const logs = useQuery<Page<PaperJobRecord>>(
    paperPath(paper.paperId) + "/jobs" + params({ page: 0, size: 15 }),
  )

  return logs.error ? <Notice error>{logs.error.message}</Notice> :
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
}
