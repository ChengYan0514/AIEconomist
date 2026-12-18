const assert = require("node:assert/strict")
const { test } = require("node:test")
const { login, withBrowser } = require("./browser.cjs")

test("CSRF 共享缓存与 CSRF_INVALID 单次安全重试，写作草稿按账号隔离", () => withBrowser(async (browser, url) => {
  const page = await browser.newPage({ baseURL: url })
  page.setDefaultTimeout(10000)

  let csrfRequests = 0
  let forcedCsrfRejectOnce = true
  let jobPostAttempts = 0
  page.on("request", (req) => {
    if (new URL(req.url()).pathname === "/api/csrf") csrfRequests += 1
  })
  await page.route("**/api/jobs", async (route) => {
    if (route.request().method() !== "POST") return route.continue()
    jobPostAttempts += 1
    if (forcedCsrfRejectOnce) {
      forcedCsrfRejectOnce = false
      return route.fulfill({
        status: 403,
        contentType: "application/json",
        body: JSON.stringify({ code: "CSRF_INVALID", message: "请求安全校验已失效，请刷新后重试" }),
      })
    }
    return route.continue()
  })

  await page.goto(url + "/jobs")
  await login(page)
  await page.getByRole("heading", { name: "导入与处理", exact: true }).waitFor()
  const csrfAfterLogin = csrfRequests
  await page.getByRole("button", { name: "提交论文处理", exact: true }).click()
  const dialog = page.getByRole("dialog", { name: "提交论文处理" })
  await dialog.getByLabel("处理阶段").selectOption("MATCH")
  await dialog.getByLabel("出版来源").fill("S123")
  await dialog.getByRole("button", { name: "提交任务", exact: true }).click()
  await page.getByRole("heading", { name: "OpenAlex 匹配", exact: true }).waitFor()
  assert.equal(jobPostAttempts, 2, "CSRF_INVALID 应自动刷新令牌并仅重试一次")
  assert.equal(csrfRequests, csrfAfterLogin + 2, "首次写请求获取一次 CSRF，CSRF_INVALID 后再刷新一次")

  await page.goto(url + "/client/writing")
  const editor = page.getByLabel(/正文编辑/)
  await editor.waitFor()
  await editor.fill("Account A private manuscript draft")
  await page.getByRole("link", { name: /参考文献自动标注/ }).click()
  await page.getByRole("heading", { name: /参考文献自动标注|新建引文标注/ }).first().waitFor()

  const savedKeys = await page.evaluate(() => Object.keys(window.localStorage).filter((k) => k.startsWith("aie.client.writing.draft.v2:")))
  assert.equal(savedKeys.length, 1)
  assert.match(savedKeys[0], new RegExp(":" + process.env.AIE_BROWSER_USER + "$"))
  const raw = await page.evaluate((key) => window.localStorage.getItem(key), savedKeys[0])
  assert.ok(raw && raw.includes("Account A private manuscript draft"), "切换路由前应立即将防抖草稿落盘")
}))
