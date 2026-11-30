import { Code2, Eye } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { Empty, Loading, Notice } from "../components/shared"
import { Button } from "../components/ui/button"

const MAX_INLINE_BYTES = 5 * 1024 * 1024
const TRUNCATED_PREVIEW_BYTES = 512 * 1024

interface OriginalPreviewProps {
  fileUrl: string
  originalType: string | null
  originalName: string | null
  revision: number
}

interface LoadedFile {
  text: string
  totalBytes: number
  truncated: boolean
  binary: boolean
}

type ViewMode = "rendered" | "source"

export function OriginalPreview({ fileUrl, originalType, originalName, revision }: OriginalPreviewProps) {
  const kind = (originalType ?? "").trim().toUpperCase()

  if (kind === "PDF") {
    return <iframe key={revision} className="pdf-preview" src={fileUrl} title="论文 PDF 原件" />
  }

  return <TextBasedOriginalPreview key={`${fileUrl}:${revision}:${kind}`} fileUrl={fileUrl} kind={kind} originalName={originalName} revision={revision} />
}

function TextBasedOriginalPreview({
  fileUrl,
  kind,
  originalName,
  revision,
}: {
  fileUrl: string
  kind: string
  originalName: string | null
  revision: number
}) {
  const [data, setData] = useState<LoadedFile | null>(null)
  const [error, setError] = useState("")
  const [loading, setLoading] = useState(true)
  const [reloadTick, setReloadTick] = useState(0)
  const [mode, setMode] = useState<ViewMode>("rendered")

  useEffect(() => {
    const controller = new AbortController()
    setLoading(true)
    setError("")
    setData(null)
    setMode("rendered")

    fetch(fileUrl, { credentials: "same-origin", signal: controller.signal })
      .then(async (response) => {
        if (!response.ok) {
          if (response.status === 401 || response.status === 403) {
            window.dispatchEvent(new Event("sessionchange"))
          }
          const payload = await response.json().catch(() => null)
          throw new Error(payload?.message || "原始文件加载失败，请重试或点击「打开原件」下载。")
        }
        const buffer = await response.arrayBuffer()
        const bytes = new Uint8Array(buffer)
        const totalBytes = bytes.byteLength
        const binary = looksBinary(bytes)
        if (binary) {
          setData({ text: "", totalBytes, truncated: false, binary: true })
          return
        }
        const truncated = totalBytes > MAX_INLINE_BYTES
        const slice = truncated ? bytes.subarray(0, TRUNCATED_PREVIEW_BYTES) : bytes
        const text = new TextDecoder("utf-8", { fatal: false }).decode(slice)
        setData({ text, totalBytes, truncated, binary: false })
      })
      .catch((reason: unknown) => {
        if (controller.signal.aborted) return
        setError(reason instanceof Error ? reason.message : "原始文件加载失败，请重试。")
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false)
      })

    return () => controller.abort()
  }, [fileUrl, revision, reloadTick])

  const parsedXml = useMemo(() => {
    if (!data || data.binary || data.truncated || kind !== "XML") return null
    return parseAndFormatXml(data.text)
  }, [data, kind])

  if (loading) return <Loading label="正在加载原始文件…" />
  if (error) {
    return (
      <div className="grid gap-3">
        <Notice error>{error}</Notice>
        <div>
          <Button type="button" variant="outline" size="sm" onClick={() => setReloadTick((v) => v + 1)}>
            重新加载
          </Button>
        </div>
      </div>
    )
  }
  if (!data) return null

  if (data.binary) {
    return (
      <Empty title={(kind || "当前") + " 原件暂不支持页面内显示"}>
        文件包含二进制内容，请点击右上角「打开原件」下载查看。
      </Empty>
    )
  }

  if (data.truncated) {
    return (
      <div className="grid gap-3">
        <Notice>
          文件较大（{formatMiB(data.totalBytes)}），页面内仅展示前 512 KiB 原始内容，完整文件请点击「打开原件」下载。
        </Notice>
        <pre className="original-source"><code>{data.text}</code></pre>
      </div>
    )
  }

  if (kind === "HTML") {
    return (
      <div className="grid gap-2.5">
        <div className="original-preview-bar">
          <span className="muted text-xs">HTML 原件已启用安全沙箱预览（禁用脚本执行）</span>
          <div className="panel-tabs" role="group" aria-label="HTML 显示模式">
            <button type="button" aria-pressed={mode === "rendered"} onClick={() => setMode("rendered")}>
              <Eye size={13.5} aria-hidden="true" />页面预览
            </button>
            <button type="button" aria-pressed={mode === "source"} onClick={() => setMode("source")}>
              <Code2 size={13.5} aria-hidden="true" />原始内容
            </button>
          </div>
        </div>
        {mode === "rendered" ? (
          <iframe
            key={revision}
            sandbox=""
            srcDoc={data.text}
            className="pdf-preview html-preview"
            title={originalName ? `HTML 原件预览：${originalName}` : "论文 HTML 原件预览"}
          />
        ) : (
          <pre className="original-source"><code>{data.text}</code></pre>
        )}
      </div>
    )
  }

  if (kind === "XML") {
    if (!parsedXml || !parsedXml.ok) {
      return (
        <div className="grid gap-2.5">
          <div className="original-preview-bar">
            <span className="muted text-xs">当前 XML 无法按标准结构解析，已直接显示文件原始内容。</span>
          </div>
          <pre className="original-source"><code>{data.text}</code></pre>
        </div>
      )
    }

    if (parsedXml.isXhtml) {
      return (
        <div className="grid gap-2.5">
          <div className="original-preview-bar">
            <span className="muted text-xs">XHTML 原件已启用安全沙箱预览（禁用脚本执行）</span>
            <div className="panel-tabs" role="group" aria-label="XML 显示模式">
              <button type="button" aria-pressed={mode === "rendered"} onClick={() => setMode("rendered")}>
                <Eye size={13.5} aria-hidden="true" />页面预览
              </button>
              <button type="button" aria-pressed={mode === "source"} onClick={() => setMode("source")}>
                <Code2 size={13.5} aria-hidden="true" />原始内容
              </button>
            </div>
          </div>
          {mode === "rendered" ? (
            <iframe
              key={revision}
              sandbox=""
              srcDoc={data.text}
              className="pdf-preview html-preview"
              title={originalName ? `XHTML 原件预览：${originalName}` : "论文 XHTML 原件预览"}
            />
          ) : (
            <pre className="original-source"><code>{data.text}</code></pre>
          )}
        </div>
      )
    }

    return (
      <div className="grid gap-2.5">
        <div className="original-preview-bar">
          <span className="muted text-xs">XML 结构化预览</span>
          <div className="panel-tabs" role="group" aria-label="XML 显示模式">
            <button type="button" aria-pressed={mode === "rendered"} onClick={() => setMode("rendered")}>
              <Eye size={13.5} aria-hidden="true" />格式化预览
            </button>
            <button type="button" aria-pressed={mode === "source"} onClick={() => setMode("source")}>
              <Code2 size={13.5} aria-hidden="true" />原始内容
            </button>
          </div>
        </div>
        <pre className="original-source"><code>{mode === "rendered" ? parsedXml.formatted : data.text}</code></pre>
      </div>
    )
  }

  return (
    <div className="grid gap-2.5">
      <div className="original-preview-bar">
        <span className="muted text-xs">{kind ? `${kind} 原件不支持渲染预览，已显示文件原始内容。` : "已显示文件原始内容。"}</span>
      </div>
      <pre className="original-source"><code>{data.text}</code></pre>
    </div>
  )
}

function looksBinary(bytes: Uint8Array): boolean {
  const sample = Math.min(bytes.byteLength, 8192)
  for (let i = 0; i < sample; i++) {
    if (bytes[i] === 0) return true
  }
  return false
}

function formatMiB(bytes: number): string {
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`
}

function parseAndFormatXml(raw: string): { ok: true; isXhtml: boolean; formatted: string } | { ok: false } {
  try {
    const parser = new DOMParser()
    const doc = parser.parseFromString(raw, "application/xml")
    if (doc.querySelector("parsererror")) return { ok: false }
    const root = doc.documentElement
    if (!root) return { ok: false }
    const isXhtml = root.localName.toLowerCase() === "html" || root.namespaceURI === "http://www.w3.org/1999/xhtml"
    const lines: string[] = []
    const decl = raw.trimStart().match(/^<\?xml\b[^?]*\?>/i)
    if (decl) lines.push(decl[0])
    for (const child of Array.from(doc.childNodes)) {
      formatXmlNode(child, 0, lines)
    }
    return { ok: true, isXhtml, formatted: lines.join("\n") }
  } catch {
    return { ok: false }
  }
}

function formatXmlNode(node: Node, depth: number, lines: string[]): void {
  const indent = "  ".repeat(depth)
  if (node.nodeType === Node.TEXT_NODE) {
    const text = node.textContent?.trim()
    if (text) lines.push(`${indent}${escapeXmlText(text)}`)
    return
  }
  if (node.nodeType === Node.CDATA_SECTION_NODE) {
    lines.push(`${indent}<![CDATA[${node.textContent ?? ""}]]>`)
    return
  }
  if (node.nodeType === Node.COMMENT_NODE) {
    lines.push(`${indent}<!--${node.textContent ?? ""}-->`)
    return
  }
  if (node.nodeType === Node.PROCESSING_INSTRUCTION_NODE) {
    const pi = node as ProcessingInstruction
    lines.push(`${indent}<?${pi.target}${pi.data ? " " + pi.data : ""}?>`)
    return
  }
  if (node.nodeType === Node.DOCUMENT_TYPE_NODE) {
    const dt = node as DocumentType
    const pub = dt.publicId ? ` PUBLIC "${dt.publicId}"` : ""
    const sys = dt.systemId ? `${dt.publicId ? "" : " SYSTEM"} "${dt.systemId}"` : ""
    lines.push(`${indent}<!DOCTYPE ${dt.name}${pub}${sys}>`)
    return
  }
  if (node.nodeType !== Node.ELEMENT_NODE) return

  const el = node as Element
  const attrs = Array.from(el.attributes)
    .map((attr) => ` ${attr.name}="${escapeXmlAttr(attr.value)}"`)
    .join("")
  const children = Array.from(el.childNodes).filter(
    (child) => child.nodeType !== Node.TEXT_NODE || Boolean(child.textContent?.trim()),
  )

  if (children.length === 0) {
    lines.push(`${indent}<${el.tagName}${attrs} />`)
    return
  }
  if (children.length === 1 && children[0].nodeType === Node.TEXT_NODE) {
    const text = children[0].textContent?.trim() ?? ""
    if (!text.includes("\n") && text.length <= 120) {
      lines.push(`${indent}<${el.tagName}${attrs}>${escapeXmlText(text)}</${el.tagName}>`)
      return
    }
  }
  lines.push(`${indent}<${el.tagName}${attrs}>`)
  for (const child of children) {
    formatXmlNode(child, depth + 1, lines)
  }
  lines.push(`${indent}</${el.tagName}>`)
}

function escapeXmlText(value: string): string {
  return value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;")
}

function escapeXmlAttr(value: string): string {
  return escapeXmlText(value).replaceAll('"', "&quot;")
}
