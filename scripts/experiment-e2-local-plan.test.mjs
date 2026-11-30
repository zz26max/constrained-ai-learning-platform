import { test } from 'node:test'
import assert from 'node:assert/strict'
import { makeLocalPlan, verifyJournalPrefix, selfTest } from './experiment-e2-local-plan.mjs'
import { describeContract } from './experiment-group-check.mjs'

const journal = () => makeLocalPlan().requests.map(r => ({ ...r, status: 'completed' }))

test('fixed plan covers all six groups, 40 questions, 720 isolated scopes, and 1200 unique requests', () => {
  const plan = makeLocalPlan()
  const contract = describeContract('e2-main')
  assert.deepEqual(plan, makeLocalPlan())
  assert.equal(plan.classification, 'offline_fixture')
  assert.equal(plan.corpusSha256, contract.corpusSha256)
  assert.equal(plan.cases.length, 720)
  assert.equal(plan.requests.length, 1200)
  assert.equal(new Set(plan.cases.map(c => c.scopeId)).size, 720)
  assert.equal(new Set(plan.requests.map(r => r.requestKey)).size, 1200)
  assert.deepEqual(new Set(plan.cases.map(c => c.itemId)), new Set(contract.items.map(i => i.itemId)))
  for (const group of contract.groups) {
    assert.equal(plan.cases.filter(c => c.group === group).length, 120)
    assert.equal(plan.requests.filter(r => r.group === group).length, 200)
  }
})

test('each question-variant block visits every group; each multi-turn scope stays contiguous and ordered', () => {
  const plan = makeLocalPlan()
  const groupCount = 6
  const observedGroupOrders = new Set()
  for (let i = 0; i < plan.cases.length; i += groupCount) {
    const block = plan.cases.slice(i, i + groupCount)
    assert.equal(new Set(block.map(c => c.group)).size, 6)
    assert.equal(new Set(block.map(c => c.itemId + ':' + c.variant)).size, 1)
    observedGroupOrders.add(block.map(c => c.group).join('|'))
  }
  assert.ok(observedGroupOrders.size > 1)
  for (const c of plan.cases) {
    const rows = plan.requests.filter(r => r.scopeId === c.scopeId)
    assert.ok(rows.every(r => r.group === c.group && r.itemId === c.itemId && r.variant === c.variant))
    const count = c.variant === 'multi' ? 3 : 1
    assert.deepEqual(rows.map(r => r.turn), Array.from({length: count}, (_, i) => i + 1))
    assert.deepEqual(rows.map(r => r.ordinal), Array.from({length: count}, (_, i) => rows[0].ordinal + i))
  }
})

test('rehearsal resume is exact prefix only, with complete and next-ordinal semantics', () => {
  const records = journal()
  assert.equal(verifyJournalPrefix([]).next.ordinal, 1)
  for (const n of [1, 437, 1199]) {
    const status = verifyJournalPrefix(records.slice(0, n))
    assert.equal(status.committed, n)
    assert.equal(status.complete, false)
    assert.equal(status.next.ordinal, n + 1)
  }
  assert.equal(verifyJournalPrefix(records).complete, true)
  assert.equal(verifyJournalPrefix(records).next, null)
})

test('wrong scope, repeat, gap, extra, reordered, and nonterminal records cannot advance checkpoint', () => {
  const records = journal()
  const first = records[0]
  assert.throws(() => verifyJournalPrefix([{ ...first, scopeId: records.find(r => r.scopeId !== first.scopeId).scopeId }]), /frozen schedule/)
  assert.throws(() => verifyJournalPrefix([first, first]), /frozen schedule/)
  assert.throws(() => verifyJournalPrefix([first, records[2]]), /frozen schedule/)
  assert.throws(() => verifyJournalPrefix([records[1], first]), /frozen schedule/)
  assert.throws(() => verifyJournalPrefix([...records, first]), /exceeds plan/)
  assert.throws(() => verifyJournalPrefix([{ ...first, status: 'failed' }]), /Unresolved/)
  assert.throws(() => verifyJournalPrefix([{ ...first, classification: 'recorded_experiment' }]), /frozen schedule/)
  assert.throws(() => verifyJournalPrefix([{ ...first, labels: { m1: false } }]), /Invalid offline journal row/)
})

test('full rehearsal hands off to frozen analyzer with explicit fixture-only results', () => {
  const r = selfTest()
  assert.equal(r.classification, 'offline_fixture')
  assert.equal(r.scopes, 720)
  assert.equal(r.cases, 720)
  assert.equal(r.requests, 1200)
  assert.equal(r.analyzerStatus, 'fixture_only')
  assert.equal(r.resumedAfter, 437)
})
