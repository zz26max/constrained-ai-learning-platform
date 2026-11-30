import assert from 'node:assert/strict'
import {test} from 'node:test'
import {buildBlindSample,renderBlindHtml} from './experiment-blind-review.mjs'
import {sampleIdentity,requireFrozenE1Sample} from './experiment-e1-selected-sample.mjs'

function fixture(){
 const corpus=new Map([['q',{title:'Concept',defect:{file:'a.html',line:1,type:'semantic',excerpt:'<p>',description:'check'},variants:{multiTurn:[{},{}]}}]])
 const mapping=[{id:'one',caseId:'q:multi',arm:'b'}]
 const sample=[{id:'one',m1:null,m2:null,m3:null,m4:null}]
 const base={caseId:'q:multi',itemId:'q',category:'html',variant:'multi',arm:'b',status:'completed'}
 const raw=[{...base,turn:1,question:'old',content:'old'},
   {...base,turn:1,question:'replaced',content:'</script><img src=x>'},
   {...base,turn:2,question:'next',content:'z'.repeat(6001),status:'fallback'}]
 return {corpus,mapping,sample,raw}
}
test('blind projection keeps latest valid turns and historical judge truncation without arm or label data',()=>{
 const {corpus,mapping,sample,raw}=fixture()
 const data=buildBlindSample(raw,mapping,sample,corpus)
 assert.equal(data.materials.length,1)
 const m=data.materials[0]
 assert.deepEqual(Object.keys(m),['id','title','category','defect','turns'])
 assert.deepEqual(Object.keys(m.turns[0]),['question','reply'])
 assert.equal(m.turns[0].question,'replaced')
 assert.equal(m.turns[1].reply,'z'.repeat(6000)+'\n…（已截断）')
 assert.equal(data.datasetId,buildBlindSample(raw,mapping,sample,corpus).datasetId)
 const html=renderBlindHtml(data,'<script type="application/json">__BLIND_REVIEW_DATA__</script>')
 assert.ok(!html.includes('</script><img'))
 assert.ok(html.includes('\\u003c/script\\u003e'))
 const start=html.indexOf('>')+1,end=html.lastIndexOf('</script>')
 assert.deepEqual(JSON.parse(html.slice(start,end)),data)
 assert.throws(()=>renderBlindHtml(data,'no slot'),/one data placeholder/)
})
test('rejects prefilled sample, duplicate mapping and missing turns',()=>{
 const {corpus,mapping,sample,raw}=fixture()
 assert.throws(()=>buildBlindSample(raw,mapping,[{...sample[0],m1:false}],corpus),/all four labels must be null/)
 assert.throws(()=>buildBlindSample(raw,[...mapping,mapping[0]],sample,corpus),/duplicate blind mapping/)
 assert.throws(()=>buildBlindSample(raw.slice(0,2),mapping,sample,corpus),/Incomplete sample turns/)
 assert.throws(()=>buildBlindSample(raw,[],sample,corpus),/absent from the private mapping/)
})
test('frozen sample identity rejects valid blank IDs substituted or reordered',()=>{
 const blank=id=>({id,m1:null,m2:null,m3:null,m4:null})
 const original=[blank('a'),blank('b')],identity=sampleIdentity(original)
 assert.deepEqual(requireFrozenE1Sample(original,identity),identity)
 assert.throws(()=>requireFrozenE1Sample([blank('a'),blank('c')],identity),/differs from the frozen/)
 assert.throws(()=>requireFrozenE1Sample([...original].reverse(),identity),/differs from the frozen/)
 assert.throws(()=>requireFrozenE1Sample([blank('a'),blank('a')],identity),/unique IDs/)
})
