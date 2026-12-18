import test from 'node:test'
import assert from 'node:assert/strict'
import {createIndex} from './rules.mjs'

const base = {shopId:1,id:11,version:4,status:'PUBLISHED',validFrom:'2026-12-01',validTo:'2026-12-31',
  weekdays:'1234567',minSpend:12000,rules:'仅限堂食，不找零。需提前一天预约。'}
const fake = async texts => texts.map(t => Array.from({length:512},(_,i) => +(i===(/预约|订位/.test(t)?1:0))))

test('按店、券、版本和内容刷新；拒绝未发布的来源',async t=>{
  const index=await createIndex(fake)
  t.after(()=>index.close())
  const ask=(v,q='要提前订位吗')=>index.search(v,q)
  assert.match((await ask(base)).hits[0].text,/预约/)
  await ask({...base,shopId:2,id:12,rules:'无需预约。'})
  assert.ok((await ask(base)).hits.every(h=>!h.text.includes('无需')))
  const newer={...base,version:5,rules:'周五免预约。'}
  assert.ok((await ask(newer)).hits.every(h=>!h.text.includes('一天')))
  assert.ok((await ask({...newer,rules:'仅限外带。'})).hits.every(h=>!h.text.includes('免预约')))
  await assert.rejects(ask({...base,status:'PAUSED'}))
})

test('多券共用一次问题编码',async t=>{
  let count=0
  const index=await createIndex(async texts=>{
    count+=texts.filter(x=>x==='需要订位吗').length
    return fake(texts)
  })
  t.after(()=>index.close())
  const results=await index.searchMany([base,{...base,id:12}],'需要订位吗')
  assert.deepEqual(Object.keys(results),['11','12'])
  assert.equal(count,1)
})
