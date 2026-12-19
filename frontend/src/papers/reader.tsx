import { ListTree } from "lucide-react"
import { lazy, useState } from "react"
import { api, params, useQuery } from "../api"
import { Empty, Loading, Notice, Pagination } from "../components/shared"
import { usePermissions } from "../permissions"
import type { Job, JobKind, Page, Paper, PaperBlock, PaperJobRecord } from "../types"

export function Reader({ path, revision }: { path: string; revision: number }) {
  const { canJob } = usePermissions()
  const [page, setPage] = useState(0)
  const size = 40
  const blocks = useQuery<Page<PaperBlock>>(path + "/blocks" + params({ page, size, revision }))
  if (blocks.error) return <div className="p-5"><Notice error>{blocks.error.message}</Notice></div>
  if (!blocks.data) return <Loading label="正在加载全文…" />
  if (!blocks.data.total) return <Empty title="还没有可阅读的全文">{canJob("PARSE") && "发起「开始解析」，解析成功后将自动发布结构化全文。"}</Empty>

  const items = blocks.data.items
  const headings = items.filter((block) => block.type === "title" && block.text)

  return <>
    <div className="reader-toolbar">
      <span>已发布结构化全文</span>
      <span className="mono">共 {blocks.data.total.toLocaleString()} 个内容块 · 本页 {items.length} 块</span>
    </div>
    <div className={"reader-shell" + (headings.length > 0 ? " has-outline" : "")}>
      {headings.length > 0 && <nav className="reader-outline" aria-label="本页章节目录">
        <div className="reader-outline-head"><ListTree size={14} aria-hidden="true" /><span>章节大纲</span></div>
        <ul>
          {headings.map((heading) => {
            const level = Number(heading.attributes?.title_level ?? heading.attributes?.text_level ?? 1)
            return <li key={heading.sequence} data-level={Math.min(Math.max(level, 1), 3)}>
              <a href={"#block-" + heading.sequence} onClick={(event) => {
                event.preventDefault()
                document.getElementById("block-" + heading.sequence)?.scrollIntoView({ behavior: "smooth", block: "start" })
              }}>{heading.text}</a>
            </li>
          })}
        </ul>
      </nav>}
      <article className="reader-content">
        {items.map((block) => <ReaderBlock key={block.sequence} path={path} block={block} />)}
      </article>
    </div>
    <Pagination page={page} size={size} total={blocks.data.total} change={setPage} />
  </>
}

function ReaderBlock({ path, block }: { path: string; block: PaperBlock }) {
  const attrs = block.attributes ?? {}
  const caption = textAttr(attrs, "table_caption", "image_caption", "caption")
  const footnote = textAttr(attrs, "table_footnote", "image_footnote", "footnote")
  const footnoteLabel = textAttr(attrs, "footnote_label")
  const eqFormat = textAttr(attrs, "format")
  const level = Number(attrs.title_level ?? attrs.text_level ?? 1)

  return <section id={"block-" + block.sequence} className={"reader-block block-" + block.type}>
    <span className="page-mark">页 {block.page + 1}</span>
    {block.type === "title" ? (
      level >= 2 ? <h4 className="reader-subheading">{block.text}</h4> : <h3>{block.text}</h3>
    ) : block.type === "equation" ? (
      <div className="block-equation-frame">
        {eqFormat && <span className="block-kind-tag">{eqFormat}</span>}
        {block.text && <code className="mono">{block.text}</code>}
      </div>
    ) : block.type === "footnote" ? (
      <p className="block-footnote-text">
        {footnoteLabel && <strong className="mono mr-1.5">[{footnoteLabel}]</strong>}
        {block.text}
      </p>
    ) : block.type === "reference" ? (
      <p className="block-reference-text">{block.text}</p>
    ) : (
      block.text && <p>{block.text}</p>
    )}
    {block.hasAsset && <figure className="reader-figure">
      {caption && <figcaption className="reader-caption">{caption}</figcaption>}
      <img loading="lazy" src={"/api" + path + "/blocks/" + block.sequence + "/asset"} alt={block.type === "table" ? "论文表格" : "论文图像"} />
      {footnote && <div className="reader-figure-note">{footnote}</div>}
    </figure>}
  </section>
}

function textAttr(attrs: Record<string, unknown>, ...keys: string[]): string | null {
  for (const key of keys) {
    const value = attrs[key]
    if (typeof value === "string" && value.trim()) return value.trim()
    if (Array.isArray(value)) {
      const joined = value.filter((item): item is string => typeof item === "string" && Boolean(item.trim())).join(" ")
      if (joined) return joined
    }
  }
  return null
}
