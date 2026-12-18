const assert = require("node:assert/strict")
const { test } = require("node:test")
const { withBrowser } = require("./browser.cjs")

test("管理员按来源和关键词找配置，定位服务表单，检查存储与外部挂载", () => withBrowser(async (browser, url) => {
  const page = await browser.newPage({ viewport: { width: 1280, height: 800 } })
  page.setDefaultTimeout(8000)
  const checkedAt = "2026-01-11T10:00:00Z"
  const session = { username: "ops", displayName: "测试管理员", permissions: ["SYSTEM_MANAGE"] }
  const reports = {
    session,
    "configuration-overview": { checkedAt, warnings: [], items: [
      { key: "PAPERFLOW_STORAGE", label: "论文文件根目录", layer: "部署", module: "文件存储", target: "java", value: "/data/dataset", source: ".env · /deploy/.env" },
      { key: "CAUSAL_CHAT_MODEL", label: "对话模型", layer: "服务", module: "对话模型", target: "chat", value: "model-v2", source: "数据库", startup: "model-v1 · 进程环境" },
      { key: "CAUSAL_ENGINE_RETENTION_HOURS", label: "终态保留时间", layer: "调优", module: "因果抽取", target: "causal-compose", value: "需在部署端核对", source: "外部进程" },
    ] },
    "service-settings": { mineru: {}, causal: {}, chat: { model: "model-v2" }, embedding: {}, vector: {} },
    "storage-management": { checkedAt, locations: [
      { id: "root", path: "/data/dataset", state: "READ_WRITE", filesystem: "ext4", volume: "root", totalBytes: 12 * 2 ** 30, usableBytes: 2 ** 30 },
      { id: "staging", path: "/data/dataset/parse-staging", state: "READ_WRITE", filesystem: "ext4", volume: "root", totalBytes: 12 * 2 ** 30, usableBytes: 2 ** 30 },
      { id: "historicalOriginal", path: "/data/dataset/original/papers/openalex", state: "TIMEOUT" },
    ] },
  }
  await page.route("**/api/**", route => route.fulfill({ json: reports[route.request().url().split("/").pop()] ?? {} }))
  await page.goto(url + "/configuration-overview")
  await page.getByRole("heading", { name: "配置总览" }).waitFor()
  await page.getByText("/deploy/.env", { exact: true }).waitFor()
  await page.getByLabel("配置来源").selectOption("数据库")
  await page.getByText("model-v2", { exact: true }).waitFor()
  assert.equal(await page.getByText("PAPERFLOW_STORAGE").count(), 0)
  await page.getByText(/model-v1/).waitFor()
  await page.getByRole("link", { name: "修改对话模型" }).click()
  await page.locator("#service-chat").waitFor()
  await page.waitForFunction(() => document.activeElement.id === "service-chat")
  await page.goto(url + "/storage-management")
  await page.getByText(/不足 2 GiB/).waitFor()
  await page.getByText("检查超时").waitFor()
  await page.setViewportSize({ width: 390, height: 844 })
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 390)
  await page.getByRole("link", { name: "查看根目录配置" }).click()
  await page.getByText("PAPERFLOW_STORAGE").waitFor()
  await page.getByLabel("搜索配置").fill("保留时间")
  await page.getByText("CAUSAL_ENGINE_RETENTION_HOURS").waitFor()
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 390)
  session.permissions = ["PAPER_READ"]
  await page.reload()
  await page.getByRole("heading", { name: "无权访问此页面" }).waitFor()
  assert.equal(await page.getByRole("link", { name: "存储管理" }).count(), 0)
}))
