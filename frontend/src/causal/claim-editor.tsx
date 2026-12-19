import { Trash2 } from "lucide-react"
import { Button } from "../components/ui/button"
import { HelpTip } from "./tooltips"
import type { EditableClaimItem, RunReviewDraft } from "./types"

const SIGN_OF_IMPACT_OPTIONS = [
  "positive",
  "negative",
  "null_effect",
  "u_shaped",
  "ambiguous",
]

const TYPE_OF_RELATIONSHIP_OPTIONS = [
  "direct effect",
  "indirect effect",
  "confounding",
  "mediation",
  "collider",
  "ancestor",
  "descendant",
  "bidirectional",
  "association",
  "other",
]

const CAUSAL_INFERENCE_METHOD_OPTIONS = [
  "RDD",
  "DID",
  "RCT",
  "IV",
  "Structural Estimation",
  "Fixed Effects Models",
  "Event Study",
  "Simulation",
  "Matching Methods",
  "Synthetic Controls",
  "VAR",
  "Theoretical/Non-Empirical",
  "Machine Learning Methods",
  "Bayesian Methods",
  "Other",
  "Do not know",
]

const LEVEL_OF_TENTATIVENESS_OPTIONS = [
  "certain",
  "tentative",
]

const STATISTICAL_SIGNIFICANCE_OPTIONS = [
  "p<0.01",
  "0.01<=p<0.05",
  "0.05<=p<0.1",
  "p>0.1",
  "NA",
]

function optionsWithCurrent(options: string[], current: string | null | undefined) {
  const val = (current ?? "").trim()
  return val && !options.includes(val) ? [val, ...options] : options
}

export function ClaimEditor({ claim, index, busy, update, remove }: {
  claim: EditableClaimItem
  index: number
  busy: boolean
  update: <K extends keyof EditableClaimItem>(field: K, value: EditableClaimItem[K]) => void
  remove: () => void
}) {
  const preview = claim.cause || claim.effect
    ? `${claim.cause || "未填原因"} → ${claim.effect || "未填结果"}`
    : "新因果主张"
  const methodDesc = (claim.evidenceMethodOtherDescription ?? "").trim()
  const hasMethodDescTip = Boolean(methodDesc) && methodDesc.toUpperCase() !== "NA"

  return (
    <article className="review-claim-card">
      <div className="review-claim-head">
        <div className="review-claim-title" title={preview}>
          <span className="review-claim-index">#{index + 1}</span>
          <span className="review-claim-preview">{preview}</span>
        </div>
        <div className="review-claim-tools">
          <label className="review-core-toggle">
            <input
              type="checkbox"
              checked={claim.isMainContribution}
              onChange={(e) => update("isMainContribution", e.target.checked)}
            />
            <span>核心发现</span>
          </label>
          <Button
            type="button"
            variant="ghost"
            size="sm"
            onClick={remove}
            className="text-danger"
            title="删除此条因果主张"
            disabled={busy}
          >
            <Trash2 size={14} aria-hidden="true" />删除
          </Button>
        </div>
      </div>

      <div className="review-grid-2">
        <label className="review-field">
          <span>原因变量 <small className="mono muted">cause</small></span>
          <input
            className="field"
            value={claim.cause}
            onChange={(e) => update("cause", e.target.value)}
            placeholder="原因变量"
          />
        </label>
        <label className="review-field">
          <span>结果变量 <small className="mono muted">effect</small></span>
          <input
            className="field"
            value={claim.effect}
            onChange={(e) => update("effect", e.target.value)}
            placeholder="结果变量"
          />
        </label>
      </div>

      <div className="review-grid-5">
        <label className="review-field">
          <span>关系类型</span>
          <select
            className="field"
            value={claim.typeOfRelationship || "other"}
            onChange={(e) => update("typeOfRelationship", e.target.value)}
          >
            {optionsWithCurrent(TYPE_OF_RELATIONSHIP_OPTIONS, claim.typeOfRelationship).map((opt) => (
              <option key={opt} value={opt}>{opt}</option>
            ))}
          </select>
        </label>
        <label className="review-field">
          <span>影响方向</span>
          <select
            className="field"
            value={claim.signOfImpact || "ambiguous"}
            onChange={(e) => update("signOfImpact", e.target.value)}
          >
            {optionsWithCurrent(SIGN_OF_IMPACT_OPTIONS, claim.signOfImpact).map((opt) => (
              <option key={opt} value={opt}>{opt}</option>
            ))}
          </select>
        </label>
        <label className="review-field">
          <span>统计显著性</span>
          <select
            className="field"
            value={claim.statisticalSignificance || "NA"}
            onChange={(e) => update("statisticalSignificance", e.target.value)}
          >
            {optionsWithCurrent(STATISTICAL_SIGNIFICANCE_OPTIONS, claim.statisticalSignificance).map((opt) => (
              <option key={opt} value={opt}>{opt}</option>
            ))}
          </select>
        </label>
        <label className="review-field">
          <span>因果推断方法</span>
          <select
            className="field"
            value={claim.causalInferenceMethod || "Do not know"}
            onChange={(e) => update("causalInferenceMethod", e.target.value)}
          >
            {optionsWithCurrent(CAUSAL_INFERENCE_METHOD_OPTIONS, claim.causalInferenceMethod).map((opt) => (
              <option key={opt} value={opt}>{opt}</option>
            ))}
          </select>
        </label>
        <label className="review-field">
          <span>语言确定性</span>
          <select
            className="field"
            value={claim.levelOfTentativeness || "certain"}
            onChange={(e) => update("levelOfTentativeness", e.target.value)}
          >
            {optionsWithCurrent(LEVEL_OF_TENTATIVENESS_OPTIONS, claim.levelOfTentativeness).map((opt) => (
              <option key={opt} value={opt}>{opt}</option>
            ))}
          </select>
        </label>
      </div>

      <div className="review-grid-2">
        <label className="review-field">
          <span>外生变异来源 <small className="mono muted">sources_of_exogenous_variation</small></span>
          <textarea
            className="field"
            rows={2}
            value={claim.sourcesOfExogenousVariation ?? ""}
            onChange={(e) => update("sourcesOfExogenousVariation", e.target.value)}
            placeholder="如政策冲击、自然实验、工具变量来源（无则留空或 NA）"
          />
        </label>
        <label className="review-field">
          <span className="review-field-label-tip">
            <span>证据方法描述 <small className="mono muted">evidence_method_other_description</small></span>
            <HelpTip
              placement="top"
              label="证据方法描述说明"
              tip={hasMethodDescTip
                ? `当前描述：${methodDesc}`
                : "当因果推断方法为 Other 或需补充识别策略细节时的原文说明；无则填 NA 或留空。"}
            />
          </span>
          <textarea
            className="field"
            rows={2}
            value={claim.evidenceMethodOtherDescription ?? ""}
            onChange={(e) => update("evidenceMethodOtherDescription", e.target.value)}
            placeholder="当推断方法为 Other 时的具体方法描述（无则 NA）"
          />
        </label>
      </div>

      <label className="review-field">
        <span>原文佐证 <small className="mono muted">evidence</small></span>
        <textarea
          className="field"
          rows={3}
          value={claim.evidence}
          onChange={(e) => update("evidence", e.target.value)}
          placeholder="原文证据句段"
        />
      </label>
    </article>
  )
 }
