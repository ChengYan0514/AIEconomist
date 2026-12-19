import { ChevronDown, ChevronRight, Info } from "lucide-react"
import { Fragment, useId, useState } from "react"
import { paperPath } from "../api"
import { useTableDensity } from "../components/shared"
import { paperClaimsPath, relationPath, variablePath, type CausalClaim, type CausalGraphEdge } from "./types"

import { SignBadge } from "./sign"
import { TooltipText } from "./tooltips"

function MethodBadge({ method, other }: { method?: string | null; other?: string | null }) {
  const label = method?.trim() || "未标注方法"
  const desc = other?.trim()
  const tipId = useId()
  return <span className="causal-method-cell">
    <span className="role-pill">{label}</span>
    {desc && <span className="causal-tip-wrap">
      <button type="button" className="causal-tip-trigger is-info" aria-label={`方法描述：${desc}`} aria-describedby={tipId}>
        <Info size={14} aria-hidden="true" />
      </button>
      <span id={tipId} role="tooltip" className="causal-tip-bubble">
        <strong>方法描述：</strong>{desc}
      </span>
    </span>}
  </span>
}

export function EdgeTable({
  edges, emptyText = "暂无因果关系记录", signHeader = "主导方向",
}: {
  edges: CausalGraphEdge[]
  emptyText?: string
  signHeader?: string
}) {
  const [density] = useTableDensity()
  if (!edges.length) return <p className="muted p-5 m-0">{emptyText}</p>
  return <div className="table-scroll" tabIndex={0} role="region" aria-label="因果关系列表">
    <table className="data-table" data-density={density}>
      <thead><tr>
        <th scope="col">关系</th>
        <th scope="col"><TooltipText tip="聚合关系数量" placement="bottom">记录数</TooltipText></th>
        <th scope="col"><TooltipText tip="该关系被多少篇论文验证" placement="bottom">论文数</TooltipText></th>
        <th scope="col"><TooltipText tip="该关系被多少种方法验证" placement="bottom">方法数</TooltipText></th>
        <th scope="col">{signHeader}</th>
        <th scope="col">详情</th>
      </tr></thead>
      <tbody>{edges.map((edge) => <tr key={`${edge.claimId}-${edge.source}-${edge.target}`}>
        <td className="title-cell">
          <a href={variablePath(edge.source)}>{edge.source}</a>
          <span className="muted mx-1.5" aria-hidden="true">→</span>
          <a href={variablePath(edge.target)}>{edge.target}</a>
        </td>
        <td className="tabular-nums font-medium">{edge.recordCount.toLocaleString()}</td>
        <td className="tabular-nums">{edge.paperCount.toLocaleString()}</td>
        <td className="tabular-nums">{edge.diversity}</td>
        <td><SignBadge value={edge.dominantSignCategory} /></td>
        <td><a className="inline-link" href={relationPath(edge.source, edge.target)}>查看</a></td>
      </tr>)}</tbody>
    </table>
  </div>
}

export function EvidenceTable({ claims, showRelation = false }: { claims: CausalClaim[]; showRelation?: boolean }) {
  const [expanded, setExpanded] = useState<Set<number>>(new Set())
  const [density] = useTableDensity()
  if (!claims.length) return <p className="muted p-5 m-0">暂无证据记录。</p>

  function toggle(id: number) {
    setExpanded((prev) => {
      const next = new Set(prev)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
  }

  return <div className="table-scroll" tabIndex={0} role="region" aria-label="证据记录表">
    <table className="data-table causal-evidence-table" data-density={density}>
      <thead><tr>
        <th scope="col" className="w-9"><span className="sr-only">展开</span></th>
        <th scope="col">{showRelation ? "标准关系" : "论文"}</th>
        <th scope="col">方向</th>
        <th scope="col">方法</th>
        <th scope="col">显著性</th>
        <th scope="col">{showRelation ? "原始主张" : "领域"}</th>
      </tr></thead>
      <tbody>{claims.map((claim) => {
        const isOpen = expanded.has(claim.recordId)
        const isAux = showRelation && claim.isMainContribution === false
        return <Fragment key={claim.recordId}>
          <tr className={isAux ? "causal-row-auxiliary" : "causal-row-main"}>
            <td className="w-9">
              <button type="button" className="causal-expand-btn" aria-expanded={isOpen}
                aria-label={isOpen ? "收起原文证据" : "展开原文证据"} onClick={() => toggle(claim.recordId)}>
                {isOpen ? <ChevronDown size={15} /> : <ChevronRight size={15} />}
              </button>
            </td>
            <td className="title-cell">
              {showRelation ? <>
                <a className="font-medium inline-link" href={relationPath(claim.causeStandard, claim.effectStandard)}>
                  {claim.causeStandard} → {claim.effectStandard}
                </a>
                {claim.isMainContribution && <span className="nav-badge ml-2">核心发现</span>}
              </> : <>
                <a className="font-medium inline-link" href={paperClaimsPath(claim.workId)}>
                  {claim.title || claim.workId}
                </a>
                <small className="block muted">
                  {[claim.sourceName || claim.sourceId, claim.publicationYear].filter(Boolean).join(" · ") || claim.workId}
                  {claim.paperId && <> · <a className="inline-link" href={paperPath(claim.paperId)}>本地论文</a></>}
                </small>
              </>}
            </td>
            <td><SignBadge value={claim.signCategory} /></td>
            <td><MethodBadge method={claim.causalInferenceMethod} other={claim.evidenceMethodOtherDescription} /></td>
            <td className="text-sm">{claim.statisticalSignificance || "—"}</td>
            <td className="text-sm">
              {showRelation ? <span className="causal-claim-snippet">{claim.claim}</span> : (claim.subfieldName || "未标注")}
            </td>
          </tr>
          {isOpen && <tr className="causal-drawer-row">
            <td colSpan={6} className="p-0">
              <div className="causal-evidence-drawer">
                <div className="causal-evidence-quote">
                  <strong>原文证据</strong>
                  <p>{claim.evidence || "暂无证据文本"}</p>
                </div>
                <dl className="causal-evidence-meta">
                  <div><dt>原始主张</dt><dd>{claim.claim || "—"}</dd></div>
                  <div><dt>原始变量</dt><dd>{claim.cause} → {claim.effect}</dd></div>
                  <div><dt>映射相似度</dt><dd className="mono">{scoreLabel(claim.causeScore)} / {scoreLabel(claim.effectScore)}</dd></div>
                  {claim.sourcesOfExogenousVariation && <div><dt>外生变异来源</dt><dd>{claim.sourcesOfExogenousVariation}</dd></div>}
                  {claim.levelOfTentativeness && <div><dt>结论确定性</dt><dd>{claim.levelOfTentativeness}</dd></div>}
                </dl>
              </div>
            </td>
          </tr>}
        </Fragment>
      })}</tbody>
    </table>
  </div>
}

function scoreLabel(score: number | null) {
  return score === null || score === undefined ? "—" : score.toFixed(3)
}
