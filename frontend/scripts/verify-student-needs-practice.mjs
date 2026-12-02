// R8-B2a 学生学习分析「需要巩固 → 判题证据 → 返回」真实浏览器验收（1440 / 390 双视口截图）
// 运行：node scripts/verify-student-needs-practice.mjs
// 前置：后端 8080 已启动 + `npm run preview`（127.0.0.1:4173）+ backend/.env 含 LOCAL_STUDENT_PASSWORD
import { fileURLToPath } from 'node:url'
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
  await page.locator('#login-username').fill(process.env.STUDENT_USERNAME ?? 'student.demo')
  await page.locator('#login-password').fill(process.env.STUDENT_PASSWORD ?? env.LOCAL_STUDENT_PASSWORD)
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

  const panel = page.locator('.knowledge-panel')
  await panel.waitFor()
  const needs = panel.locator('.mastery-legend button[data-state=needs_practice]')
  if (await needs.count()) {
    if (await needs.getAttribute('aria-pressed') !== 'true') bad('默认筛选需要练习')
    else ok('默认筛选需要练习')
  }
  const legend = panel.locator('.mastery-legend')
  if (await legend.count()) {
    const states = panel.locator('.mastery-bar button')
    const lastState = states.last()
    await lastState.focus()
    await page.keyboard.press('Enter')
    const selected = await lastState.getAttribute('data-state')
    const visibleStates = await panel.locator('.point-state').evaluateAll(nodes => nodes.map(node => node.dataset.state))
    if (visibleStates.length && visibleStates.every(state => state === selected)) ok('键盘选择图段筛选列表')
    else bad('图段与列表状态不一致')
    await legend.getByRole('button', { name:'全部', exact:true }).click()
    if (await legend.getByRole('button', { name:'全部', exact:true }).getAttribute('aria-pressed') === 'true') ok('恢复全部知识点')
    else bad('全部筛选没有生效')
    if (await needs.count()) await needs.click()
  }
  for (const width of [1440, 390]) {
    await page.setViewportSize({width, height:900})
    const filename = 'progress-needs-' + width + '.png'
    await page.screenshot({path:fileURLToPath(new URL(filename, outDir)),fullPage:true})
    results.screenshots.push(filename)
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth > innerWidth)
    if (overflow) bad('内容超出视口', String(width))
    else ok('内容适合视口', String(width))
  }
  await panel.getByRole('link', { name: /查看判题证据/ }).click()
  await page.locator('.evidence-matrix').waitFor()
  const params = new URLSearchParams(new URL(page.url()).hash.split('?')[1])
  if (params.get('returnOfferingId') === offeringId && !params.has('knowledgePointId')) ok('全部课程判题记录与返回上下文正确')
  else bad('列表入口的作用域错误')
  await page.getByRole('button', { name:'学习行为', exact:true }).click()
  await page.waitForURL(u => u.hash === '#/student/progress/' + offeringId)
  await panel.waitFor()
  ok('返回原教学班')
} catch (e) {
  bad('执行中断', e.message)
  results.errors.push(String(e.message))
  try { await page.screenshot({ path: fileURLToPath(new URL('failure.png', outDir)), fullPage: true }) } catch {}
} finally {
  writeFileSync(new URL('acceptance.json', outDir), JSON.stringify(results, null, 2))
  await browser.close()
  const failed = results.checks.filter(c => !c.pass)
  console.log('\n  checks: ' + results.checks.length + '  failed: ' + failed.length)
  console.log('  screenshots: ' + results.screenshots.join(', '))
  console.log('  pageErrors: ' + results.errors.length)
  process.exit(failed.length === 0 && results.errors.length === 0 ? 0 : 1)
}
