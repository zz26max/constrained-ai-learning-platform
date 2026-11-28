// R8-B2a 学生学习分析「需要巩固 → 判题证据 → 返回」真实浏览器验收（1440 / 390 双视口截图）
// 运行：node scripts/verify-student-needs-practice.mjs
// 前置：后端 8080 已启动 + `npm run preview`（127.0.0.1:4173）+ backend/.env 含 LOCAL_STUDENT_PASSWORD
import { chromium } from 'playwright-core'
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'

const envText = readFileSync(new URL('../../backend/.env', import.meta.url), 'utf8')
const env = Object.fromEntries(
  envText.split(/\r?\n/).filter(l => l && !l.startsWith('#')).map(l => {
    const i = l.indexOf('=')
    return [l.slice(0, i), l.slice(i + 1)]
  }),
)

const outDir = new URL('../.cache/student-needs/', import.meta.url)
mkdirSync(outDir, { recursive: true })
const results = { checks: [], screenshots: [], errors: [] }
const ok = (name, extra = '') => { results.checks.push({ name, pass: true, extra }); console.log('  PASS ' + name + (extra ? ' — ' + extra : '')) }
const bad = (name, extra = '') => { results.checks.push({ name, pass: false, extra }); console.log('  FAIL ' + name + (extra ? ' — ' + extra : '')) }

const browser = await chromium.launch({ channel: 'msedge', headless: true })
const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce' })
const page = await ctx.newPage()
page.setDefaultTimeout(30000)
page.on('pageerror', e => results.errors.push(String(e.message)))
// 端口可配置：主项目可能已占用 4173（其 vite --mode mock），用 BASE_URL 指向本工作区预览
const base = process.env.BASE_URL ?? 'http://127.0.0.1:4173/#'

async function settle() {
  await page.waitForFunction(() => !Array.from(document.querySelectorAll('main [role=status]'))
    .some(n => ['正在加载…', '正在确认提交资格…'].includes(n.textContent?.trim())))
  await page.waitForTimeout(400)
}

try {
  // 1) 登录
  await page.goto(base + '/login')
  await page.locator('#login-username').fill('student.demo')
  await page.locator('#login-password').fill(env.LOCAL_STUDENT_PASSWORD)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await page.waitForURL(u => !u.hash.startsWith('#/login'))
  ok('登录成功')

  // 2) 进入学习记录（会自动跳到第一门课程）
  await page.goto(base + '/student/progress')
  await page.waitForURL(/\/student\/progress\/[0-9a-f-]{36}/)
  const offeringId = page.url().split('/student/progress/')[1].split(/[?#]/)[0]
  await page.locator('main h1').waitFor()
  await settle()
  ok('进入学习记录', 'offeringId=' + offeringId)

  // 3) 需要巩固区域
  const needsRows = page.locator('.needs-row')
  const needsCount = await needsRows.count()
  if (needsCount > 0) {
    ok('需要巩固区域有内容', needsCount + ' 个知识点')
    const first = needsRows.first()
    const text = (await first.innerText()).replace(/\s+/g, ' ')
    ok('展示原因文本', text.slice(0, 60))
    if (/证据不足|未掌握/.test(text)) ok('含证据不足≠未掌握提示')
    else bad('含证据不足≠未掌握提示（该行文案未包含）')

    // 4) 桌面截图（需要巩固区域）
    await page.screenshot({ path: new URL('progress-needs-1440.png', outDir).pathname, fullPage: true })
    results.screenshots.push('progress-needs-1440.png')

    // 5) 复盘评价深链
    const review = first.locator('a', { hasText: '复盘评价' })
    if (await review.count()) {
      const href = await review.first().getAttribute('href')
      const target = href ?? ''
      if (/\/student\/assignments\//.test(target) && /feedbackId=/.test(target)) ok('复盘评价深链正确', target)
      else bad('复盘评价深链不正确', target)
    } else bad('找不到「复盘评价」入口')

    // 6) 点击「查看判题证据」
    const evidenceLink = first.locator('a', { hasText: '查看判题证据' })
    if (await evidenceLink.count()) {
      await evidenceLink.first().click()
      await page.waitForURL(/#\/student\/evidence/)
      await settle()
      const hash = decodeURIComponent(page.url())
      if (/knowledgePointId=/.test(hash)) ok('证据页携带知识点筛选')
      else bad('证据页未携带知识点筛选', hash)
      if (/returnOfferingId=/.test(hash)) ok('证据页携带返回课程上下文')
      else bad('证据页缺少 returnOfferingId')
      const emptyFiltered = await page.getByText('这个知识点还没有判题证据').count()
      const hasList = await page.locator('.evidence-matrix, ul li').count()
      ok('证据页已渲染', emptyFiltered > 0 ? '筛选空态' : '有记录(' + hasList + ')')
      await page.screenshot({ path: new URL('evidence-1440.png', outDir).pathname, fullPage: true })
      results.screenshots.push('evidence-1440.png')

      // 7) 点「学习行为」返回
      await page.getByRole('button', { name: '学习行为', exact: true }).click()
      await page.waitForURL(new RegExp('/student/progress/' + offeringId))
      await settle()
      const back = decodeURIComponent(page.url())
      if (/knowledgePointId=/.test(back)) bad('返回后仍残留 knowledgePointId', back)
      else ok('返回后已清除 knowledgePointId')
      if (/[?&]page=/.test(back)) bad('返回后仍残留 page 参数', back)
      else ok('返回后已清除 page 参数')
      if (/returnOfferingId=/.test(back)) bad('返回后仍残留 returnOfferingId', back)
      else ok('返回后已清除 returnOfferingId')
      const restored = await page.locator('.needs-row').count()
      if (restored > 0) ok('原课程内容已恢复', restored + ' 行')
      else bad('原课程内容未恢复')

      // 8) 移动端截图
      await page.setViewportSize({ width: 390, height: 844 })
      await page.reload()
      await page.locator('main h1').waitFor()
      await settle()
      await page.screenshot({ path: new URL('progress-needs-390.png', outDir).pathname, fullPage: true })
      results.screenshots.push('progress-needs-390.png')
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
      if (overflow <= 1) ok('移动端无横向溢出')
      else bad('移动端横向溢出', overflow + 'px')
    } else bad('找不到「查看判题证据」入口')
  } else {
    ok('需要巩固区域为空（演示数据无 needs_practice 知识点，跳过下钻）')
    await page.screenshot({ path: new URL('progress-empty-1440.png', outDir).pathname, fullPage: true })
    results.screenshots.push('progress-empty-1440.png')
    await page.setViewportSize({ width: 390, height: 844 })
    await page.reload(); await settle()
    await page.screenshot({ path: new URL('progress-empty-390.png', outDir).pathname, fullPage: true })
    results.screenshots.push('progress-empty-390.png')
  }
} catch (e) {
  bad('执行中断', e.message)
  results.errors.push(String(e.message))
  try { await page.screenshot({ path: new URL('failure.png', outDir).pathname, fullPage: true }) } catch {}
} finally {
  writeFileSync(new URL('acceptance.json', outDir), JSON.stringify(results, null, 2))
  await browser.close()
  const failed = results.checks.filter(c => !c.pass)
  console.log('\n  checks: ' + results.checks.length + '  failed: ' + failed.length)
  console.log('  screenshots: ' + results.screenshots.join(', '))
  console.log('  pageErrors: ' + results.errors.length)
  process.exit(failed.length === 0 ? 0 : 1)
}
