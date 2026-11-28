import { Monitor, Moon, Sun } from "lucide-react"
import { useCallback, useEffect, useState } from "react"

export type ThemePreference = "light" | "dark" | "system"
export type ResolvedTheme = "light" | "dark"

const STORAGE_KEY = "aie.theme"
const THEME_EVENT = "aie:themechange"

export function readThemePreference(): ThemePreference {
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY)
    if (raw === "light" || raw === "dark" || raw === "system") return raw
  } catch {}
  return "light"
}

export function resolveTheme(pref: ThemePreference): ResolvedTheme {
  if (pref === "dark") return "dark"
  if (pref === "light") return "light"
  return window.matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light"
}

export function applyTheme(pref: ThemePreference): ResolvedTheme {
  const resolved = resolveTheme(pref)
  const root = document.documentElement
  root.dataset.theme = resolved
  root.dataset.themePreference = pref
  root.style.colorScheme = resolved
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute("content", resolved === "dark" ? "#101318" : "#F7F8FA")
  return resolved
}

export function setThemePreference(pref: ThemePreference) {
  try {
    window.localStorage.setItem(STORAGE_KEY, pref)
  } catch {}
  const resolved = applyTheme(pref)
  window.dispatchEvent(new CustomEvent(THEME_EVENT, { detail: { pref, resolved } }))
}

export function useTheme() {
  const [preference, setPreferenceState] = useState<ThemePreference>(readThemePreference)
  const [resolved, setResolved] = useState<ResolvedTheme>(() => resolveTheme(readThemePreference()))

  useEffect(() => {
    setResolved(applyTheme(preference))
  }, [preference])

  useEffect(() => {
    const media = window.matchMedia("(prefers-color-scheme: dark)")
    function sync() {
      const nextPref = readThemePreference()
      setPreferenceState(nextPref)
      setResolved(applyTheme(nextPref))
    }
    function onSystemChange() {
      if (readThemePreference() === "system") {
        setResolved(applyTheme("system"))
      }
    }
    window.addEventListener(THEME_EVENT, sync)
    window.addEventListener("storage", sync)
    media.addEventListener("change", onSystemChange)
    return () => {
      window.removeEventListener(THEME_EVENT, sync)
      window.removeEventListener("storage", sync)
      media.removeEventListener("change", onSystemChange)
    }
  }, [])

  const setPreference = useCallback((next: ThemePreference) => {
    setPreferenceState(next)
    setThemePreference(next)
  }, [])

  return { preference, resolved, setPreference }
}

const THEME_OPTIONS: { value: ThemePreference; label: string; icon: typeof Sun }[] = [
  { value: "light", label: "浅色模式", icon: Sun },
  { value: "dark", label: "深色模式", icon: Moon },
  { value: "system", label: "跟随系统", icon: Monitor },
]

export function ThemeToggle({ compact }: { compact?: boolean }) {
  const { preference, setPreference } = useTheme()

  if (compact) {
    const currentIndex = THEME_OPTIONS.findIndex((o) => o.value === preference)
    const current = THEME_OPTIONS[currentIndex] ?? THEME_OPTIONS[0]
    const next = THEME_OPTIONS[(currentIndex + 1) % THEME_OPTIONS.length]
    const Icon = current.icon
    return <button
      type="button"
      className="theme-cycle-btn"
      onClick={() => setPreference(next.value)}
      aria-label={`当前${current.label}，点击切换至${next.label}`}
      title={`${current.label}（点击切换至${next.label}）`}
    >
      <Icon size={15} aria-hidden="true" />
    </button>
  }

  return <div className="theme-segmented" role="group" aria-label="界面主题切换">
    {THEME_OPTIONS.map(({ value, label, icon: Icon }) => (
      <button
        key={value}
        type="button"
        aria-pressed={preference === value}
        aria-label={label}
        title={label}
        onClick={() => setPreference(value)}
      >
        <Icon size={13.5} aria-hidden="true" />
      </button>
    ))}
  </div>
}
