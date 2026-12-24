import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {runInNewContext} from 'node:vm'
import {randomUUID} from 'node:crypto'

const code=readFileSync(new URL('../../nginx-1.18.0/html/hmdp/guide.js',import.meta.url),'utf8')
function fixture(fetch) {
  const storage=new Map([['token',randomUUID()]])
  let page
  runInNewContext(code,{
    fetch,AbortController,TextDecoder,crypto:{randomUUID},
    sessionStorage:{getItem:key=>storage.get(key),setItem:(k,v)=>storage.set(k,v),removeItem:k=>storage.delete(k)},
    Vue:function({data,methods}) { page={...data,...methods,$nextTick(){}} }
  })
  page.text='附近的餐厅'
  return {page,storage}
}

test('认证暂时不可用不清除令牌，401 清除',async()=>{
  for (const status of [503,401]) {
    const {page,storage}=fixture(async()=>new Response(null,{status}))
    await page.send()
    assert.equal(storage.has('token'),status===503)
    assert.equal(page.text,'附近的餐厅')
    assert.equal(page.busy,false)
  }
})

test('失败或中断时丢弃未提交卡片，保留已完成轮次和新输入',async()=>{
  for (const tail of ['', 'event: error\ndata: "会话中断"\n\n']) {
    const {page}=fixture(async()=>new Response('event: shop_card\ndata: {"id":17}\n\n'+tail))
    page.turns.push({done:true})
    await page.send()
    assert.equal(page.turns.length,1)
    assert.equal(page.turns[0].done,true)
    assert.equal(page.text,'附近的餐厅')
    assert.ok(page.notice)
  }
})

test('确认完成后保留当前轮次',async()=>{
  const {page}=fixture(async()=>new Response('event: text\ndata: "结果"\n\nevent: done\ndata: true\n\n'))
  await page.send()
  assert.equal(page.turns[0].answer,'结果')
  assert.equal(page.turns[0].done,true)
  assert.equal(page.text,'')
})

test('等待响应期间输入的新问题不会被清空或被原问题覆盖',async()=>{
  const {page}=fixture(async()=>{
    page.text='下一条问题'
    return new Response('')
  })
  await page.send()
  assert.equal(page.text,'下一条问题')
  assert.equal(page.turns.length,0)
})
