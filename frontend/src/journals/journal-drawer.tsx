import { Archive, Database, ExternalLink, Sparkles, Workflow } from "lucide-react"
import { useState } from "react"
import { dateLabel, params, useQuery } from "../api"
import { extractionEntryHref } from "../causal/types"
import { Drawer } from "../components/drawer"
import { Loading, Notice } from "../components/shared"
import { Button } from "../components/ui/button"
import { ProcessPapers } from "../papers/forms"
import { usePermissions } from "../permissions"
import type {
  JournalDetail, JournalDirectory, JournalFilterMode, JournalSort, JournalSummary, JournalYearStats,
} from "../types"

import { CausalPipelineBar, PipelineBar, pct } from "./pipeline-bars"
import { YearHistogram } from "./year-histogram"
import { yearLabel } from "./journal-card"

export function JournalDrawer({ sourceId, onClose }: { sourceId: string; onClose: () => void }) {
  const { can, canJob, canProcess } = usePermissions()
  const [processing, setProcessing] = useState(false)
  const result = useQuery<JournalDetail>("/journals/" + encodeURIComponent(sourceId))
  const detail = result.data
  const journal = detail?.journal
  const prereqMissing = journal
    ? Math.max(0, journal.totalPapers - journal.causalExtractedCount - journal.causalNoCausalCount
      - journal.causalPendingReviewCount - journal.causalExtractingCount - journal.causalFailedCount
      - journal.causalNotExtractedCount)
    : 0
  const causalDone = journal ? journal.causalExtractedCount + journal.causalNoCausalCount : 0

  return <>
    <Drawer
      title={journal?.name ?? sourceId}
      subtitle={<span className="mono">{sourceId}{journal && <> · {yearLabel(journal.yearMin, journal.yearMax)} · 共 {journal.totalPapers.toLocaleString()} 篇</>}</span>}
      width="lg"
      onClose={onClose}
      footer={journal && <div className="drawer-action-row">
        <Button asChild size="sm"><a href={"/papers" + params({ sourceId: journal.sourceId })} onClick={onClose}>
          查看全部 {journal.totalPapers.toLocaleString()} 篇论文<ExternalLink size={13} aria-hidden="true" />
        </a></Button>
        {canProcess && <Button type="button" variant="outline" size="sm" onClick={() => setProcessing(true)}>
          <Workflow size={14} aria-hidden="true" />按期刊批量处理
        </Button>}
        {canJob("METADATA") && <Button asChild variant="outline" size="sm">
          <a href={"/openalex" + params({ sourceId: journal.sourceId })} onClick={onClose}>
            <Database size={14} aria-hidden="true" />同步 OpenAlex
          </a>
        </Button>}
        {can("CAUSAL_EXTRACT") && <Button asChild variant="outline" size="sm">
          <a href={extractionEntryHref({ mode: "SOURCE_IDS", sourceId: journal.sourceId })} onClick={onClose}>
            <Sparkles size={14} aria-hidden="true" />发起因果抽取
          </a>
        </Button>}
      </div>}
    >
      {result.error ? <Notice error>{result.error.message}</Notice> :
        !detail || !journal ? <Loading label="正在读取期刊年度分布与快照状态…" /> : <div className="drawer-stack">
          <section>
            <div className="drawer-section-title">
              <h3>全文流水线分布</h3>
              <span className="muted text-xs">已发布 {pct(journal.publishedCount, journal.totalPapers)}% · 点击任一阶段筛查</span>
            </div>
            <PipelineBar journal={journal} />
            <div className="drawer-status-grid is-three">
              <a className="drawer-stat-tile" data-tone="green" href={"/papers" + params({ sourceId: journal.sourceId, status: "PUBLISHED" })} onClick={onClose}>
                <span>已发布全文</span><strong>{journal.publishedCount.toLocaleString()}</strong>
              </a>
              <a className="drawer-stat-tile" data-tone="neutral" href={"/papers" + params({ sourceId: journal.sourceId, status: "UNPROCESSED" })} onClick={onClose}>
                <span>待解析</span><strong>{journal.unprocessedCount.toLocaleString()}</strong>
              </a>
              <a className="drawer-stat-tile" data-tone="red" href={"/papers" + params({ sourceId: journal.sourceId, status: "FAILED" })} onClick={onClose}>
                <span>处理失败</span><strong>{journal.failedCount.toLocaleString()}</strong>
              </a>
            </div>
            {journal.unsupportedCount > 0 && (
              <div className="drawer-sub-links">
                <a href={"/papers" + params({ sourceId: journal.sourceId, status: "UNSUPPORTED" })} onClick={onClose}>
                  格式暂不支持 {journal.unsupportedCount.toLocaleString()}
                </a>
              </div>
            )}
          </section>

          <section>
            <div className="drawer-section-title">
              <h3>因果知识抽取概况</h3>
              <span className="muted text-xs">
                完成 {pct(causalDone, journal.totalPapers)}% · 共 {journal.causalClaimCount.toLocaleString()} 条主张
              </span>
            </div>
            <CausalPipelineBar journal={journal} />
            <div className="drawer-status-grid is-four">
              <a className="drawer-stat-tile" data-tone="green" href={"/papers" + params({ sourceId: journal.sourceId, causalStatus: "EXTRACTED" })} onClick={onClose}>
                <span>已抽取(有因果)</span><strong>{journal.causalExtractedCount.toLocaleString()}</strong>
              </a>
              <a className="drawer-stat-tile" data-tone="neutral" href={"/papers" + params({ sourceId: journal.sourceId, causalStatus: "NOT_EXTRACTED" })} onClick={onClose}>
                <span>未抽取(可抽取)</span><strong>{journal.causalNotExtractedCount.toLocaleString()}</strong>
              </a>
              <a className="drawer-stat-tile" data-tone="amber" href={"/papers" + params({ sourceId: journal.sourceId, causalStatus: journal.causalPendingReviewCount > 0 ? "PENDING_REVIEW" : "EXTRACTING" })} onClick={onClose}>
                <span>{journal.causalPendingReviewCount > 0 ? "待审核" : "抽取中"}</span>
                <strong>{(journal.causalPendingReviewCount > 0 ? journal.causalPendingReviewCount : journal.causalExtractingCount).toLocaleString()}</strong>
              </a>
              <a className="drawer-stat-tile" data-tone="red" href={"/papers" + params({ sourceId: journal.sourceId, causalStatus: "FAILED" })} onClick={onClose}>
                <span>抽取失败</span><strong>{journal.causalFailedCount.toLocaleString()}</strong>
              </a>
            </div>
            <div className="drawer-sub-links">
              <a href={"/papers" + params({ sourceId: journal.sourceId, causalStatus: "EXTRACTED_NO_CAUSAL" })} onClick={onClose}>
                无因果 {journal.causalNoCausalCount.toLocaleString()}
              </a>
              {journal.causalPendingReviewCount > 0 && journal.causalExtractingCount > 0 && (
                <a href={"/papers" + params({ sourceId: journal.sourceId, causalStatus: "EXTRACTING" })} onClick={onClose}>
                  抽取中 {journal.causalExtractingCount.toLocaleString()}
                </a>
              )}
              <a href={"/papers" + params({ sourceId: journal.sourceId, causalStatus: "PREREQUISITE_MISSING" })} onClick={onClose}>
                前置未完成 {prereqMissing.toLocaleString()}
              </a>
            </div>
          </section>

          <section>
            <div className="drawer-section-title">
              <h3>年度文献分布</h3>
              <span className="muted text-xs">悬停查看明细 · 点击年份柱筛查当年论文</span>
            </div>
            <YearHistogram sourceId={journal.sourceId} years={detail.years} onSelectYear={onClose} />
          </section>

          <section>
            <div className="drawer-section-title"><h3>书目关联与典藏摘要</h3></div>
            <dl className="drawer-facts">
              <div>
                <dt>OpenAlex 已关联</dt>
                <dd className="tabular-nums">
                  {journal.matchedCount.toLocaleString()} / {journal.totalPapers.toLocaleString()} 篇（{pct(journal.matchedCount, journal.totalPapers)}%）
                  <div className="mini-meter mt-1.5" aria-hidden="true">
                    <span className="mini-meter-fill is-blue" style={{ width: pct(journal.matchedCount, journal.totalPapers) + "%" }} />
                  </div>
                </dd>
              </div>
              <div>
                <dt>本地已导入 OpenAlex 作品</dt>
                <dd className="tabular-nums">
                  {detail.importedWorksCount.toLocaleString()} 条
                  {detail.importedWorksCount === 0 && <small className="block muted">尚未同步该期刊元数据快照</small>}
                </dd>
              </div>
              <div>
                <dt>已归档论文</dt>
                <dd className="tabular-nums">
                  {journal.archivedPapers > 0 ? (
                    <a className="inline-link" href={"/papers" + params({ sourceId: journal.sourceId, archived: true })} onClick={onClose}>
                      <Archive size={13} aria-hidden="true" />{journal.archivedPapers.toLocaleString()} 篇（查看归档）
                    </a>
                  ) : "0 篇"}
                </dd>
              </div>
              <div>
                <dt>最近数据更新</dt>
                <dd className="tabular-nums">{dateLabel(journal.latestUpdatedAt)}</dd>
              </div>
            </dl>
          </section>
        </div>}
    </Drawer>
    {processing && journal && <ProcessPapers ids={[]} defaultSourceId={journal.sourceId} close={() => setProcessing(false)} />}
  </>
}
