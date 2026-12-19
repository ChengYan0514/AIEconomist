import { useState } from "react"
import { jobPath, params, useQuery } from "../api"
import { Empty, JobChip, Loading, Notice, Pagination, jobKinds, useTableDensity } from "../components/shared"
import { Button } from "../components/ui/button"
import type { Job, JobKind, Page, Paper, PaperBlock, PaperJobRecord } from "../types"

export function PaperHistory({ path, legacy }: { path: string; legacy: boolean }) {
  const [page, setPage] = useState(0)
  const [density] = useTableDensity()
  const size = 20
  const query = path + "/jobs" + params({ page, size })
  const result = useQuery<Page<PaperJobRecord>>(query)
  if (result.error) return <div className="p-5">
    <Notice error>{result.error.message}</Notice>
    <Button className="mt-3" variant="outline" onClick={result.reload}>重新加载</Button>
  </div>
  if (!result.data || result.dataPath !== query) return <Loading label="正在加载处理记录…" />
  if (!result.data.total) return <Empty title={legacy ? "没有可查阅的新版任务" : "暂无处理记录"} />

  return <>
    <div className="table-scroll" tabIndex={0} role="region" aria-label="论文处理记录">
      <table className="data-table" data-density={density}><thead><tr>
        <th scope="col">任务</th><th scope="col">提交时间</th><th scope="col">状态</th><th scope="col">结果</th>
      </tr></thead>
        <tbody>{result.data.items.map((record) => <tr key={`${record.jobId}-${record.sequence}`}>
          <td className="title-cell"><a href={jobPath(record.jobId)}>{jobKinds[record.kind]}</a></td>
          <td className="table-date"><time dateTime={record.createdAt}>{new Date(record.createdAt).toLocaleString("zh-CN", { hour12: false })}</time></td>
          <td><JobChip status={record.state} /></td>
          <td className="result-cell">{record.message || "—"}</td>
        </tr>)}</tbody>
      </table>
    </div>
    <Pagination page={page} size={size} total={result.data.total} change={setPage} />
  </>
}
