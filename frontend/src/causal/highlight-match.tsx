export function HighlightMatch({ text, query }: { text: string; query: string }) {
  const q = query.trim()
  if (!q) return <>{text}</>
  const idx = text.toLowerCase().indexOf(q.toLowerCase())
  if (idx < 0) return <>{text}</>
  return <>
    {text.slice(0, idx)}
    <mark className="causal-match-mark">{text.slice(idx, idx + q.length)}</mark>
    {text.slice(idx + q.length)}
  </>
}
