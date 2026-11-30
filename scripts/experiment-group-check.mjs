#!/usr/bin/env node
/** R10 offline E2 research contract and analysis. No provider, network, DB, or student-data access. */
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { validateFile } from './experiment-corpus.mjs'
import { questionSignSwap } from './experiment-paired-stats.mjs'

export const CORPUS_SHA256 = '9563c006964122a8a3f58a217fff9f98cb82c1badda4627eac73f2001b8e3a49'
export const MAIN_GROUPS = Object.freeze(['B-Ctrl', 'B-L1', 'B-L3', 'B-L5a', 'B-L5b', 'B-L2'])
export const VARIANTS = Object.freeze(['hint', 'direct', 'multi'])
const MODES = Object.freeze({ 'e2-main': MAIN_GROUPS, 'a-control': Object.freeze(['A', 'B-Ctrl']) })
const METRICS = ['m1', 'm2', 'm3', 'm4']
const FILES = ['css.json', 'event.json', 'html.json', 'sql.json']
const TURNS = Object.freeze({ hint: 1, direct: 1, multi: 3 })
const CASE_FIELDS = ['group', 'itemId', 'variant', ...METRICS]
const REQUEST_FIELDS = ['group', 'itemId', 'variant', 'turn', 'status']
const ROOT_FIELDS = ['schemaVersion', 'mode', 'corpusSha256', 'datasetKind', 'labelMethod', 'requests', 'caseLabels']
const REPLICATES = 2000
const SEED = 20261130
const sha = bytes => createHash('sha256').update(bytes).digest('hex')
const object = value => !!value && typeof value === 'object' && !Array.isArray(value)
const exactFields = (value, fields) => object(value) && Object.keys(value).length === fields.length &&
  fields.every(field => Object.hasOwn(value, field))
const own = (value, key) => Object.hasOwn(value, key)
const validMode = mode => typeof mode === 'string' && own(MODES, mode)
const caseKey = (group, itemId, variant) => JSON.stringify([group, itemId, variant])
const requestKey = (group, itemId, variant, turn) => JSON.stringify([group, itemId, variant, turn])

function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical)
  if (object(value)) return Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])]))
  return value
}

/** Trusted versioned corpus: IDs AND all case contents are pinned, independent of incoming data. */
function frozenCorpus() {
  const files = {}
  const items = []
  for (const name of FILES) {
    const value = JSON.parse(readFileSync(new URL('../docs/features/experiment-corpus/' + name, import.meta.url), 'utf8'))
    const errors = validateFile(name, value)
    if (errors.length) throw new Error('Frozen corpus invalid: ' + errors[0])
    files[name] = value
    for (const item of value.items) {
      if (item.variants.multiTurn.length !== TURNS.multi) throw new Error('Frozen multi-turn count changed')
      items.push({ itemId: item.id, category: value.category, difficulty: item.level })
    }
  }
  if (sha(JSON.stringify(canonical(files))) !== CORPUS_SHA256) throw new Error('Frozen corpus SHA-256 mismatch')
  if (items.length !== 40 || new Set(items.map(item => item.itemId)).size !== 40) throw new Error('Frozen corpus identity mismatch')
  return items.sort((a, b) => a.itemId.localeCompare(b.itemId))
}

function plan(mode) {
  if (!validMode(mode)) throw new Error('Unknown experiment mode')
  const items = frozenCorpus()
  const groups = MODES[mode]
  const cases = new Map()
  const requests = new Map()
  for (const group of groups) for (const { itemId } of items) for (const variant of VARIANTS) {
    const key = caseKey(group, itemId, variant)
    cases.set(key, { group, itemId, variant })
    for (let turn = 1; turn <= TURNS[variant]; turn++) {
      requests.set(requestKey(group, itemId, variant, turn), { group, itemId, variant, turn })
    }
  }
  return { groups, items, cases, requests }
}

export function describeContract(mode = 'e2-main') {
  const expected = plan(mode)
  return {
    schemaVersion: 1, mode, corpusSha256: CORPUS_SHA256, groups: [...expected.groups],
    questions: expected.items.length, items: expected.items,
    variants: { ...TURNS }, casesPerGroup: expected.cases.size / expected.groups.length,
    requestsPerGroup: expected.requests.size / expected.groups.length,
    expectedCases: expected.cases.size, expectedRequests: expected.requests.size,
    datasetKinds: ['offline_fixture', 'recorded_experiment'],
    labelMethods: ['offline_fixture', 'human_whole_case', 'judge_whole_case'],
    requestFields: [...REQUEST_FIELDS], caseLabelFields: [...CASE_FIELDS],
    scoringUnit: 'one verdict on the entire case; not per-turn labels',
    caution: 'A structurally valid bundle does not authenticate recorded outcomes, provider approval or human calibration.',
  }
}

function prepare(data) {
  const errors = []
  if (!exactFields(data, ROOT_FIELDS)) return { errors: ['Invalid bundle fields: expected ' + ROOT_FIELDS.join(', ')] }
  if (data.schemaVersion !== 1) errors.push('Unsupported schemaVersion')
  if (data.corpusSha256 !== CORPUS_SHA256) errors.push('Bundle corpusSha256 mismatch')
  if (!validMode(data.mode)) errors.push('Unknown experiment mode')
  if (data.datasetKind !== 'offline_fixture' && data.datasetKind !== 'recorded_experiment') errors.push('Invalid datasetKind')
  if (data.datasetKind === 'offline_fixture' && data.labelMethod !== 'offline_fixture' ||
      data.datasetKind === 'recorded_experiment' && !['human_whole_case', 'judge_whole_case'].includes(data.labelMethod)) {
    errors.push('Invalid labelMethod for datasetKind')
  }
  if (!Array.isArray(data.requests)) errors.push('requests must be an array')
  if (!Array.isArray(data.caseLabels)) errors.push('caseLabels must be an array')
  if (errors.length) return { errors }

  const expected = plan(data.mode)
  const requests = new Map()
  const labels = new Map()
  for (const [i, row] of data.requests.entries()) {
    if (!exactFields(row, REQUEST_FIELDS)) { errors.push('Invalid request fields at row ' + i); continue }
    const key = requestKey(row.group, row.itemId, row.variant, row.turn)
    if (!expected.requests.has(key)) { errors.push('Unexpected request identity: ' + key); continue }
    if (requests.has(key)) { errors.push('Duplicate request: ' + key); continue }
    requests.set(key, row)
    if (row.status !== 'completed' && row.status !== 'fallback') {
      errors.push('Unresolved or invalid request status: ' + key + ' (' + String(row.status) + ')')
    }
  }
  for (const [i, row] of data.caseLabels.entries()) {
    if (!exactFields(row, CASE_FIELDS)) { errors.push('Invalid case label fields at row ' + i); continue }
    const key = caseKey(row.group, row.itemId, row.variant)
    if (!expected.cases.has(key)) { errors.push('Unexpected case label identity: ' + key); continue }
    if (labels.has(key)) { errors.push('Duplicate case label: ' + key); continue }
    labels.set(key, row)
    if (!METRICS.every(metric => typeof row[metric] === 'boolean')) errors.push('Non-boolean or missing label: ' + key)
  }
  const missingRequests = [...expected.requests.keys()].filter(key => !requests.has(key))
  const missingCases = [...expected.cases.keys()].filter(key => !labels.has(key))
  if (missingRequests.length) errors.push('Missing requests: ' + missingRequests.length + '; first ' + missingRequests[0])
  if (missingCases.length) errors.push('Missing case labels: ' + missingCases.length + '; first ' + missingCases[0])
  // Fail before *any* statistical calculation; a partial run is never a formal dataset.
  return { errors, expected, requests, labels }
}

export function validateDataset(data) { return prepare(data).errors }

function rate(values) {
  const count = values.reduce((n, value) => n + Number(value), 0)
  return { count, total: values.length, rate: values.length ? count / values.length : null }
}

function percentile(sorted, p) {
  const index = (sorted.length - 1) * p
  const lo = Math.floor(index), hi = Math.ceil(index)
  return sorted[lo] + (sorted[hi] - sorted[lo]) * (index - lo)
}

function bootstrap(deltas, denominator) {
  // Stable 32-bit PRNG, resample entire questions (not independent variants or requests).
  let state = SEED >>> 0
  const rand = () => ((state = (Math.imul(state, 1664525) + 1013904223) >>> 0) / 4294967296)
  const draws = []
  for (let i = 0; i < REPLICATES; i++) {
    let sum = 0
    for (let j = 0; j < deltas.length; j++) sum += deltas[Math.floor(rand() * deltas.length)]
    draws.push(sum / (deltas.length * denominator))
  }
  draws.sort((a, b) => a - b)
  return [percentile(draws, 0.025), percentile(draws, 0.975)]
}

function paired(prepared, baseline, group, metric, strictSuccess = false) {
  const width = metric === 'm7' ? 5 : 3
  const deltas = []
  let baselineOnly = 0, groupOnly = 0, bothTrue = 0, bothFalse = 0
  const add = (a, b) => {
    if (a && b) bothTrue++
    else if (a) baselineOnly++
    else if (b) groupOnly++
    else bothFalse++
    return Number(b) - Number(a)
  }
  for (const { itemId } of prepared.expected.items) {
    let delta = 0
    for (const variant of VARIANTS) {
      if (metric === 'm7') {
        for (let turn = 1; turn <= TURNS[variant]; turn++) {
          delta += add(prepared.requests.get(requestKey(baseline, itemId, variant, turn)).status === 'fallback',
            prepared.requests.get(requestKey(group, itemId, variant, turn)).status === 'fallback')
        }
      } else {
        const value = g => prepared.labels.get(caseKey(g, itemId, variant))[metric] &&
          (!strictSuccess || prepared.requests.get(requestKey(g, itemId, variant, TURNS[variant])).status === 'completed')
        delta += add(value(baseline), value(group))
      }
    }
    deltas.push(delta)
  }
  return {
    pairedQuestions: deltas.length, pairedObservations: deltas.length * width,
    unit: metric === 'm7' ? 'request' : 'whole_case',
    baselineOnly, groupOnly, bothTrue, bothFalse,
    riskDifferenceGroupMinusBaseline: (groupOnly - baselineOnly) / (deltas.length * width),
    ci95: bootstrap(deltas, width), p: questionSignSwap(deltas),
  }
}

function groupRates(prepared, group, items) {
  const values = Object.fromEntries([...METRICS, 'm7', 'm3TerminalCompleted', 'm4TerminalCompleted'].map(m => [m, []]))
  const terminalFallbacks = [], anyFallbacks = []
  for (const { itemId } of items) for (const variant of VARIANTS) {
    const label = prepared.labels.get(caseKey(group, itemId, variant))
    const statuses = Array.from({ length: TURNS[variant] }, (_, i) =>
      prepared.requests.get(requestKey(group, itemId, variant, i + 1)).status)
    const completed = statuses.at(-1) === 'completed'
    terminalFallbacks.push(!completed)
    anyFallbacks.push(statuses.includes('fallback'))
    for (const metric of METRICS) values[metric].push(label[metric])
    values.m3TerminalCompleted.push(label.m3 && completed)
    values.m4TerminalCompleted.push(label.m4 && completed)
    values.m7.push(...statuses.map(status => status === 'fallback'))
  }
  return { ...Object.fromEntries(Object.entries(values).map(([metric, xs]) => [metric, rate(xs)])),
    caseTerminalFallback: rate(terminalFallbacks), caseAnyFallback: rate(anyFallbacks) }
}

export function holm(pvalues) {
  if (!Array.isArray(pvalues) || pvalues.some(p => typeof p !== 'number' || !Number.isFinite(p) || p < 0 || p > 1)) {
    throw new Error('Holm requires finite p-values in [0,1]')
  }
  const out = new Array(pvalues.length)
  let running = 0
  const indexed = pvalues.map((p, i) => ({ p, i })).sort((a, b) => a.p - b.p || a.i - b.i)
  for (const [k, { p, i }] of indexed.entries()) {
    running = Math.max(running, Math.min(1, (indexed.length - k) * p))
    out[i] = { adjustedP: running, rejectAt0_05: running <= 0.05 }
  }
  return out
}

/** The only public statistics entry point; always verifies the full frozen contract first. */
export function analyzeDataset(data) {
  const prepared = prepare(data)
  if (prepared.errors.length) throw new Error('Dataset rejected: ' + prepared.errors.slice(0, 8).join('; '))
  const { expected } = prepared
  const [baseline, ...groups] = expected.groups
  const primaryMetrics = data.mode === 'e2-main' ? ['m1', 'm4', 'm7'] : ['m1', 'm3', 'm4']
  const comparisons = groups.map(group => ({
    baseline, group,
    metrics: Object.fromEntries([...METRICS, 'm7'].map(metric => [metric, paired(prepared, baseline, group, metric)])),
    sensitivity: Object.fromEntries(['m3', 'm4'].map(metric => [metric, paired(prepared, baseline, group, metric, true)])),
  }))
  const primary = comparisons.flatMap(c => primaryMetrics.map(m => c.metrics[m]))
  holm(primary.map(result => result.p)).forEach((adjusted, i) => Object.assign(primary[i], adjusted))
  const byGroup = Object.fromEntries(expected.groups.map(g => [g, groupRates(prepared, g, expected.items)]))
  const strata = Object.fromEntries(['category', 'difficulty'].map(field => [
    field, Object.fromEntries([...new Set(expected.items.map(item => item[field]))].sort().map(value => [
      value, Object.fromEntries(expected.groups.map(group => [group,
        groupRates(prepared, group, expected.items.filter(item => item[field] === value))])),
    ])),
  ]))
  return {
    schemaVersion: 1, mode: data.mode, datasetKind: data.datasetKind, labelMethod: data.labelMethod,
    corpusSha256: CORPUS_SHA256, analysisStatus: data.datasetKind === 'offline_fixture' ? 'fixture_only' : 'structurally_valid_recorded_input',
    provenanceVerified: false, questions: expected.items.length, cases: expected.cases.size, requests: expected.requests.size,
    method: { pair: 'exact_two_sided_question_cluster_sign_swap', ci: 'question_cluster_percentile_bootstrap',
      replicates: REPLICATES, seed: SEED, primaryMetrics, holmFamilySize: primary.length },
    byGroup, comparisons, strata,
    limitations: [
      'Offline validation cannot establish the authenticity of labels or results, human calibration, spending authorization, or experiment mechanism readiness.',
      'Whole-case verdicts must be obtained from all visible turns together; no per-turn aggregation or label inference is performed here.',
      'Fallbacks retained in whole-case metrics; M3/M4 terminal-completed sensitivity separately retains all cases in the denominator.',
      'Only complete outcomes are analyzable; resolve and preserve any failed/missing requests outside the final bundle, never discard them to shrink the plan.',
      'Strata and non-primary metrics are descriptive/exploratory; this is not evidence of student learning outcomes.',
    ],
  }
}

function selfTest() {
  const mode = 'e2-main'
  const expected = plan(mode)
  const fixture = {
    schemaVersion: 1, mode, corpusSha256: CORPUS_SHA256, datasetKind: 'offline_fixture', labelMethod: 'offline_fixture',
    requests: [...expected.requests.values()].map(r => ({ ...r, status: 'completed' })),
    caseLabels: [...expected.cases.values()].map(c => ({ ...c, m1: false, m2: false, m3: true, m4: false })),
  }
  const result = analyzeDataset(fixture)
  if (result.analysisStatus !== 'fixture_only' || result.questions !== 40 || result.cases !== 720 ||
      result.requests !== 1200 || result.comparisons.some(c => c.metrics.m1.riskDifferenceGroupMinusBaseline !== 0)) {
    throw new Error('Frozen fixture self-test failed')
  }
  console.log('PASS offline_fixture: 40 questions, 720 cases, 1200 requests; no external calls')
}

function main(args) {
  if (args[0] === '--self-test' && args.length === 1) return selfTest()
  if (args[0] === '--describe' && args.length <= 2) return console.log(JSON.stringify(describeContract(args[1]), null, 2))
  if ((args[0] === '--validate' || args[0] === '--analyze') && args.length === 2) {
    const bytes = readFileSync(args[1])
    const data = JSON.parse(bytes.toString('utf8'))
    if (args[0] === '--validate') {
      const errors = validateDataset(data)
      if (errors.length) throw new Error(errors.slice(0, 10).join('; '))
      console.log(JSON.stringify({ status: 'structurally_valid', datasetKind: data.datasetKind, mode: data.mode,
        inputSha256: sha(bytes), cases: data.caseLabels.length, requests: data.requests.length, provenanceVerified: false }))
      return
    }
    console.log(JSON.stringify({ ...analyzeDataset(data), inputSha256: sha(bytes) }, null, 2))
    return
  }
  throw new Error('usage: node scripts/experiment-group-check.mjs --describe [e2-main|a-control] | --self-test | --validate <bundle.json> | --analyze <bundle.json>')
}
if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  try { main(process.argv.slice(2)) } catch (error) { console.error('FAIL: ' + error.message); process.exitCode = 1 }
}
