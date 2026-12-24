import {readFile,writeFile} from 'node:fs/promises'
import {createIndex} from './rules.mjs'
import {encoder} from './encoder.mjs'

const folder=new URL('../../docs/evaluation/retrieval/',import.meta.url)
const suites = [
  ['GUIDE_FACTS_REPLAY','facts','facts-replay'],
  ['GUIDE_FACTS','facts','facts-results'],
  ['GUIDE_RECHECK','holdout','holdout-recheck'],
  ['GUIDE_HOLDOUT','holdout','holdout-results'],
  ['GUIDE_REPLAY','acceptance','evidence-replay'],
  ['GUIDE_ACCEPTANCE','acceptance','acceptance-results']
]
const selected=suites.filter(([flag])=>process.env[flag]==='1')
if (selected.length>1) throw Error('Select only one evaluation suite')
const [,input,output]=selected[0] || [null,'cases','results']
const data=JSON.parse(await readFile(new URL(input+'.json',folder),'utf8'))
const section=x=>typeof x==='number'?'商户规则第'+x+'条':x
const model=encoder()
const index=await createIndex(model.encode)
const rows=[]
try {
  await model.encode(['预热'])
  for (const [key,question,label] of data.cases) {
    const voucher={...data.base,...data.vouchers[key]}
    const start=performance.now()
    const row={key,question,expected:Array.isArray(label)?label.map(section):section(label)}
    if (label==='inactive') {
      const batch=await index.searchMany([voucher],question,data.today)
      row.sources=batch[voucher.id].map(h=>h.section)
    } else {
      const result=await index.search(voucher,question,undefined,data.today)
      row.lexical=result.lexical??null
      row.semantic=result.semantic
      row.hybrid=result.hybrid
      row.sources=result.hits.map(h=>h.section)
      row.filtered=row.sources[0]??null
      row.passages=result.hits.map(h=>h.text)
    }
    row.ms=Number((performance.now()-start).toFixed(2))
    rows.push(row)
  }
} finally {
  model.close()
  await index.close()
}
const single=rows.filter(r=>typeof r.expected==='string' && r.expected!=='inactive')
const missing=rows.filter(r=>r.expected===null)
const inactive=rows.filter(r=>r.expected==='inactive')
const conflicts=rows.filter(r=>Array.isArray(r.expected))
const count=(list,fn)=>list.length ? list.filter(fn).length+'/'+list.length : null
const summary={
  size:rows.length,
  methods:Object.fromEntries(['lexical','semantic','hybrid','filtered'].map(k=>[k,{
    top1:count(single,r=>r[k]===r.expected),
    unrelated:count(missing,r=>r[k]!=null),
    top1Percent:+(100*single.filter(r=>r[k]===r.expected).length/single.length).toFixed(2),
    abstainPercent:+(100*missing.filter(r=>r[k]==null).length/missing.length).toFixed(2)
  }])),
  inactiveCited:count(inactive,r=>r.sources.length>0),
  conflictCoverage:count(conflicts,r=>r.expected.every(s=>r.sources.includes(s))),
  searchP95ms:rows.filter(r=>r.expected!=='inactive').map(r=>r.ms).sort((a,b)=>a-b)[Math.ceil((rows.length-inactive.length)*0.95)-1]
}
const filename=output+'.json'
await writeFile(new URL(filename,folder),JSON.stringify({summary,rows},null,2)+'\n')
console.log(JSON.stringify(summary))
