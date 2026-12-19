import { useCallback, useEffect, useRef, useState } from "react"
import { INITIAL_SECTIONS, type ManuscriptSection } from "./examples"

const STORAGE_PREFIX = "aie.client.writing.draft.v2:"

function draftStorageKey(username?: string) {
  return STORAGE_PREFIX + (username?.trim() || "anonymous")
}

function loadSavedState(username?: string): { docTitle: string; sections: ManuscriptSection[] } {
  try {
    const raw = window.localStorage.getItem(draftStorageKey(username))
    if (raw) {
      const parsed = JSON.parse(raw) as { docTitle?: string; sections?: ManuscriptSection[] }
      if (parsed.docTitle && Array.isArray(parsed.sections) && parsed.sections.length) {
        return { docTitle: parsed.docTitle, sections: parsed.sections }
      }
    }
  } catch {}
  return { docTitle: "最低工资、融资约束与货币政策的企业投资传导", sections: INITIAL_SECTIONS }
}

export function useWritingDraft(username?: string) {
  const [initial] = useState(() => loadSavedState(username))
  const [docTitle, setDocTitle] = useState(() => initial.docTitle)
  const [sections, setSections] = useState<ManuscriptSection[]>(() => initial.sections)
  const [storageWarning, setStorageWarning] = useState("")
  const pendingRef = useRef<{ docTitle: string; sections: ManuscriptSection[] }>({ docTitle, sections })
  const dirtyRef = useRef(false)
  pendingRef.current = { docTitle, sections }

  useEffect(() => {
    const loaded = loadSavedState(username)
    setDocTitle(loaded.docTitle)
    setSections(loaded.sections)
    setStorageWarning("")
    dirtyRef.current = false
  }, [username])

  const flushDraft = useCallback(() => {
    if (!dirtyRef.current) return
    try {
      window.localStorage.setItem(draftStorageKey(username), JSON.stringify(pendingRef.current))
      dirtyRef.current = false
      setStorageWarning("")
    } catch {
      setStorageWarning("浏览器本地存储空间不足，草稿未能自动保存，请及时复制或送入引文标注。")
    }
  }, [username])

  useEffect(() => {
    dirtyRef.current = true
    const timer = window.setTimeout(flushDraft, 400)
    return () => window.clearTimeout(timer)
  }, [docTitle, sections, flushDraft])

  useEffect(() => {
    const onHidden = () => {
      if (document.visibilityState === "hidden") flushDraft()
    }
    window.addEventListener("pagehide", flushDraft)
    window.addEventListener("beforeunload", flushDraft)
    document.addEventListener("visibilitychange", onHidden)
    return () => {
      flushDraft()
      window.removeEventListener("pagehide", flushDraft)
      window.removeEventListener("beforeunload", flushDraft)
      document.removeEventListener("visibilitychange", onHidden)
    }
  }, [flushDraft])

  return { docTitle, setDocTitle, sections, setSections, storageWarning, setStorageWarning, flushDraft }
}
