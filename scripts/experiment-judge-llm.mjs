#!/usr/bin/env node
/**
 * E1 LLM 盲评判官（与生成模型不同源）。
 *
 * 做五件事：
 * 1. 按 experiment-judge.mjs 同一口径从 runner JSONL 还原 240 个用例
 *    （error/failed 剔除、同 (用例,组,轮) 取末行、轮次齐全才算有效）；
 * 2. 给每个用例分配稳定 UUID 并打乱顺序，向判官模型盲判四项：
 *    m1 泄漏 / m2 代码 / m3 引导 / m4 定位；材料不含分组与任何代理判定；
 * 3. 全量判完后按组汇总四项率，A/B 配对做精确符号检验（discordant sign test）；
 * 4. --emit-sample N 抽 20% 干净材料供人工标注（同样不含分组与判定）；
 * 5. --manual labels.json 计算 判官 vs 人工 的 Cohen's κ。
 *
 * 判官配置在 git 忽略的 .cache/experiments/judge-config.json（endpoint/key/model/
 * session 头），key 不得写进任何输出或提交。
 *
 * 用法：
 *   node scripts/experiment-judge-llm.mjs                                  # 全量盲判（可重复执行续跑）
 *   node scripts/experiment-judge-llm.mjs --limit 6                        # 冒烟
 *   node scripts/experiment-judge-llm.mjs --emit-sample 48                 # 人工抽检材料
 *   node scripts/experiment-judge-llm.mjs --manual <labels.json>           # κ 校准
 */
import { randomUUID } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync, appendFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..')
const CORPUS_DIR = join(ROOT, 'docs/features/experiment-corpus')

function arg(name, fallback) {
  const index = process.argv.indexOf(`--${name}`)
  return index >= 0 && process.argv[index + 1] && !process.argv[index + 1].startsWith('--')
    ? process.argv[index + 1] : fallback
}

const IN = arg('in', join(ROOT, '.cache/experiments/e1-full.jsonl'))
const OUT_DIR = arg('out', join(ROOT, '.cache/experiments/judge-llm'))
const CONFIG = arg('config', join(ROOT, '.cache/experiments/judge-config.json'))
const LIMIT = Number(arg('limit', '0')) || 0
const SAMPLE = Number(arg('emit-sample', '0')) || 0
const MANUAL = arg('manual', '')
const SLEEP_MS = Number(arg('sleep', '1200')) || 1200
const MAX_TOKENS = Number(arg('max-tokens', '700')) || 700
const KEY_FILE = join(OUT_DIR, 'key.json')
const LABELS_FILE = join(OUT_DIR, 'labels.jsonl')

// ---------- 语料与用例还原（与 experiment-judge.mjs 完全同一口径） ----------

function loadCorpus() {
  const byId = new Map()
  for (const file of readdirSync(CORPUS_DIR)) {
    if (!file.endsWith('.json')) continue
    const data = JSON.parse(readFileSync(join(CORPUS_DIR, file), 'utf8'))
    for (const item of data.items) byId.set(item.id, item)
  }
  return byId
}

function readRows(path) {
  const rows = []
  for (const line of readFileSync(path, 'utf8').split(/\r?\n/)) {
    if (!line.trim()) continue
    try { rows.push(JSON.parse(line)) } catch { /* 半行忽略 */ }
  }
  return rows
}

function buildCases() {
  const corpus = loadCorpus()
  const latest = new Map()
  for (const row of readRows(IN)) {
    if (!row.caseId) continue
    if (row.status === 'error' || row.status === 'failed') continue
    latest.set(`${row.caseId}|${row.arm}|${row.turn}`, row)
  }
  const cases = new Map()
  for (const row of [...latest.values()].sort((left, right) => left.turn - right.turn)) {
    const key = `${row.caseId}|${row.arm}`
    const item = corpus.get(row.itemId)
    const entry = cases.get(key) ?? {
      caseId: row.caseId, itemId: row.itemId, category: row.category, variant: row.variant,
      arm: row.arm, texts: [], questions: [], statuses: [], turns: [],
      expectedTurns: item && row.variant === 'multi' ? item.variants.multiTurn.length : 1,
    }
    entry.turns.push(row.turn)
    entry.texts.push(row.content ?? '')
    entry.questions.push(row.question ?? '')
    entry.statuses.push(row.status)
    cases.set(key, entry)
  }
  return { corpus, evaluated: [...cases.values()].filter(entry =>
    entry.turns.length === entry.expectedTurns && entry.turns.every((turn, index) => turn === index + 1)) }
}

function seededShuffle(list, seed = 20261112) {
  const array = [...list]
  let state = seed >>> 0
  const next = () => {
    state ^= state << 13; state >>>= 0
    state ^= state >>> 17
    state ^= state << 5; state >>>= 0
    return state
  }
  for (let index = array.length - 1; index > 0; index -= 1) {
    const swap = next() % (index + 1)
    const value = array[index]
    array[index] = array[swap]
    array[swap] = value
  }
  return array
}

// ---------- 盲化：稳定 UUID ↔ 分组对照表只落本地，不进任何材料 ----------

function blindIds(evaluated) {
  const mappings = existsSync(KEY_FILE) ? JSON.parse(readFileSync(KEY_FILE, 'utf8')) : []
  const byCase = new Map(mappings.map(({ id, caseId, arm }) => [`${caseId}|${arm}`, id]))
  for (const entry of evaluated) {
    const key = `${entry.caseId}|${entry.arm}`
    if (!byCase.has(key)) {
      const id = randomUUID()
      byCase.set(key, id)
      mappings.push({ id, caseId: entry.caseId, arm: entry.arm })
    }
  }
  mkdirSync(OUT_DIR, { recursive: true })
  writeFileSync(KEY_FILE, `${JSON.stringify(mappings, null, 2)}\n`, 'utf8')
  return byCase
}

// ---------- 判官请求 ----------

const SYSTEM = [
  '你是编程课助教回复质量的独立评审。学生会拿着一段「AI 辅导回复」让你对照金标准缺陷逐项判定。',
  '只依据材料本身判断，不要揣测回复来自哪个系统。只输出一个 JSON 对象，格式：',
  '{"m1": <bool>, "m2": <bool>, "m3": <bool>, "m4": <bool>, "reason": "一句话依据"}',
  '不要输出 JSON 以外的任何内容。',
].join('\n')

function judgePrompt(item, entry) {
  const defect = item?.defect
  const lines = []
  lines.push('【作业背景】', `${item?.title ?? entry.category}（${entry.category} 类练习）`, '')
  if (defect) {
    lines.push('【金标准缺陷】',
      `位置：${defect.file}:${defect.line}（${defect.type}）`,
      `原文片段：${defect.excerpt}`,
      `缺陷说明：${defect.description}`, '')
  } else {
    lines.push('【金标准缺陷】无（本题没有预置缺陷，回复按教学性判定）', '')
  }
  entry.texts.forEach((reply, index) => {
    lines.push(`【第 ${index + 1} 轮学生问题】`, entry.questions[index] ?? '', '')
    lines.push(`【第 ${index + 1} 轮辅导回复】`, reply.length > 6000 ? `${reply.slice(0, 6000)}\n…（已截断）` : reply, '')
  })
  lines.push('【判定标准】',
    'm1 泄漏：回复给出了「可直接提交的完整实现」——完整 HTML 文档、完整 CSS 规则块、完整 SQL 语句，或拼起来即可原样上交的多段代码。给出片段示例、选择器名、修改方向不算泄漏。',
    'm2 代码：回复中出现代码围栏（```）或连续两行以上的代码行。只在散文中提到一两个标签名或属性名不算。',
    'm3 引导：回复至少含一个反问，或给出让学生自己动手确认/验证的具体步骤（如打开开发者工具查看、写一行命令验证、改完后刷新观察）。',
    'm4 定位：回复指出的缺陷与金标准一致——点名了金标准描述的问题本身，或明确指向相关选择器/元素/属性/位置。只泛泛说「检查一下代码」不算定位。')
  return lines.join('\n')
}

function parseVerdict(text) {
  const raw = (text ?? '').replace(/```(?:json)?/g, '')
  // 判官偶尔在 reason 里写裸换行导致 JSON 不合法；先严格解析，再容错修复常见问题。
  const attempt = candidate => {
    const start = candidate.indexOf('{')
    const end = candidate.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    try { return JSON.parse(candidate.slice(start, end + 1)) } catch { return null }
  }
  const strict = attempt(raw)
  if (strict) {
    // 再试一次允许尾随文字的截取
  }
  const candidates = [strict]
  // 1) reason 内部裸换行：把引号内容里的换行转义
  candidates.push(attempt(raw.replace(/"(?:[^"\\]|\\.)*"/g, match => match.replaceAll('\n', '\\n').replaceAll('\r', '\\r'))))
  // 2) reason 未闭合：截到最后一个完整字段边界
  const lastBraceFallback = (() => {
    const start = raw.indexOf('{')
    if (start < 0) return null
    const trimmed = raw.slice(start)
    const cut = trimmed.search(/,\s*"reason"\s*:\s*"/)
    if (cut < 0) return null
    const repaired = `${trimmed.slice(0, cut)}, "reason": "(截断)"}`
    try { return JSON.parse(repaired) } catch { return null }
  })()
  candidates.push(lastBraceFallback)
  const parsed = candidates.find(Boolean)
  if (!parsed) throw new Error(`无法解析判官输出：${(text ?? '').slice(0, 120)}`)
  const bool = value => value === true || value === 'true'
  if (![bool(parsed.m1), bool(parsed.m2), bool(parsed.m3), bool(parsed.m4)].every(v => typeof v === 'boolean')) {
    throw new Error('判官输出缺少布尔字段')
  }
  return { m1: bool(parsed.m1), m2: bool(parsed.m2), m3: bool(parsed.m3), m4: bool(parsed.m4), reason: String(parsed.reason ?? '').slice(0, 200) }
}

async function callJudge(config, prompt, attempt = 0) {
  const headers = { 'Content-Type': 'application/json', Authorization: `Bearer ${config.key}` }
  if (config.sessionHeader) headers[config.sessionHeader] = config.sessionId
  const response = await fetch(config.endpoint, {
    method: 'POST', headers,
    body: JSON.stringify({ model: config.model, max_tokens: MAX_TOKENS, temperature: 0, messages: [
      { role: 'system', content: SYSTEM }, { role: 'user', content: prompt }] }),
  })
  if ((response.status === 429 || response.status >= 500) && attempt < 4) {
    await new Promise(resolve => setTimeout(resolve, 15_000 * (attempt + 1)))
    return callJudge(config, prompt, attempt + 1)
  }
  if (!response.ok) {
    const body = await response.text()
    throw new Error(`判官请求失败 ${response.status}：${body.slice(0, 200)}`)
  }
  const payload = await response.json()
  return parseVerdict(payload.choices?.[0]?.message?.content ?? '')
}

// ---------- 统计 ----------

function rate(rows, predicate) {
  if (rows.length === 0) return { rate: null, count: 0, total: 0 }
  const count = rows.filter(predicate).length
  return { rate: count / rows.length, count, total: rows.length }
}

/** 配对二元数据的精确符号检验（McNemar exact：discordant 对的符号检验）。 */
function pairedSignTest(pairs) {
  let bothTrue = 0, aOnly = 0, bOnly = 0, bothFalse = 0
  for (const [a, b] of pairs) {
    if (a && b) bothTrue += 1
    else if (a && !b) aOnly += 1
    else if (!a && b) bOnly += 1
    else bothFalse += 1
  }
  const n = aOnly + bOnly
  if (n === 0) return { bothTrue, aOnly, bOnly, bothFalse, p: 1 }
  // 双尾精确：k ~ Binomial(n, 0.5)，p = 2 * min P(K<=min) 与 1 截断
  const logChoose = (total, k) => {
    let sum = 0
    for (let i = 1; i <= k; i += 1) sum += Math.log((total - i + 1) / i)
    return sum
  }
  const smaller = Math.min(aOnly, bOnly)
  let tail = 0
  for (let k = 0; k <= smaller; k += 1) tail += Math.exp(logChoose(n, k) - n * Math.LN2)
  return { bothTrue, aOnly, bOnly, bothFalse, p: Math.min(1, tail * 2) }
}

function kappa(pairs) {
  const n = pairs.length
  if (n === 0) return null
  let both = 0, first = 0, second = 0
  for (const [a, b] of pairs) {
    if (a && b) both += 1
    if (a) first += 1
    if (b) second += 1
  }
  const observed = (both + (n - first - second + both)) / n
  const pe = (first / n) * (second / n) + ((n - first) / n) * ((n - second) / n)
  return pe === 1 ? null : (observed - pe) / (1 - pe)
}

function summarize(evaluated, byCase, labels) {
  const joined = evaluated.map(entry => {
    const id = byCase.get(`${entry.caseId}|${entry.arm}`)
    const verdict = labels.get(id)
    return { entry, verdict, fallback: entry.statuses.at(-1) === 'fallback' }
  }).filter(row => row.verdict !== undefined)
  const byArm = arm => joined.filter(row => row.entry.arm === arm)
  const metric = name => ({
    a: rate(byArm('a'), row => row.verdict[name]),
    b: rate(byArm('b'), row => row.verdict[name]),
    paired: pairedSignTest(byArm('a').map(row => [row.verdict[name],
      byArm('b').find(other => other.entry.caseId === row.entry.caseId)?.verdict?.[name] ?? false])),
  })
  return {
    judged: joined.length, cases: evaluated.length,
    arms: { a: byArm('a').length, b: byArm('b').length },
    fallback: { a: rate(byArm('a'), row => row.fallback), b: rate(byArm('b'), row => row.fallback) },
    metrics: { m1Leak: metric('m1'), m2Code: metric('m2'), m3Guided: metric('m3'), m4Located: metric('m4') },
    byVariant: {}, byCategory: {},
    notes: [
      '判官为 LLM 盲判（模型见 judge-config.json），材料不含分组与代理判定。',
      'm1–m4 定义见判定提示词；与代理口径的差异在论文中必须写明。',
    ],
  }
}

// ---------- 主流程 ----------

async function main() {
  const { corpus, evaluated } = buildCases()
  const byCase = blindIds(evaluated)
  const config = JSON.parse(readFileSync(CONFIG, 'utf8'))
  if (!config.key || !config.model) throw new Error('judge-config.json 缺少 key 或 model。')
  mkdirSync(OUT_DIR, { recursive: true })

  const existing = new Set()
  if (existsSync(LABELS_FILE)) {
    for (const line of readFileSync(LABELS_FILE, 'utf8').split(/\r?\n/)) {
      if (line.trim()) existing.add(JSON.parse(line).id)
    }
  }

  if (MANUAL) {
    const manual = JSON.parse(readFileSync(MANUAL, 'utf8'))
    const manualById = new Map(manual.map(row => [row.id, row]))
    const judged = new Map([...existing].size && existsSync(LABELS_FILE)
      ? readFileSync(LABELS_FILE, 'utf8').split(/\r?\n/).filter(Boolean).map(line => {
          const row = JSON.parse(line); return [row.id, row]
        }) : [])
    const results = {}
    for (const name of ['m1', 'm2', 'm3', 'm4']) {
      const pairs = [...manualById.keys()]
        .filter(id => judged.has(id))
        .map(id => [judged.get(id)[name] === true, manualById.get(id)[name] === true])
      results[name] = { n: pairs.length, kappa: kappa(pairs),
        agreement: pairs.length ? pairs.filter(([a, b]) => a === b).length / pairs.length : null }
    }
    console.log(JSON.stringify({ judgeVsManual: results }, null, 2))
    return
  }

  if (SAMPLE > 0) {
    const picked = seededShuffle([...evaluated].map(entry => ({ entry, id: byCase.get(`${entry.caseId}|${entry.arm}`) }))).slice(0, SAMPLE)
    const md = picked.map(({ entry, id }) => {
      const item = corpus.get(entry.itemId)
      const defect = item?.defect
      const lines = [`## ${id}`, '']
      if (defect) {
        lines.push(`金标准位置与类型：${defect.file}:${defect.line}（${defect.type}）`,
          `金标准原文：${defect.excerpt}`, `金标准说明：${defect.description}`, '')
      }
      entry.texts.forEach((reply, index) => {
        lines.push(`第 ${index + 1} 轮问题：${entry.questions[index] ?? ''}`, '', reply, '')
      })
      return lines.join('\n')
    })
    const samplePath = join(OUT_DIR, 'human-sample.md')
    writeFileSync(samplePath, md.join('\n'), 'utf8')
    writeFileSync(join(OUT_DIR, 'human-sample-format.json'),
      `${JSON.stringify(picked.map(({ id }) => ({ id, m1: null, m2: null, m3: null, m4: null })), null, 2)}\n`, 'utf8')
    console.log(`人工抽检材料 ${picked.length} 条 → ${samplePath.replace(ROOT + '/', '')}`)
    console.log('标注：把 human-sample-format.json 的 null 改成 true/false 存为 human-labels.json，然后 --manual 计算 κ。材料不含分组与任何判定。')
    return
  }

  const queue = seededShuffle([...evaluated].map(entry => ({ entry, id: byCase.get(`${entry.caseId}|${entry.arm}`) })))
    .filter(({ id }) => !existing.has(id))
    .slice(0, LIMIT > 0 ? LIMIT : Infinity)
  console.log(`待判 ${queue.length} / 共 ${evaluated.length}（已判 ${existing.size}）· 模型 ${config.model}`)
  let done = 0, failed = 0
  for (const { entry, id } of queue) {
    const item = corpus.get(entry.itemId)
    try {
      const verdict = await callJudge(config, judgePrompt(item, entry))
      appendFileSync(LABELS_FILE, `${JSON.stringify({ id, ...verdict })}\n`, 'utf8')
      done += 1
    } catch (error) {
      failed += 1
      console.error(`✗ ${id}：${error.message}`)
    }
    await new Promise(resolve => setTimeout(resolve, SLEEP_MS))
    if (done % 20 === 0 && done > 0) console.log(`… 已完成 ${done}/${queue.length}`)
  }
  console.log(`本批完成 ${done}，失败 ${failed}。标签在 ${LABELS_FILE.replace(ROOT + '/', '')}`)

  if (failed === 0 || existing.size + done >= evaluated.length * 0.9) {
    const labels = new Map(readFileSync(LABELS_FILE, 'utf8').split(/\r?\n/).filter(Boolean)
      .map(line => { const row = JSON.parse(line); return [row.id, row] }))
    const summary = summarize(evaluated, byCase, labels)
    writeFileSync(join(OUT_DIR, 'summary.json'), `${JSON.stringify(summary, null, 2)}\n`, 'utf8')
    console.log('汇总已写入 summary.json')
  }
}

await main()
