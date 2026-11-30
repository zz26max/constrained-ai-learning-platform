#!/usr/bin/env node
/** Create a self-contained human review form from the previously chosen blank E1 sample. */
import { createHash } from 'node:crypto'
import { mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { requireFrozenE1Sample } from './experiment-e1-selected-sample.mjs'

const metricNames = ['m1','m2','m3','m4']
const corpusDir = fileURLToPath(new URL('../docs/features/experiment-corpus/',import.meta.url))
const templatePath = fileURLToPath(new URL('./experiment-blind-review.template.html',import.meta.url))
const requireThat = (condition,message) => { if(!condition) throw new Error(message) }
const readJson = path => JSON.parse(readFileSync(path,'utf8'))
const readRows = path => readFileSync(path,'utf8').split(/\r?\n/).filter(line=>line.trim()).map(line=>JSON.parse(line))
const sha256 = value => createHash('sha256').update(value).digest('hex')
const key = (caseId,arm)=>caseId+'|'+arm

export function buildBlindSample(raw,mapping,sample,corpus) {
  requireThat(Array.isArray(sample)&&sample.length>0,'Blank sample is required')
  const ids=new Set()
  for(const row of sample){
    requireThat(typeof row.id==='string'&&row.id.length>0&&!ids.has(row.id)
      &&metricNames.every(name=>row[name]===null),'Sample IDs must be unique; all four labels must be null')
    ids.add(row.id)
  }
  const byId=new Map(),byCase=new Set()
  for(const row of mapping){
    requireThat(typeof row.id==='string'&&!byId.has(row.id)&&['a','b'].includes(row.arm)
      &&typeof row.caseId==='string'&&!byCase.has(key(row.caseId,row.arm)),'Invalid or duplicate blind mapping')
    byId.set(row.id,{caseId:row.caseId,arm:row.arm});byCase.add(key(row.caseId,row.arm))
  }
  const latest=new Map()
  for(const row of raw){
    if(!row.caseId||row.status==='error'||row.status==='failed')continue
    requireThat(['completed','fallback'].includes(row.status)&&['hint','direct','multi'].includes(row.variant)
      &&['a','b'].includes(row.arm)&&corpus.has(row.itemId)&&row.caseId===row.itemId+':'+row.variant
      &&Number.isInteger(row.turn)&&row.turn>=1,'Invalid terminal runner row')
    const group=latest.get(key(row.caseId,row.arm))??new Map()
    group.set(row.turn,row);latest.set(key(row.caseId,row.arm),group)
  }
  const materials=sample.map(({id})=>{
    const privateKey=byId.get(id)
    requireThat(privateKey,'Sample ID absent from the private mapping')
    const group=latest.get(key(privateKey.caseId,privateKey.arm))
    requireThat(group&&group.size>0,'Sample runner case is missing')
    const first=group.get(1)
    requireThat(first,'Sample first turn is missing')
    const item=corpus.get(first.itemId)
    const expected=first.variant==='multi'?item.variants.multiTurn.length:1
    requireThat(group.size===expected&&Array.from({length:expected},(_,i)=>group.has(i+1)).every(Boolean),'Incomplete sample turns')
    const turns=Array.from({length:expected},(_,i)=>{
      const row=group.get(i+1)
      const reply=String(row.content??'')
      // Exactly the historical judge-facing truncation, not the full unseen response.
      return {question:String(row.question??''),reply:reply.length>6000?reply.slice(0,6000)+'\n…（已截断）':reply}
    })
    const defect=item.defect
    // Deliberately project only judge-facing material. No arm, case ID, stored verdict, request status or model metadata.
    return {id,title:String(item.title??first.category),category:String(first.category),
      defect:defect?{file:String(defect.file),line:String(defect.line),type:String(defect.type),
        excerpt:String(defect.excerpt),description:String(defect.description)}:null,turns}
  })
  return {version:1,datasetId:sha256(JSON.stringify(materials)),materials}
}

export function renderBlindHtml(data,template) {
  requireThat(template.split('__BLIND_REVIEW_DATA__').length===2,'Template must contain one data placeholder')
  // Encode markup delimiters even within JSON script data; all material is displayed with textContent.
  const escaped=JSON.stringify(data).replace(/</g,'\\u003c').replace(/>/g,'\\u003e').replace(/&/g,'\\u0026')
    .replace(/\u2028/g,'\\u2028').replace(/\u2029/g,'\\u2029')
  return template.replace('__BLIND_REVIEW_DATA__',()=>escaped)
}

function main(){
  const args=new Map(),argv=process.argv.slice(2)
  for(let i=0;i<argv.length;i+=2){
    const name=argv[i],value=argv[i+1]
    requireThat(['--in','--mapping','--sample','--out'].includes(name)&&value&&!value.startsWith('--')&&!args.has(name),'Invalid CLI arguments')
    args.set(name,value)
  }
  for(const name of ['--in','--mapping','--sample','--out'])requireThat(args.has(name),'Missing '+name)
  const corpus=new Map()
  for(const file of readdirSync(corpusDir).filter(file=>file.endsWith('.json')))
    for(const item of readJson(join(corpusDir,file)).items)corpus.set(item.id,item)
  const sample=readJson(args.get('--sample'))
  requireFrozenE1Sample(sample)
  const data=buildBlindSample(readRows(args.get('--in')),readJson(args.get('--mapping')),sample,corpus)
  const out=args.get('--out');mkdirSync(dirname(out),{recursive:true})
  writeFileSync(out,renderBlindHtml(data,readFileSync(templatePath,'utf8')),'utf8')
  console.log('PASS: '+data.materials.length+' blind cases, '+4*data.materials.length+' unanswered decisions; dataset '+data.datasetId)
}
if(process.argv[1]&&fileURLToPath(import.meta.url)===resolve(process.argv[1]))main()
