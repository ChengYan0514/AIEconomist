import { useState } from "react"
import { dateLabel, useQuery } from "../api"
import { Empty, Loading, Notice, Pagination, StatusBadge, TableDensityControl, useTableDensity } from "../components/shared"
import type { Page } from "../types"
import { extractionBatchPath, type CausalBatchView } from "./types"

const BATCH_STATUS: Record<CausalBatchView["status"], [string, string]> = {
  QUEUED: ["排队中", "neutral"],
  RUNNING: ["执行中", "blue"],
  PENDING_REVIEW: ["待审核", "amber"],
  SUCCEEDED: ["已完成", "green"],
  PARTIAL: ["部分成功", "amber"],
  FAILED: ["失败", "red"],
  CANCELLED: ["已取消", "neutral"],
}

export function BatchStatusChip({ status, zeroClaimPapers = 0, total = 0 }: {
  status: CausalBatchView["status"]
  zeroClaimPapers?: number
  total?: number
}) {
  if (status === "SUCCEEDED" && zeroClaimPapers > 0) {
    const label = total > 0 && zeroClaimPapers === total ? "已完成（未抽到关系）" : "已完成（部分论文未抽到关系）"
    return <StatusBadge tone="warning" label={label} />
  }
  const [label, tone] = BATCH_STATUS[status] ?? [status, "neutral"]
  return <StatusBadge tone={tone} label={label} pulse={status === "RUNNING"} />
}

export function useExtractionList() {
  const [page, setPage] = useState(0)
  const [density, setDensity] = useTableDensity()
  const size = 20

  const batches = useQuery<Page<CausalBatchView>>(`/causal/extractions?page=${page}&size=${size}`)

  return { result: batches, density, setDensity, page, size, setPage }
}

export function ExtractionList({ batches }: { batches: ReturnType<typeof useExtractionList> }) {
  const { result, density, setDensity, page, size, setPage } = batches

  return <section className="panel">
    <div className="panel-bar">
      <strong>因果抽取任务列表</strong>
      <div className="panel-bar-tools">
        {result.data && <span className="muted text-sm tabular-nums">共 {result.data.total.toLocaleString()} 个任务</span>}
        <TableDensityControl value={density} onChange={setDensity} />
      </div>
    </div>
    {result.error ? <div className="p-5"><Notice error>{result.error.message}</Notice></div> :
      !result.data ? <Loading label="正在加载任务列表…" /> :
        result.data.items.length === 0 ? <Empty title="暂无因果抽取任务">可在上方创建新任务，或从论文详情、论文库勾选栏与期刊目录发起。</Empty> : <>
          <div className="table-scroll" tabIndex={0} role="region" aria-label="因果抽取任务列表">
            <table className="data-table" data-density={density}>
              <thead><tr>
                <th scope="col">任务</th>
                <th scope="col">状态</th>
                <th scope="col">入库模式</th>
                <th scope="col">结果</th>
                <th scope="col">模型调用</th>
                <th scope="col">创建时间</th>
              </tr></thead>
              <tbody>{result.data.items.map((batch) => <tr key={batch.batchId}>
                <td className="mono"><a className="inline-link" href={extractionBatchPath(batch.batchId)}>{batch.batchId.slice(0, 8)}…</a></td>
                <td><BatchStatusChip status={batch.status} zeroClaimPapers={batch.zeroClaimPapers} total={batch.total} /></td>
                <td><span className="role-pill">{batch.ingestionMode === "RAW" ? "原始变量（默认）" : "标准变量"}</span></td>
                <td className="tabular-nums text-sm">
                  <div>
                    处理完成 {batch.succeeded} 篇
                    {(batch.pendingReview ?? 0) > 0 && <> / 待审核 {batch.pendingReview} 篇</>}
                    {" / "}失败 {batch.failed} 篇 / 跳过 {batch.skipped} 篇 / 总计 {batch.total} 篇
                  </div>
                  <div className="muted">因果关系 <strong>{batch.totalClaims}</strong> 条；未抽到关系 {batch.zeroClaimPapers} 篇</div>
                </td>
                <td className="tabular-nums">{batch.callsUsed.toLocaleString()}</td>
                <td className="table-date">{dateLabel(batch.createdAt)}</td>
              </tr>)}</tbody>
            </table>
          </div>
          <Pagination page={page} size={size} total={result.data.total} change={setPage} />
        </>}
  </section>
}
