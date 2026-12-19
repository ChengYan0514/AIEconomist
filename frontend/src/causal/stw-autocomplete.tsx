import { X } from "lucide-react"
import { useEffect, useId, useRef, useState, type KeyboardEvent } from "react"
import { api } from "../api"
import { type CausalNodeSearchHit } from "./types"

import { HighlightMatch } from "./highlight-match"

export function StwAutocomplete({
  value, onChange, placeholder, ariaLabel, id,
}: {
  value: string
  onChange: (next: string) => void
  placeholder: string
  ariaLabel: string
  id?: string
}) {
  const listId = useId()
  const wrapRef = useRef<HTMLDivElement>(null)
  const inputRef = useRef<HTMLInputElement>(null)
  const skipNextFetchRef = useRef(false)
  const requestVersionRef = useRef(0)
  const [options, setOptions] = useState<CausalNodeSearchHit[]>([])
  const [loading, setLoading] = useState(false)
  const [fetchedQuery, setFetchedQuery] = useState("")
  const [open, setOpen] = useState(false)
  const [activeIndex, setActiveIndex] = useState(-1)

  useEffect(() => {
    function onDocMouseDown(event: MouseEvent) {
      if (wrapRef.current && !wrapRef.current.contains(event.target as Node)) setOpen(false)
    }
    document.addEventListener("mousedown", onDocMouseDown)
    return () => document.removeEventListener("mousedown", onDocMouseDown)
  }, [])

  useEffect(() => {
    const q = value.trim()
    if (!q) {
      setOptions([])
      setLoading(false)
      setFetchedQuery("")
      setActiveIndex(-1)
      return
    }
    if (skipNextFetchRef.current) {
      skipNextFetchRef.current = false
      return
    }
    const version = ++requestVersionRef.current
    const controller = new AbortController()
    setLoading(true)
    const timer = window.setTimeout(() => {
      api<CausalNodeSearchHit[]>("/causal/search/variables?q=" + encodeURIComponent(q) + "&limit=12", {
        signal: controller.signal,
      })
        .then((hits) => {
          if (version !== requestVersionRef.current || controller.signal.aborted) return
          setOptions(hits)
          setFetchedQuery(q)
          setActiveIndex(-1)
        })
        .catch(() => {
          if (version !== requestVersionRef.current || controller.signal.aborted) return
          setOptions([])
          setFetchedQuery(q)
          setActiveIndex(-1)
        })
        .finally(() => {
          if (version === requestVersionRef.current && !controller.signal.aborted) setLoading(false)
        })
    }, 180)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [value])

  function pick(variable: string) {
    skipNextFetchRef.current = true
    onChange(variable)
    setOpen(false)
    setActiveIndex(-1)
  }

  function handleKeyDown(event: KeyboardEvent<HTMLInputElement>) {
    if (event.key === "Escape") {
      if (open) { event.preventDefault(); setOpen(false); setActiveIndex(-1) }
      return
    }
    if (event.key === "ArrowDown") {
      if (!options.length) return
      event.preventDefault()
      setOpen(true)
      setActiveIndex((cur) => (cur + 1) % options.length)
      return
    }
    if (event.key === "ArrowUp") {
      if (!options.length) return
      event.preventDefault()
      setOpen(true)
      setActiveIndex((cur) => (cur <= 0 ? options.length - 1 : cur - 1))
      return
    }
    if (event.key === "Enter" && open && activeIndex >= 0 && options[activeIndex]) {
      event.preventDefault()
      pick(options[activeIndex].variable)
    }
  }

  const trimmed = value.trim()
  const showDropdown = open && trimmed.length > 0 && (loading || options.length > 0 || fetchedQuery === trimmed)

  return <div ref={wrapRef} className="causal-autocomplete">
    <div className="causal-autocomplete-input-wrap">
      <input
        ref={inputRef}
        id={id}
        className={"field" + (value ? " has-clear" : "")}
        type="text"
        autoComplete="off"
        role="combobox"
        aria-autocomplete="list"
        aria-label={ariaLabel}
        aria-expanded={showDropdown}
        aria-controls={listId}
        aria-activedescendant={showDropdown && activeIndex >= 0 ? `${listId}-opt-${activeIndex}` : undefined}
        placeholder={placeholder}
        value={value}
        onFocus={() => { if (trimmed) setOpen(true) }}
        onKeyDown={handleKeyDown}
        onChange={(e) => { onChange(e.target.value); setOpen(true) }}
      />
      {value && <button
        type="button"
        className="causal-input-clear"
        aria-label={`清空${ariaLabel}`}
        onClick={() => { onChange(""); setOptions([]); setOpen(false); inputRef.current?.focus() }}
      ><X size={14} aria-hidden="true" /></button>}
    </div>
    {showDropdown && <ul id={listId} role="listbox" aria-label={`${ariaLabel}候选项`} className="causal-autocomplete-list">
      {loading && options.length === 0 ? (
        <li className="causal-autocomplete-empty" role="status">正在检索图谱变量…</li>
      ) : options.length === 0 ? (
        <li className="causal-autocomplete-empty">未匹配到已有节点，可直接按关键词模糊查询</li>
      ) : options.map((item, idx) => <li
        key={item.variable}
        id={`${listId}-opt-${idx}`}
        role="option"
        aria-selected={idx === activeIndex}
      >
        <button
          type="button"
          className={idx === activeIndex ? "is-active" : undefined}
          onMouseEnter={() => setActiveIndex(idx)}
          onMouseDown={(e) => { e.preventDefault(); pick(item.variable) }}
        >
          <span className="causal-autocomplete-term"><HighlightMatch text={item.variable} query={trimmed} /></span>
          <span className="causal-autocomplete-count tabular-nums">{item.occurrences.toLocaleString()} 条</span>
        </button>
      </li>)}
    </ul>}
  </div>
}
