#!/usr/bin/env node
/** Local E2 scheduling rehearsal only. No execution adapter, network, model, DB or experiment outcomes. */
import { createHash } from 'node:crypto'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { describeContract, analyzeDataset } from './experiment-group-check.mjs'

const SEED = 20261130
const TAG = 'e2-local-rehearsal-v1'
const sha = value => createHash('sha256').update(JSON.stringify(value)).digest('hex')
const scoped = (kind, ...identity) => kind + ':' + sha([TAG, SEED, ...identity])
const fields = ['classification', 'ordinal', 'group', 'itemId', 'variant', 'turn', 'scopeId', 'requestKey', 'status']

function rng() {
  let state = SEED >>> 0
  return () => ((state = (Math.imul(state, 1664525) + 1013904223) >>> 0) / 4294967296)
}
function shuffled(values, random) {
  const out = [...values]
  for (let i = out.length - 1; i > 0; i--) {
    const j = Math.floor(random() * (i + 1))
    ;[out[i], out[j]] = [out[j], out[i]]
  }
  return out
}

/** Fixed full corpus; group labels only organize synthetic-local scopes, not policy configurations. */
export function makeLocalPlan() {
  const contract = describeContract('e2-main')
  const random = rng()
  const blocks = shuffled(contract.items.flatMap(({ itemId }) =>
    Object.keys(contract.variants).map(variant => ({ itemId, variant }))), random)
  const cases = []
  const requests = []
  for (const { itemId, variant } of blocks) {
    for (const group of shuffled(contract.groups, random)) {
      const scopeId = scoped('scope', group, itemId, variant)
      const identity = { group, itemId, variant, scopeId }
      cases.push(identity)
      // All turns of this synthetic case stay adjacent and in order.
      for (let turn = 1; turn <= contract.variants[variant]; turn++) {
        requests.push({ classification: 'offline_fixture', ordinal: requests.length + 1,
          ...identity, turn, requestKey: scoped('request', group, itemId, variant, turn) })
      }
    }
  }
  return {
    classification: 'offline_fixture', seed: SEED, corpusSha256: contract.corpusSha256,
    planSha256: sha({ seed: SEED, corpusSha256: contract.corpusSha256, cases, requests }),
    cases, requests,
  }
}

/**
 * Verify a journal against the independently rebuilt schedule. Only a contiguous committed prefix
 * is accepted, so a lost/changed/duplicated entry is not silently skipped during rehearsal.
 */
export function verifyJournalPrefix(journal) {
  if (!Array.isArray(journal)) throw new Error('Journal must be an array')
  const plan = makeLocalPlan()
  if (journal.length > plan.requests.length) throw new Error('Journal exceeds plan')
  const requestIds = new Set()
  for (const [i, row] of journal.entries()) {
    if (!row || typeof row !== 'object' || Array.isArray(row) ||
        Object.keys(row).length !== fields.length || !fields.every(k => Object.hasOwn(row, k))) {
      throw new Error('Invalid offline journal row at ' + i)
    }
    const expected = plan.requests[i]
    if (Object.keys(expected).some(key => row[key] !== expected[key])) {
      throw new Error('Journal differs from frozen schedule at ordinal ' + expected.ordinal)
    }
    if (!['completed', 'fallback'].includes(row.status)) throw new Error('Unresolved local journal row at ' + i)
    if (requestIds.has(row.requestKey)) throw new Error('Duplicate request key at ' + i)
    requestIds.add(row.requestKey)
  }
  return { classification: 'offline_fixture', committed: journal.length, total: plan.requests.length,
    complete: journal.length === plan.requests.length, planSha256: plan.planSha256,
    next: plan.requests[journal.length] ?? null }
}

/** A zero-network QA rehearsal, explicitly not a backend run or labels from an actual reviewer. */
export function selfTest() {
  const plan = makeLocalPlan()
  const syntheticJournal = plan.requests.map(request => ({ ...request, status: 'completed' }))
  const cut = 437
  const prefix = verifyJournalPrefix(syntheticJournal.slice(0, cut))
  if (prefix.committed !== cut || prefix.next?.ordinal !== cut + 1) throw new Error('Prefix resume mismatch')
  const completed = verifyJournalPrefix(syntheticJournal)
  if (!completed.complete) throw new Error('Rehearsal incomplete')
  const fixture = {
    schemaVersion: 1, mode: 'e2-main', corpusSha256: plan.corpusSha256,
    datasetKind: 'offline_fixture', labelMethod: 'offline_fixture',
    requests: syntheticJournal.map(({ group, itemId, variant, turn, status }) => ({ group, itemId, variant, turn, status })),
    caseLabels: plan.cases.map(({ group, itemId, variant }) => ({ group, itemId, variant, m1: false, m2: false, m3: true, m4: false })),
  }
  const analysis = analyzeDataset(fixture)
  if (analysis.analysisStatus !== 'fixture_only' || analysis.requests !== 1200 || analysis.cases !== 720) {
    throw new Error('Analyzer did not accept the complete rehearsal')
  }
  return { classification: 'offline_fixture', seed: SEED, planSha256: plan.planSha256,
    scopes: new Set(plan.cases.map(c => c.scopeId)).size, cases: plan.cases.length,
    requests: plan.requests.length, resumedAfter: cut, analyzerStatus: analysis.analysisStatus,
    limitations: ['Scheduling and data handoff only; no real or ablated model, no database or actual execution adapter.'] }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  try {
    if (process.argv.length !== 3 || process.argv[2] !== '--self-test') throw new Error('usage: node scripts/experiment-e2-local-plan.mjs --self-test')
    console.log(JSON.stringify(selfTest(), null, 2))
  } catch (error) {
    console.error('FAIL: ' + error.message)
    process.exitCode = 1
  }
}
