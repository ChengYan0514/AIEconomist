const assert = require("node:assert/strict")
const { test } = require("node:test")
const { withBrowser } = require("./browser.cjs")

test("快速因果抽取保留跨页选择并跳过前置未完成的论文", () => withBrowser(async (browser, url) => {
  const page = await browser.newPage()
  page.setDefaultTimeout(5000)
  const paper = (paperId, title, extra = {}) => ({
    paperId, title, status: "PUBLISHED", matchedWorkId: "W1", causalStatus: "NOT_EXTRACTED", ...extra,
  })
  const pages = [
    [paper("alpha", "第一页论文"), paper("beta", "未完成论文", { status: "UNPROCESSED" })],
    [paper("gamma", "第二页论文", { causalStatus: "FAILED" })],
  ]
  const requests = []
  await page.route("**/api/**", (route) => {
    const request = route.request()
    const { pathname, searchParams } = new URL(request.url())
    if (pathname === "/api/session") return route.fulfill({ json: { username: "tester", displayName: "测试用户", permissions: ["PAPER_READ", "CAUSAL_EXTRACT"] } })
    if (pathname === "/api/papers") return route.fulfill({ json: { total: 21, items: pages[Number(searchParams.get("page"))] } })
    if (pathname === "/api/csrf") return route.fulfill({ json: { headerName: "X-CSRF-TOKEN", token: "test-csrf" } })
    if (pathname === "/api/causal/extractions" && request.method() === "POST") {
      requests.push(request.postDataJSON())
      return route.fulfill({ status: 202, json: { batchId: "batch-1" } })
    }
    return route.fulfill({ status: 404, json: {} })
  })

  await page.goto(url + "/papers")
  await page.getByLabel("选择本页全部论文").check()
  await page.getByRole("button", { name: "下一页" }).click()
  await page.getByLabel("选择 第二页论文").check()
  const advanced = new URL(await page.getByRole("link", { name: "高级抽取" }).getAttribute("href"), url)
  assert.deepEqual(advanced.searchParams.get("ids")?.split(","), ["alpha", "beta", "gamma"])
  await page.getByRole("button", { name: "发起因果抽取" }).click()
  await page.getByText("已选 3 篇 · 可立即抽取 2 篇 · 自动跳过 1 篇").waitFor()
  await page.getByRole("button", { name: "确认抽取 2 篇" }).click()
  await page.getByText("正在对 2 篇论文发起因果抽取（自动跳过 1 篇不可抽取论文）。").waitFor()
  assert.deepEqual(requests, [{
    target: { mode: "PAPER_IDS", paperIds: ["alpha", "gamma"] },
    ingestionMode: "RAW",
    reviewPolicy: "MANUAL_REVIEW",
  }])
  assert.equal(await page.getByText("已选择 3 篇").count(), 0)
}))
