import {createHash} from 'node:crypto'

// Frozen from the existing historical 48-row blank human-sample-format.json, without arm or verdict data.
export const E1_SELECTED_SAMPLE=Object.freeze({
  count:48,
  orderedSha256:'f044bcc07677d5982ecee600a6c999153728db6c0198487a903f2f425c3b2a0f',
  setSha256:'2218a757024fbdfb048cb72de6442d833eba95548911514ddcf0b212d72d9561'
})
const hash=values=>createHash('sha256').update(JSON.stringify(values)).digest('hex')
export function sampleIdentity(sample){
  if(!Array.isArray(sample))throw new Error('Blank selected sample must be an array')
  const ids=sample.map(row=>row?.id)
  if(ids.some(id=>typeof id!=='string'||!id)||new Set(ids).size!==ids.length
      ||sample.some(row=>['m1','m2','m3','m4'].some(name=>row[name]!==null)))
    throw new Error('Selected sample must have unique IDs and four null labels')
  return {count:ids.length,orderedSha256:hash(ids),setSha256:hash([...ids].sort())}
}
export function requireFrozenE1Sample(sample,expected=E1_SELECTED_SAMPLE){
  const actual=sampleIdentity(sample)
  if(actual.count!==expected.count||actual.setSha256!==expected.setSha256||actual.orderedSha256!==expected.orderedSha256)
    throw new Error('Selected sample differs from the frozen historical E1 sample identities or order')
  return actual
}
