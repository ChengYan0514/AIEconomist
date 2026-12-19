import { HelpCircle } from "lucide-react"
import { useId, type ReactNode } from "react"

export function HelpTip({ tip, label, placement = "top" }: { tip: string; label?: string; placement?: "top" | "bottom" }) {
  const id = useId()
  return <span className={"causal-tip-wrap" + (placement === "bottom" ? " is-bottom" : "")}>
    <button type="button" className="causal-tip-trigger" aria-label={label ?? tip} aria-describedby={id}
      onClick={(e) => e.preventDefault()}>
      <HelpCircle size={13.5} aria-hidden="true" />
    </button>
    <span id={id} role="tooltip" className="causal-tip-bubble">{tip}</span>
  </span>
}

export function TooltipText({
  tip, children, underlined = true, placement = "top",
}: {
  tip: string
  children: ReactNode
  underlined?: boolean
  placement?: "top" | "bottom"
}) {
  const id = useId()
  return <span className={"causal-tip-wrap" + (placement === "bottom" ? " is-bottom" : "")}>
    <span tabIndex={0} aria-describedby={id} className={underlined ? "causal-tip-text" : undefined}>{children}</span>
    <span id={id} role="tooltip" className="causal-tip-bubble">{tip}</span>
  </span>
}
