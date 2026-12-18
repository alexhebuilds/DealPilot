import {readFileSync} from 'node:fs'
import {join} from 'node:path'
import assert from 'node:assert/strict'
import {fileURLToPath} from 'node:url'

const dir = process.argv[2] ?? fileURLToPath(new URL('.',import.meta.url))
function csv(file) {
  const [header,...lines] = readFileSync(join(dir,file),'utf8').trim().split(/\r?\n/)
  const keys = header.split(',')
  return lines.map(line => {
    const values = line.split(',')
    assert.equal(values.length,keys.length)
    return Object.fromEntries(keys.map((key,i)=>[key,key==='outcome'?values[i]:Number(values[i])]))
  })
}
const key = r => [r.round,r.threads,r.workers,r.users].join('/')
const requests = Map.groupBy(csv('requests.csv'),key)
const summary = csv('summary.csv')
const groups = new Map()
const percentile = (a,p) => a.slice().sort((a,b)=>a-b)[Math.ceil(a.length*p)-1]
for (const row of summary) {
  const batch = requests.get(key(row))
  assert.ok(batch,key(row))
  requests.delete(key(row))
  assert.equal(batch.length,1000)
  assert.equal(row.requests,batch.length)
  assert.equal(new Set(batch.map(r=>r.request)).size,batch.length)
  assert.equal(new Set(batch.map(r=>r.user)).size,row.users)
  for (const outcome of ['accepted','duplicate','soldOut'])
    assert.equal(batch.filter(r=>r.outcome===outcome).length,row[outcome])
  const buyers = batch.filter(r=>r.outcome==='accepted').map(r=>r.user)
  assert.equal(new Set(buyers).size,buyers.length)
  assert.equal(row.accepted,Math.min(100,row.users))
  assert.equal(row.duplicate,1000-row.users)
  assert.equal(row.soldOut,row.users-row.accepted)
  assert.equal(row.accepted,row.orders)
  assert.equal(row.dbStock+row.orders,100)
  assert.equal(row.redisStock,row.dbStock)
  assert.equal(row.pending,0)
  assert.equal(row.p95us,percentile(batch.map(r=>r.us),.95))
  assert.equal(row.maxUs,Math.max(...batch.map(r=>r.us)))
  if (!row.round) continue
  const scenario = [row.threads,row.workers,row.users].join('/')
  if (!groups.has(scenario)) groups.set(scenario,[])
  groups.get(scenario).push({...row,batch})
}
assert.equal(requests.size,0)
assert.deepEqual([...groups.keys()].sort(),['32/1/1000','32/1/50','32/2/1000','8/1/1000'])
console.log('| 线程/消费者/用户 | 受理数 | 重复拒绝 | 售罄拒绝 | 全请求 P95 (ms) | 成功 P95 (ms) | 最慢 (ms) | 受理完成 (ms) | 全部落库确认 (ms) |')
console.log('|---|---:|---:|---:|---:|---:|---:|---:|---:|')
for (const [scenario,rows] of groups) {
  assert.deepEqual(rows.map(r=>r.round),[1,2,3])
  const all=rows.flatMap(r=>r.batch)
  const sum=k=>rows.reduce((n,r)=>n+r[k],0)
  const median=k=>percentile(rows.map(r=>r[k]),.5)
  const p95=arr=>(percentile(arr.map(r=>r.us),.95)/1000).toFixed(3)
  console.log('| '+[scenario,sum('accepted'),sum('duplicate'),sum('soldOut'),p95(all),
    p95(all.filter(r=>r.outcome==='accepted')),Math.max(...all.map(r=>r.us))/1000,
    median('admitMs'),median('drainMs')].join(' | ')+' |')
}
