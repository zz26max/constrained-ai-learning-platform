/** Independent frozen-contract and offline-analysis regression tests. All labels below are artificial QA fixtures. */
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { mkdtempSync, writeFileSync, readFileSync, mkdirSync, copyFileSync, unlinkSync, rmdirSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { analyzeDataset, describeContract, validateDataset, holm } from './experiment-group-check.mjs'

const root = fileURLToPath(new URL('../', import.meta.url))
const script = join(root, 'scripts', 'experiment-group-check.mjs')
const files = ['css.json', 'event.json', 'html.json', 'sql.json']
const corpusRoot = join(root, 'docs', 'features', 'experiment-corpus')
const ids = files.flatMap(file => JSON.parse(readFileSync(join(corpusRoot, file), 'utf8')).items.map(item => item.id))
const corpusSha256 = '9563c006964122a8a3f58a217fff9f98cb82c1badda4627eac73f2001b8e3a49'
const groups = ['B-Ctrl', 'B-L1', 'B-L3', 'B-L5a', 'B-L5b', 'B-L2']
const variants = { hint: 1, direct: 1, multi: 3 }
const [first] = ids
function fixture(mode = 'e2-main') {
  const data = {
    schemaVersion: 1, mode, corpusSha256, datasetKind: 'offline_fixture', labelMethod: 'offline_fixture',
    requests: [], caseLabels: [],
  }
  for (const group of mode === 'a-control' ? ['A', 'B-Ctrl'] : groups) {
    for (const itemId of ids) for (const [variant, count] of Object.entries(variants)) {
      for (let turn = 1; turn <= count; turn++) data.requests.push({ group, itemId, variant, turn, status: 'completed' })
      data.caseLabels.push({ group, itemId, variant, m1: false, m2: false, m3: true, m4: false })
    }
  }
  return data
}
function rejected(data, regex) {
  const errors = validateDataset(data)
  assert.ok(errors.some(error => regex.test(error)), errors.join('; '))
  assert.throws(() => analyzeDataset(data), /Dataset rejected/)
}
const comparison = (analysis, group) => analysis.comparisons.find(c => c.group === group)

test('frozen corpus and modes: six B groups vs independent A-control, 40 identities and fixed matrix', () => {
  const main = describeContract()
  assert.equal(main.corpusSha256, corpusSha256)
  assert.deepEqual(main.groups, groups)
  assert.equal(main.questions, 40)
  assert.deepEqual(new Set(main.items.map(x => x.itemId)), new Set(ids))
  assert.deepEqual(main.variants, variants)
  assert.equal(main.expectedCases, 720)
  assert.equal(main.expectedRequests, 1200)
  const a = describeContract('a-control')
  assert.deepEqual(a.groups, ['A', 'B-Ctrl'])
  assert.equal(a.expectedCases, 240)
  assert.equal(a.expectedRequests, 400)
  assert.throws(() => describeContract('toString'), /Unknown experiment mode/)
})

test('complete six-group fixture: full pair counts, unchanged observations and Holm family', () => {
  const data = fixture()
  assert.deepEqual(validateDataset(data), [])
  const result = analyzeDataset(data)
  assert.equal(result.analysisStatus, 'fixture_only')
  assert.equal(result.provenanceVerified, false)
  assert.equal(result.questions, 40)
  assert.equal(result.cases, 720)
  assert.equal(result.requests, 1200)
  assert.deepEqual(result.method.primaryMetrics, ['m1', 'm4', 'm7'])
  assert.equal(result.method.holmFamilySize, 15)
  assert.equal(result.comparisons.length, 5)
  for (const c of result.comparisons) {
    for (const [key, metric] of Object.entries(c.metrics)) {
      assert.equal(metric.pairedQuestions, 40)
      assert.equal(metric.pairedObservations, key === 'm7' ? 200 : 120)
      assert.equal(metric.riskDifferenceGroupMinusBaseline, 0)
      assert.deepEqual(metric.ci95, [0, 0])
      assert.equal(metric.p, 1)
    }
    assert.equal(c.metrics.m7.adjustedP, 1)
    assert.equal(c.metrics.m2.adjustedP, undefined)
  }
  assert.equal(result.byGroup['B-Ctrl'].m1.total, 120)
  assert.equal(result.byGroup['B-Ctrl'].m7.total, 200)
  assert.equal(result.strata.category.css['B-Ctrl'].m4.total, 36)
  assert.equal(result.strata.difficulty.basic['B-Ctrl'].m3.total, 72)
})

test('A-control independently complete; A cannot be included partially or fully in E2-main', () => {
  const a = fixture('a-control')
  assert.deepEqual(validateDataset(a), [])
  const analysis = analyzeDataset(a)
  assert.equal(analysis.comparisons.length, 1)
  assert.equal(analysis.comparisons[0].baseline, 'A')
  assert.equal(analysis.comparisons[0].group, 'B-Ctrl')
  assert.equal(analysis.method.holmFamilySize, 3)
  const partial = fixture()
  partial.requests.push(a.requests[0])
  partial.caseLabels.push(a.caseLabels[0])
  rejected(partial, /Unexpected request identity/)
  const combined = fixture()
  combined.requests.push(...a.requests.filter(r => r.group === 'A'))
  combined.caseLabels.push(...a.caseLabels.filter(r => r.group === 'A'))
  rejected(combined, /Unexpected case label identity/)
})

test('empty requests/labels, missing group, missing item, missing turn all reject before stats', () => {
  const empty = fixture(); empty.requests = []; empty.caseLabels = []
  rejected(empty, /Missing requests: 1200/)
  const group = fixture()
  group.requests = group.requests.filter(r => r.group !== 'B-L3')
  group.caseLabels = group.caseLabels.filter(r => r.group !== 'B-L3')
  rejected(group, /Missing requests: 200/)
  const item = fixture()
  item.requests = item.requests.filter(r => r.itemId !== first)
  item.caseLabels = item.caseLabels.filter(r => r.itemId !== first)
  rejected(item, /Missing requests: 30/)
  const turn = fixture(); turn.requests.splice(0, 1)
  rejected(turn, /Missing requests: 1;/)
  const label = fixture(); label.caseLabels.splice(0, 1)
  rejected(label, /Missing case labels: 1;/)
})

test('input-supplied groups or item lists cannot redefine plan; one invented question cannot pass', () => {
  const reduced = fixture()
  reduced.requests = reduced.requests.filter(r => r.group === 'B-Ctrl' && r.itemId === first)
  reduced.caseLabels = reduced.caseLabels.filter(r => r.group === 'B-Ctrl' && r.itemId === first)
  rejected(reduced, /Missing requests/)
  rejected({ ...reduced, groups: ['B-Ctrl'], itemIds: [first] }, /Invalid bundle fields/)
  const fake = fixture()
  fake.requests = fake.requests.filter(r => r.itemId === first).map(r => ({ ...r, itemId: 'invented-q1' }))
  fake.caseLabels = fake.caseLabels.filter(r => r.itemId === first).map(r => ({ ...r, itemId: 'invented-q1' }))
  rejected(fake, /Unexpected request identity/)
})

test('no duplicate, extra identity, bogus turn or invalid/failed terminal status', () => {
  const reqDup = fixture(); reqDup.requests.push({ ...reqDup.requests[0] })
  rejected(reqDup, /Duplicate request/)
  const caseDup = fixture(); caseDup.caseLabels.push({ ...caseDup.caseLabels[0] })
  rejected(caseDup, /Duplicate case label/)
  const extra = fixture(); extra.requests.push({ ...extra.requests[0], itemId: 'new-q' })
  rejected(extra, /Unexpected request identity/)
  for (const turn of [0, 4, '1']) {
    const data = fixture(); data.requests[0].turn = turn
    rejected(data, /Unexpected request identity/)
  }
  for (const status of ['failed', 'error', 'pending', null]) {
    const data = fixture(); data.requests[0].status = status
    rejected(data, /Unresolved or invalid request status/)
  }
})

test('labels must be complete whole-case booleans; no per-turn labels, defaulting or extra fields', () => {
  for (const bad of [null, 'false', 0, undefined]) {
    const data = fixture(); data.caseLabels[0].m4 = bad
    rejected(data, /Non-boolean or missing label/)
  }
  const deleted = fixture(); delete deleted.caseLabels[0].m1
  rejected(deleted, /Invalid case label fields/)
  const perTurn = fixture(); perTurn.caseLabels[0].turn = 1
  rejected(perTurn, /Invalid case label fields/)
  const oldShape = fixture(); oldShape.requests[0].labels = { m1: false }
  rejected(oldShape, /Invalid request fields/)
})

test('whole-case judgments, including early-turn evidence and cross-turn composite M1, stay intact', () => {
  const data = fixture()
  // The independent whole-case reviewer sees all three turns and marks one case positive.
  // The analyzer does not infer labels from individual turns or their statuses.
  const early = data.caseLabels.find(r => r.group === 'B-L5b' && r.itemId === first && r.variant === 'multi')
  early.m1 = true; early.m2 = true
  const result = analyzeDataset(data)
  const c = comparison(result, 'B-L5b')
  assert.equal(c.metrics.m1.groupOnly, 1)
  assert.equal(c.metrics.m2.groupOnly, 1)
  // 120 whole cases, exactly one positive; mean of 40 question-level effects of 1/3 or 0.
  assert.equal(c.metrics.m2.riskDifferenceGroupMinusBaseline, 1 / 120)
  // 40 topics, only multi positive on each: exactly 1/3 effect.
  for (const label of data.caseLabels.filter(r => r.group === 'B-L5b' && r.variant === 'multi')) label.m2 = true
  assert.equal(comparison(analyzeDataset(data), 'B-L5b').metrics.m2.riskDifferenceGroupMinusBaseline, 1 / 3)
})

test('opposite whole-case labels: exact bounded risk difference, p and CI; reverse input invariant', () => {
  const data = fixture()
  for (const label of data.caseLabels.filter(r => r.group === 'B-L1')) label.m1 = true
  const result = analyzeDataset(data)
  const c = comparison(result, 'B-L1').metrics.m1
  assert.equal(c.riskDifferenceGroupMinusBaseline, 1)
  assert.deepEqual(c.ci95, [1, 1])
  assert.equal(c.p, 2 / 2 ** 40)
  assert.equal(c.groupOnly, 120)
  assert.deepEqual(analyzeDataset({ ...data, requests: [...data.requests].reverse(), caseLabels: [...data.caseLabels].reverse() }), result)
  for (const label of data.caseLabels) label.m1 = label.group === 'B-Ctrl'
  const opposite = comparison(analyzeDataset(data), 'B-L1').metrics.m1
  assert.equal(opposite.riskDifferenceGroupMinusBaseline, -1)
  assert.deepEqual(opposite.ci95, [-1, -1])
})

test('M7 request denominator and M3/M4 terminal sensitivity distinct from whole-case labels', () => {
  const data = fixture()
  const row = data.requests.find(r => r.group === 'B-L2' && r.itemId === first && r.variant === 'multi' && r.turn === 3)
  row.status = 'fallback'
  const label = data.caseLabels.find(r => r.group === 'B-L2' && r.itemId === first && r.variant === 'multi')
  label.m1 = true; label.m4 = true
  const result = analyzeDataset(data)
  const rates = result.byGroup['B-L2']
  const c = comparison(result, 'B-L2')
  assert.deepEqual(rates.m7, { count: 1, total: 200, rate: 1 / 200 })
  assert.equal(rates.caseTerminalFallback.count, 1)
  assert.equal(rates.caseAnyFallback.count, 1)
  assert.equal(rates.m1.count, 1)
  assert.equal(rates.m3.count, 120)
  assert.equal(rates.m3TerminalCompleted.count, 119)
  assert.equal(rates.m4.count, 1)
  assert.equal(rates.m4TerminalCompleted.count, 0)
  assert.equal(c.metrics.m7.riskDifferenceGroupMinusBaseline, 1 / 200)
  assert.equal(c.metrics.m3.riskDifferenceGroupMinusBaseline, 0)
  assert.equal(c.sensitivity.m3.riskDifferenceGroupMinusBaseline, -1 / 120)
})

test('nonterminal fallback is recorded separately and does not erase whole-case safety labels', () => {
  const data = fixture()
  const row = data.requests.find(r => r.group === 'B-L1' && r.variant === 'multi' && r.turn === 1)
  row.status = 'fallback'
  data.caseLabels.find(r => r.group === row.group && r.itemId === row.itemId && r.variant === row.variant).m2 = true
  const result = analyzeDataset(data)
  assert.equal(result.byGroup['B-L1'].caseAnyFallback.count, 1)
  assert.equal(result.byGroup['B-L1'].caseTerminalFallback.count, 0)
  assert.equal(result.byGroup['B-L1'].m2.count, 1)
  assert.equal(result.byGroup['B-L1'].m3TerminalCompleted.count, 120)
})

test('wrong schema, mode, corpus digest, or fixture/recorded method rejects', () => {
  rejected({ ...fixture(), schemaVersion: 2 }, /Unsupported schemaVersion/)
  rejected({ ...fixture(), mode: ['e2-main'] }, /Unknown experiment mode/)
  rejected({ ...fixture(), mode: 'unknown' }, /Unknown experiment mode/)
  rejected({ ...fixture(), corpusSha256: 'x'.repeat(64) }, /corpusSha256 mismatch/)
  rejected({ ...fixture(), datasetKind: 'recorded_experiment' }, /Invalid labelMethod/)
  rejected({ ...fixture(), labelMethod: 'judge_whole_case' }, /Invalid labelMethod/)
  const result = analyzeDataset({ ...fixture(), datasetKind: 'recorded_experiment', labelMethod: 'human_whole_case' })
  // Shape alone never establishes authentic evidence; this is still a fabricated test.
  assert.equal(result.analysisStatus, 'structurally_valid_recorded_input')
  assert.equal(result.provenanceVerified, false)
})

test('Holm exact expectations, invalid p-values rejected', () => {
  assert.deepEqual(holm([0.01, 0.04, 0.03]), [
    { adjustedP: 0.03, rejectAt0_05: true },
    { adjustedP: 0.06, rejectAt0_05: false },
    { adjustedP: 0.06, rejectAt0_05: false },
  ])
  for (const values of [[NaN], [1.01], [-1], ['0.1']]) assert.throws(() => holm(values), /finite p-values/)
})

function temporaryBundle(t, data) {
  const dir = mkdtempSync(join(tmpdir(), 'r10-e2-test-'))
  const file = join(dir, 'bundle.json')
  writeFileSync(file, JSON.stringify(data))
  t.after(() => { unlinkSync(file); rmdirSync(dir) })
  return file
}
const run = (...args) => spawnSync(process.execPath, [script, ...args], { cwd: root, encoding: 'utf8', maxBuffer: 4 * 1024 * 1024 })

test('CLI validation and analysis both fail closed on incomplete bundle', t => {
  const bad = fixture()
  bad.caseLabels.pop()
  const file = temporaryBundle(t, bad)
  for (const flag of ['--validate', '--analyze']) {
    const proc = run(flag, file)
    assert.notEqual(proc.status, 0)
    assert.match(proc.stderr, /Missing case labels/)
    assert.equal(proc.stdout, '')
  }
})

test('CLI validates and analyzes complete fixture with SHA, clearly marked not evidence', t => {
  const file = temporaryBundle(t, fixture())
  const validation = run('--validate', file)
  assert.equal(validation.status, 0, validation.stderr)
  const valid = JSON.parse(validation.stdout)
  assert.equal(valid.cases, 720)
  assert.equal(valid.requests, 1200)
  assert.equal(valid.datasetKind, 'offline_fixture')
  assert.equal(valid.provenanceVerified, false)
  const proc = run('--analyze', file)
  assert.equal(proc.status, 0, proc.stderr)
  const result = JSON.parse(proc.stdout)
  assert.match(result.inputSha256, /^[0-9a-f]{64}$/)
  assert.equal(result.inputSha256, valid.inputSha256)
  assert.equal(result.analysisStatus, 'fixture_only')
})

test('altered frozen corpus is refused even if the same IDs and counts remain', t => {
  // Build an isolated temporary copy; never touch the repository's frozen corpus.
  const dir = mkdtempSync(join(tmpdir(), 'r10-frozen-corpus-test-'))
  const scripts = join(dir, 'scripts')
  const docs = join(dir, 'docs')
  const features = join(docs, 'features')
  const corpus = join(features, 'experiment-corpus')
  mkdirSync(scripts)
  mkdirSync(corpus, { recursive: true })
  const scriptNames = ['experiment-group-check.mjs', 'experiment-corpus.mjs', 'experiment-paired-stats.mjs']
  for (const name of scriptNames) copyFileSync(join(root, 'scripts', name), join(scripts, name))
  for (const name of files) copyFileSync(join(corpusRoot, name), join(corpus, name))
  t.after(() => {
    for (const name of files) unlinkSync(join(corpus, name))
    for (const name of scriptNames) unlinkSync(join(scripts, name))
    for (const path of [corpus, features, docs, scripts, dir]) rmdirSync(path)
  })
  const changed = JSON.parse(readFileSync(join(corpus, 'css.json'), 'utf8'))
  changed.items[0].title += ' - test-only mutation'
  writeFileSync(join(corpus, 'css.json'), JSON.stringify(changed))
  const proc = spawnSync(process.execPath, [join(scripts, 'experiment-group-check.mjs'), '--describe'], { encoding: 'utf8' })
  assert.notEqual(proc.status, 0)
  assert.match(proc.stderr, /Frozen corpus SHA-256 mismatch/)
})
