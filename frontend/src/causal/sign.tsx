import { StatusBadge } from "../components/shared"
import { type ResolvedTheme } from "../components/theme"
import { type SignCategory } from "./types"

export const SIGN_META: Record<SignCategory, { label: string; legend: string; lightColor: string; darkColor: string; tone: string }> = {
  positive: { label: "正向", legend: "正向因果效应", lightColor: "#2B7A57", darkColor: "#4ADE80", tone: "success" },
  negative: { label: "负向", legend: "负向因果效应", lightColor: "#B91C1C", darkColor: "#F87171", tone: "error" },
  null: { label: "无显著影响", legend: "无显著效应", lightColor: "#64748B", darkColor: "#94A3B8", tone: "neutral" },
  mixed: { label: "混合/不确定", legend: "混合因果符号", lightColor: "#B45309", darkColor: "#FBBF24", tone: "warning" },
}

export function signColor(category?: string | null, theme: ResolvedTheme = "light") {
  const entry = SIGN_META[(category as SignCategory) ?? "mixed"] ?? SIGN_META.mixed
  return theme === "dark" ? entry.darkColor : entry.lightColor
}

export function SignBadge({ value }: { value?: string | null }) {
  const info = SIGN_META[(value as SignCategory) ?? "mixed"] ?? SIGN_META.mixed
  return <StatusBadge tone={info.tone} label={info.label} />
}
