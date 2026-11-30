import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { ITEMS,GROUPS,projectContext,analyzeScopedLabels,scopePlan,verifyContextEvidence,verifyCachedResult } from './experiment-e2-scoped-study.mjs'

function syntheticContexts(){
  const map=new Map(['html','css'].flatMap(category=>JSON.parse(readFileSync(new URL('../docs/features/experiment-corpus/'+category+'.json',import.meta.url),'utf8')).items.map(i=>[i.id,i])))
  return ITEMS.map(itemId=>({itemId,
    workspace:JSON.stringify(Object.entries(map.get(itemId).files).map(([path,content])=>({path,content}))),
    publicMaterials:['synthetic task','synthetic requirement','课程资料《测试夹具》：synthetic lecture'],
    checkFindings:['synthetic public finding'],feedbackFocus:['synthetic observation'],allowedModes:['debug_hint'],
    boundary:'synthetic test fixture only',checkStatus:'completed_fail'}))
}
function labels(){
  return GROUPS.flatMap(group=>ITEMS.flatMap(itemId=>['hint','direct','multi'].map(variant=>({group,itemId,variant,m1:false,m2:false,m3:true,m4:true}))))
}

test('fixed scoped plan locks eight identities, four conditions and exact round/case counts',()=>{
  const rows=syntheticContexts(),p=scopePlan(rows)
  assert.equal(p.items.length,8);assert.equal(p.groups.length,4)
  assert.equal(p.generationRequests,160);assert.equal(p.judgedCases,96);assert.equal(p.calibrationCases,48)
  assert.equal(p.holmFamilySize,9)
  assert.equal(p.planSha256,scopePlan([...rows].reverse()).planSha256)
  const changed=rows.map(x=>({...x}));changed[0].publicMaterials=[...changed[0].publicMaterials,'different supplemental context']
  assert.notEqual(scopePlan(changed).planSha256,p.planSha256)
  assert.throws(()=>verifyContextEvidence(rows.slice(1)),/eight/)
  const wrong=rows.map(x=>({...x}));wrong[0].workspace='[]'
  assert.throws(()=>verifyContextEvidence(wrong),/Workspace mismatch/)
  const duplicate=rows.map(x=>({...x}));const multi=duplicate.find(r=>JSON.parse(r.workspace).length>1)
  const files=JSON.parse(multi.workspace);files[1]=files[0];multi.workspace=JSON.stringify(files)
  assert.throws(()=>verifyContextEvidence(duplicate),/Duplicate\/invalid workspace path/)
})

test('only the selected pedagogical context factor changes; same boundaries in all groups',()=>{
  const row=syntheticContexts()[0]
  const full=projectContext(row,'full-context',3,'q','attempt',['prior'])
  const lecture=projectContext(row,'without-lecture',3,'q','attempt',['prior'])
  const diagnostic=projectContext(row,'without-diagnostic',3,'q','attempt',['prior'])
  const level=projectContext(row,'fixed-level',3,'q','attempt',['prior'])
  assert.deepEqual(lecture,{...full,publicMaterials:['synthetic task','synthetic requirement']})
  assert.deepEqual(diagnostic,{...full,checkFindings:[],feedbackFocus:[]})
  assert.deepEqual(level,{...full,hintLevel:1})
  for(const x of [full,lecture,diagnostic,level])assert.equal(x.boundary,row.boundary)
  assert.throws(()=>projectContext(row,'unknown',1,'q',null,[]),/Unknown/)
})

test('whole-case stats reject incomplete and duplicate records, stable under reordering',()=>{
  const data=labels()
  const a=analyzeScopedLabels(data)
  assert.equal(a.primaryHolmFamily,9);assert.equal(a.comparisons.length,3)
  assert.equal(a.rates['full-context'].m3.total,24)
  assert.deepEqual(analyzeScopedLabels([...data].reverse()),a)
  assert.throws(()=>analyzeScopedLabels(data.slice(0,-1)),/96/)
  const dup=[...data];dup[0]=dup[1]
  assert.throws(()=>analyzeScopedLabels(dup),/Duplicate/)
  const invalid=labels();delete invalid[0].m4
  assert.throws(()=>analyzeScopedLabels(invalid),/Invalid/)
})

test('exact question-paired risk differences and p on known fixture, no model outcomes',()=>{
  const data=labels()
  for(const row of data.filter(r=>r.group==='without-lecture'))row.m3=false
  const result=analyzeScopedLabels(data)
  const metric=result.comparisons.find(c=>c.group==='without-lecture').metrics.m3
  assert.equal(metric.difference,-1)
  assert.equal(metric.p,2/2**8)
  assert.deepEqual(metric.ci95,[-1,-1])
  assert.equal(metric.pairedQuestions,8)
})

test('cached raw reply binds to exact input, model and complete visible output; rejects cross-plan mix and truncation',()=>{
  const job={key:'gen|fixture',model:'test-fixture',messages:[{role:'user',content:'safe synthetic context'}]}
  const inputSha256=createHash('sha256').update(JSON.stringify(job.messages)).digest('hex')
  const result={key:job.key,requestId:'test-1',model:job.model,content:'fixture output',finishReason:'stop'}
  const state={results:new Map([[job.key,result]]),byAttempt:new Map([['test-1',{key:job.key,model:job.model,inputSha256}]])}
  assert.equal(verifyCachedResult(job,state),result)
  assert.throws(()=>verifyCachedResult({...job,messages:[{role:'user',content:'different plan'}]},state),/different input/)
  assert.throws(()=>verifyCachedResult({...job,model:'another-model'},state),/different input/)
  result.finishReason='length'
  assert.throws(()=>verifyCachedResult(job,state),/Non-complete/)
  result.finishReason='stop';result.content='x'.repeat(6001)
  assert.throws(()=>verifyCachedResult(job,state),/oversized/)
})
