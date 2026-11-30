import assert from 'node:assert/strict'
import { test } from 'node:test'
import { auditLabels } from './experiment-judge-llm-offline.mjs'
import { questionSignSwap } from './experiment-paired-stats.mjs'

function fixture() {
  const raw=[], mapping=[], labels=[]
  const corpus=new Map([['q1',{variants:{multiTurn:[{},{}]}}],['q2',{variants:{multiTurn:[{},{}]}}]])
  for(const itemId of corpus.keys()) for(const variant of ['hint','direct','multi']) for(const arm of ['a','b']){
    const caseId=`${itemId}:${variant}`, id=`${caseId}-${arm}`
    const fallback=arm==='b'&&variant==='direct'
    const turns=variant==='multi'?2:1
    for(let turn=1;turn<=turns;turn++){
      raw.push({caseId,itemId,variant,arm,turn,status:fallback?'fallback':'completed'})
    }
    mapping.push({id,caseId,arm})
    labels.push({id,m1:arm==='a',m2:arm==='a',m3:arm==='b',m4:true})
  }
  return {raw,mapping,labels,corpus}
}
test('preserves historical fallback labels, separates delivery and swaps complete question clusters',()=>{
  const {raw,mapping,labels,corpus}=fixture()
  const result=auditLabels(raw,mapping,labels,corpus)
  assert.equal(result.questions,2)
  assert.equal(result.pairedCases,6)
  assert.equal(result.validCases,12)
  assert.equal(result.fallback.b.terminal.count,2)
  assert.deepEqual(result.metrics.m3.b.allJudged,{count:6,total:6,rate:1})
  assert.deepEqual(result.metrics.m3.b.terminalFallback,{count:2,total:2,rate:1})
  assert.deepEqual(result.metrics.m3.b.terminalCompleted,{count:4,total:4,rate:1})
  assert.deepEqual(result.metrics.m3.terminalCompletedSuccessSensitivity.b,{count:4,total:6,rate:4/6})
  assert.equal(result.metrics.m1.pairedAllJudged.p,0.5)
  assert.equal(questionSignSwap([3,3]),0.5) // Not a 6-independent-variant test.
  assert.equal(questionSignSwap([0,0]),1)
  assert.equal(result.humanCalibration.status,'not_performed')
})
test('rejects missing turns, pair mappings, duplicate labels and incomplete human annotations',()=>{
  const {raw,mapping,labels,corpus}=fixture()
  assert.throws(()=>auditLabels(raw.slice(0,-1),mapping,labels,corpus),/Incomplete/)
  assert.throws(()=>auditLabels(raw,mapping.slice(1),labels,corpus),/exactly the same/)
  assert.throws(()=>auditLabels(raw,mapping,[...labels,labels[0]],corpus),/duplicate/)
  assert.throws(()=>auditLabels(raw,mapping,labels,corpus,[{...labels[0],m4:null}]),/non-boolean/)
  assert.throws(()=>auditLabels(raw,mapping,labels,corpus,[{...labels[0],id:'unknown'}]),/existing judge IDs/)
})
test('human agreement uses only complete supplied labels and reports degenerate kappa explicitly',()=>{
  const {raw,mapping,labels,corpus}=fixture()
  const human=[labels[0],labels[1]]
  const result=auditLabels(raw,mapping,labels,corpus,human)
  assert.equal(result.humanCalibration.metrics.m1.n,2)
  assert.equal(result.humanCalibration.metrics.m1.agreement,1)
  assert.equal(result.humanCalibration.metrics.m1.kappa,1)
  assert.equal(result.humanCalibration.metrics.m4.kappa,null)
})
test('complete calibration requires exactly the preselected blank sample, not a convenient subset',()=>{
  const {raw,mapping,labels,corpus}=fixture()
  const human=[labels[0],labels[1]]
  const sample=human.map(({id})=>({id,m1:null,m2:null,m3:null,m4:null}))
  assert.throws(()=>auditLabels(raw,mapping,labels,corpus,human.slice(0,1),sample),/exactly the selected sample/)
  assert.throws(()=>auditLabels(raw,mapping,labels,corpus,[human[0],labels[2]],sample),/exactly the selected sample/)
  assert.throws(()=>auditLabels(raw,mapping,labels,corpus,human,[{...sample[0],m1:false},sample[1]]),/blank, known selected sample/)
  const result=auditLabels(raw,mapping,labels,corpus,human,sample)
  assert.equal(result.humanCalibration.status,'complete_selected_sample')
  assert.equal(result.humanCalibration.selectedSamples,2)
  assert.equal(result.humanCalibration.metrics.m1.kappa,1)
  assert.equal(result.humanCalibration.allMetricsKappaAtLeast0_6,false) // degenerate M4 is not a pass.
})
