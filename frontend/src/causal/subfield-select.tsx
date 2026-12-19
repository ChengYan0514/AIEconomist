import { ChevronDown, Search, X } from "lucide-react"
import { useEffect, useId, useMemo, useRef, useState } from "react"
import { HighlightMatch } from "./highlight-match"

export function SubfieldMultiSelect({
  options, selected, onChange, id,
}: {
  options: string[]
  selected: string[]
  onChange: (next: string[]) => void
  id?: string
}) {
  const popoverId = useId()
  const wrapRef = useRef<HTMLDivElement>(null)
  const searchRef = useRef<HTMLInputElement>(null)
  const [open, setOpen] = useState(false)
  const [query, setQuery] = useState("")

  useEffect(() => {
    if (!open) { setQuery(""); return }
    window.requestAnimationFrame(() => searchRef.current?.focus())
  }, [open])

  useEffect(() => {
    function onDocMouseDown(event: MouseEvent) {
      if (wrapRef.current && !wrapRef.current.contains(event.target as Node)) setOpen(false)
    }
    function onKeyDown(event: globalThis.KeyboardEvent) {
      if (event.key === "Escape") setOpen(false)
    }
    document.addEventListener("mousedown", onDocMouseDown)
    document.addEventListener("keydown", onKeyDown)
    return () => {
      document.removeEventListener("mousedown", onDocMouseDown)
      document.removeEventListener("keydown", onKeyDown)
    }
  }, [])

  const selectedSet = useMemo(() => new Set(selected), [selected])
  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase()
    return q ? options.filter((sf) => sf.toLowerCase().includes(q)) : options
  }, [options, query])

  function toggle(sf: string) {
    onChange(selectedSet.has(sf) ? selected.filter((item) => item !== sf) : [...selected, sf])
  }

  const visibleTags = selected.slice(0, 3)
  const hiddenCount = Math.max(0, selected.length - visibleTags.length)

  return <div ref={wrapRef} className="causal-multiselect">
    <div
      className={"field causal-multiselect-trigger" + (open ? " is-open" : "")}
      onClick={(e) => {
        if ((e.target as HTMLElement).closest("button")) return
        setOpen((v) => !v)
      }}
    >
      {visibleTags.length > 0 && <div className="causal-multiselect-tags">
        {visibleTags.map((sf) => <span key={sf} className="causal-selected-tag">
          <span className="causal-selected-tag-text" title={sf}>{sf}</span>
          <button
            type="button"
            className="causal-selected-tag-remove"
            aria-label={`移除领域 ${sf}`}
            onClick={() => toggle(sf)}
          ><X size={12} aria-hidden="true" /></button>
        </span>)}
        {hiddenCount > 0 && <span className="causal-selected-more">+{hiddenCount}</span>}
      </div>}
      <button
        id={id}
        type="button"
        className="causal-multiselect-toggle"
        aria-expanded={open}
        aria-controls={popoverId}
        aria-label={selected.length > 0 ? `领域筛选，已选 ${selected.length} 项` : `选择领域，共 ${options.length} 个`}
        onClick={() => setOpen((v) => !v)}
      >
        {selected.length === 0
          ? <span className="causal-multiselect-placeholder">全部领域（共 {options.length} 个）</span>
          : <span className="causal-multiselect-placeholder is-compact">继续选择…</span>}
      </button>
      {selected.length > 0 && <button
        type="button"
        className="causal-multiselect-clear"
        aria-label="清空已选领域"
        onClick={() => onChange([])}
      ><X size={14} aria-hidden="true" /></button>}
      <ChevronDown size={15} className={"causal-multiselect-chevron" + (open ? " is-open" : "")} aria-hidden="true" />
    </div>

    {open && <div id={popoverId} className="causal-multiselect-popover" role="dialog" aria-label="选择领域">
      <div className="causal-multiselect-search">
        <Search size={14} aria-hidden="true" />
        <input
          ref={searchRef}
          type="search"
          className="field"
          aria-label="搜索领域"
          placeholder="搜索领域名称…"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
      </div>
      <div className="causal-multiselect-bar">
        <span className="muted text-xs tabular-nums">已选 {selected.length} / 共 {options.length} 项</span>
        {selected.length > 0 && <button type="button" className="causal-link-btn" onClick={() => onChange([])}>清空已选</button>}
      </div>
      <div className="causal-multiselect-list" role="group" aria-label="领域选项列表">
        {filtered.length === 0 ? (
          <div className="causal-autocomplete-empty">未找到匹配的领域</div>
        ) : filtered.map((sf) => {
          const checked = selectedSet.has(sf)
          return <label key={sf} className={"causal-multiselect-option" + (checked ? " is-selected" : "")}>
            <input type="checkbox" checked={checked} onChange={() => toggle(sf)} />
            <span><HighlightMatch text={sf} query={query} /></span>
          </label>
        })}
      </div>
    </div>}
  </div>
}
