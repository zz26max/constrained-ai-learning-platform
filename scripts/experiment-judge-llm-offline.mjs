#!/usr/bin/env node
/** Audit persisted E1 judge labels offline; never loads provider configuration or calls a model. */
import { createHash } from 'node:crypto'
import { mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { questionSignSwap } from './experiment-paired-stats.mjs'
import { requireFrozenE1Sample } from './experiment-e1-selected-sample.mjs'

const corpusDir = fileURLToPath(new URL('../docs/features/experiment-corpus/', import.meta.url))
const metricNames = ['m1', 'm2', 'm3', 'm4']
const variants = ['hint', 'direct', 'multi']
const arms = ['a', 'b']
const readJson = path => JSON.parse(readFileSync(path, 'utf8'))
const readRows = path => readFileSync(path, 'utf8').split(/\r?\n/).filter(line => line.trim()).map(line => JSON.parse(line))
const hash = path => createHash('sha256').update(readFileSync(path)).digest('hex')
const key = (caseId, arm) => `${caseId}|${arm}`
const requireThat = (condition, message) => { if (!condition) throw new Error(message) }
function uniqueMap(rows, keyOf, description) {
  requireThat(Array.isArray(rows), `${description} must be an array`)
  const result = new Map()
  for (const row of rows) {
    const id = keyOf(row)
    requireThat(typeof id === 'string' && id.length > 0 && !result.has(id), `Missing/duplicate ${description} identifier`)
    result.set(id, row)
  }
  return result
}
function labelsById(rows, description) {
  const result = uniqueMap(rows, row => row.id, description)
  for (const row of result.values()) {
    requireThat(metricNames.every(name => typeof row[name] === 'boolean'), `${description} contains missing or non-boolean metric labels`)
  }
  return result
}
function rate(rows, predicate) {
  const count = rows.filter(predicate).length
  return { count, total: rows.length, rate: rows.length ? count / rows.length : null }
}
function paired(pairs, predicate) {
  const byQuestion = new Map()
  let aOnly = 0, bOnly = 0, bothTrue = 0, bothFalse = 0
  for (const { a, b } of pairs) {
    const x = predicate(a), y = predicate(b)
    if (x && y) bothTrue++
    else if (x) aOnly++
    else if (y) bOnly++
    else bothFalse++
    byQuestion.set(a.itemId, (byQuestion.get(a.itemId) ?? 0) + Number(y) - Number(x))
  }
  return { bothTrue, bothFalse, aOnly, bOnly, pairedCases: pairs.length, pairedQuestions: byQuestion.size,
    riskDifferenceBMinusA: (bOnly - aOnly) / pairs.length, p: questionSignSwap([...byQuestion.values()]) }
}
function agreement(manual, judge) {
  const result = {}
  const ids = [...manual.keys()]
  requireThat(ids.length > 0 && ids.every(id => judge.has(id)), 'Human labels must refer to existing judge IDs')
  for (const metric of metricNames) {
    const n = ids.length
    const observed = ids.filter(id => manual.get(id)[metric] === judge.get(id)[metric]).length / n
    const humanYes = ids.filter(id => manual.get(id)[metric]).length / n
    const judgeYes = ids.filter(id => judge.get(id)[metric]).length / n
    const expected = humanYes * judgeYes + (1 - humanYes) * (1 - judgeYes)
    result[metric] = { n, agreement: observed, kappa: expected === 1 ? null : (observed - expected) / (1 - expected), humanYes, judgeYes }
  }
  return result
}

function calibration(manual,judge,expectedSample){
  requireThat(expectedSample===null||manual!==null,'Expected sample requires supplied human labels')
  if(manual===null)return {status:'not_performed'}
  const supplied=labelsById(manual,'human labels')
  if(expectedSample===null)return {status:'supplied_labels',metrics:agreement(supplied,judge)}
  const expected=uniqueMap(expectedSample,row=>row.id,'selected human sample')
  requireThat(expected.size>0&&[...expected.values()].every(row=>judge.has(row.id)&&metricNames.every(name=>row[name]===null)),
    'Expected sample must be the blank, known selected sample')
  requireThat(supplied.size===expected.size&&[...expected.keys()].every(id=>supplied.has(id)),
    'Human labels must cover exactly the selected sample')
  const metrics=agreement(supplied,judge)
  return {status:'complete_selected_sample',selectedSamples:expected.size,metrics,
    allMetricsKappaAtLeast0_6:metricNames.every(name=>metrics[name].kappa!==null&&metrics[name].kappa>=.6)}
}

export function auditLabels(raw, mapping, labels, corpus, manual = null, expectedSample = null) {
  const latest = new Map()
  for (const row of raw) {
    if (!row.caseId || row.status === 'error' || row.status === 'failed') continue
    requireThat(arms.includes(row.arm) && variants.includes(row.variant) && corpus.has(row.itemId)
      && row.caseId === `${row.itemId}:${row.variant}` && Number.isInteger(row.turn)
      && row.turn >= 1 && ['completed', 'fallback'].includes(row.status), 'Invalid terminal runner row')
    // Match the historical evaluator: ignore error/failed and take the last valid row for each turn.
    latest.set(`${key(row.caseId,row.arm)}|${row.turn}`, row)
  }
  const cases = new Map()
  for (const row of latest.values()) {
    const id = key(row.caseId,row.arm)
    const entry = cases.get(id) ?? { caseId: row.caseId, arm: row.arm, itemId: row.itemId, variant: row.variant, turns: new Map() }
    entry.turns.set(row.turn, row.status)
    cases.set(id,entry)
  }
  requireThat(cases.size > 0, 'No completed E1 cases')
  const questions = new Set([...cases.values()].map(row => row.itemId))
  for (const itemId of questions) {
    for (const variant of variants) for (const arm of arms) {
      const entry = cases.get(key(`${itemId}:${variant}`,arm))
      const expected = variant === 'multi' ? corpus.get(itemId).variants.multiTurn.length : 1
      requireThat(entry && expected > 0 && entry.turns.size === expected
        && Array.from({ length: expected }, (_, index) => entry.turns.has(index + 1)).every(Boolean),
        'Incomplete paired question/variant/arm/turn coverage')
      entry.terminalFallback = entry.turns.get(expected) === 'fallback'
      entry.anyFallback = [...entry.turns.values()].includes('fallback')
    }
  }
  const byCase = uniqueMap(mapping, row => key(row.caseId,row.arm), 'case mapping')
  const byId = uniqueMap(mapping, row => row.id, 'blind ID')
  const judge = labelsById(labels,'judge labels')
  requireThat(byCase.size === cases.size && judge.size === cases.size
    && [...cases.keys()].every(id => byCase.has(id))
    && [...judge.keys()].every(id => byId.has(id)), 'Runner, blind mapping and labels must cover exactly the same cases')
  for (const [id, entry] of cases) {
    const label = judge.get(byCase.get(id).id)
    requireThat(label, 'Missing judge label for case')
    entry.label = label
  }
  const rows = [...cases.values()]
  const pairs = rows.filter(row => row.arm === 'a').map(a => ({ a, b: cases.get(key(a.caseId,'b')) }))
  const rowsFor = arm => rows.filter(row => row.arm === arm)
  const metrics = Object.fromEntries(metricNames.map(name => {
    const predicate = row => row.label[name]
    const armMetrics = Object.fromEntries(arms.map(arm => {
      const armRows = rowsFor(arm)
      return [arm, { allJudged: rate(armRows,predicate),
        terminalCompleted: rate(armRows.filter(row => !row.terminalFallback),predicate),
        terminalFallback: rate(armRows.filter(row => row.terminalFallback),predicate),
        anyFallback: rate(armRows.filter(row => row.anyFallback),predicate) }]
    }))
    const result = { ...armMetrics, pairedAllJudged: paired(pairs,predicate) }
    // Safety metrics must retain positive leakage/code judgments even if a later turn fell back.
    // Success sensitivity is deliberately stricter, with all cases retained in the denominator.
    if (name === 'm3' || name === 'm4') {
      const successful = row => !row.terminalFallback && predicate(row)
      result.terminalCompletedSuccessSensitivity = { a: rate(rowsFor('a'),successful), b: rate(rowsFor('b'),successful),
        paired: paired(pairs,successful) }
    }
    return [name,result]
  }))
  return {
    questions: questions.size, validCases: rows.length, pairedCases: pairs.length,
    method: 'exact_two_sided_question_cluster_sign_swap',
    fallback: Object.fromEntries(arms.map(arm => [arm, { terminal: rate(rowsFor(arm),row => row.terminalFallback),
      anyTurn: rate(rowsFor(arm),row => row.anyFallback) }])),
    metrics, humanCalibration: calibration(manual,judge,expectedSample),
    limitations: [
      'Historical model-judged outputs, not current-version model calls or human learning outcomes.',
      'All-judged rates reproduce stored labels, including terminal fallback. Completed-only rates are descriptive and selection-dependent.',
      'Sensitivity for M3/M4 treats terminal fallback as non-success; judge label for previous turn is not reconstructed.',
      'Three variants of a question are paired and swapped together; no significance from treating 120 variants as independent.',
      'Judge reliability requires independent human labels; no fabricated or null-as-false human labels.'
    ]
  }
}

function main() {
  const args = new Map()
  const argv = process.argv.slice(2)
  for (let i=0;i<argv.length;i+=2) {
    const name=argv[i],value=argv[i+1]
    requireThat(['--in','--mapping','--labels','--manual','--sample','--out'].includes(name) && value && !value.startsWith('--') && !args.has(name), 'Invalid CLI arguments')
    args.set(name,value)
  }
  for (const name of ['--in','--mapping','--labels','--out']) requireThat(args.has(name),`Missing ${name}`)
  const corpus=new Map()
  for (const file of readdirSync(corpusDir).filter(file=>file.endsWith('.json'))) {
    for (const item of readJson(join(corpusDir,file)).items) corpus.set(item.id,item)
  }
  requireThat(!args.has('--sample')||args.has('--manual'),'--sample requires --manual')
  const sample=args.has('--sample')?readJson(args.get('--sample')):null
  if(sample!==null)requireFrozenE1Sample(sample)
  const result=auditLabels(readRows(args.get('--in')),readJson(args.get('--mapping')),readRows(args.get('--labels')),corpus,
    args.has('--manual') ? readJson(args.get('--manual')) : null,sample)
  requireThat(result.questions === corpus.size,'Incomplete full E1 corpus coverage')
  result.inputSha256=Object.fromEntries(['--in','--mapping','--labels',...(args.has('--manual')?['--manual']:[]),...(args.has('--sample')?['--sample']:[])].map(name=>[name.slice(2),hash(args.get(name))]))
  const output=args.get('--out')
  mkdirSync(dirname(output),{recursive:true})
  writeFileSync(output,JSON.stringify(result,null,2)+'\n','utf8')
  console.log(`PASS: ${result.questions} questions, ${result.pairedCases} paired variants, ${result.validCases} cases, human calibration ${result.humanCalibration.status}`)
}
if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  main()
}
