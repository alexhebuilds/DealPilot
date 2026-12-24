import test from 'node:test'
import assert from 'node:assert/strict'
import {createIndex} from './rules.mjs'
import {toolRanker} from './tool-routing.mjs'

test('工具向量缓存描述，低置信度不强选',async ()=>{
  let encoded=0
  const rank=toolRanker(async texts=>{
    encoded+=texts.length
    return texts.map(t=>t==='未知'?[0,0]:t.includes('店')?[1,0]:[0,1])
  })
  const tools={search:'店名',quote:'算价'}
  assert.equal((await rank(tools,'找店')).tool,'search')
  assert.equal((await rank(tools,'未知')).tool,'')
  assert.equal(encoded,4)
})

const base = {shopId:1,id:11,version:4,status:'PUBLISHED',validFrom:'2026-12-01',validTo:'2099-12-31',
  weekdays:'1234567',minSpend:12000,rules:'仅限堂食，不找零。需提前一天预约。'}
const fake = async texts => texts.map(t => Array.from({length:512},(_,i) => +(i===(/预约|订位/.test(t)?1:0))))

test('细分问题需要对应证据，不能用相似主题代替',async t=>{
  const index=await createIndex(fake)
  t.after(()=>index.close())
  const generic={...base,rules:'需电话预约。可用支付宝付款。停车免费。会员折扣不可叠加。收服务费。'}
  const precise={...base,id:12,rules:'预约热线：0000-00000000。微信支付暂不支持。设有充电车位。可用积分。茶位费每位五元。提供Wi-Fi。免消毒费。'}
  for(const [question,expected] of [
    ['订座电话是多少','预约热线'],['能用微信付款吗','微信支付'],['有充电车位吗','充电车位'],
    ['会员积分抵现吗','积分'],['茶位费怎么算','茶位费'],['有无线网吗','Wi-Fi'],['餐具消毒费多少','消毒费']
  ]) {
    const found=await index.searchMany([generic,precise],question)
    assert.deepEqual(found[11],[],question)
    assert.equal(found[12].length,1,question)
    assert.ok(found[12][0].text.includes(expected),question)
  }
  assert.equal((await index.searchMany([generic],'需要电话预约吗'))[11][0].text,'需电话预约')
})

test('需要数值、时段或适用对象时，不拼接无关事实',async t=>{
  const index=await createIndex(fake)
  t.after(()=>index.close())
  const pairs=[
    ['外送费收多少钱','外送另收费，餐具费2元','配送费每单6元'],
    ['开瓶费具体多少元','加收开瓶费，茶位费8元','开瓶费每瓶二十元'],
    ['开瓶费多少钱','满200元需另付开瓶费','开瓶费每瓶12.5元'],
    ['消毒费怎么算','餐具费每位2元','不收取消毒费'],
    ['服务费怎么算','有服务费，满100元可用','服务费按账单的10%收取'],
    ['开瓶费多少钱','收取开瓶费','免收开瓶费'],
    ['包厢最低消费是多少','包间可以使用此券','雅间低消500元'],
    ['有包厢最低消费吗','包间需预订','包间没有最低消费'],
    ['大厅有服务费吗','包间服务费另算','散台不收服务费'],
    ['雅间服务费是多少','大厅服务费8元','包厢服务费每桌十元'],
    ['客人能寄存多久','现场提供寄存','寄存行李最多三天'],
    ['WiFi名称是什么','无线网密码问店员','店内无线网络名称见桌牌'],
    ['周末订座电话有人接吗','订座电话见店内告示','客服热线仅限工作日接听'],
    ['停车费能减免吗','入场自行停车','泊车凭票可减免'],
    ['订餐热线几点有人接','订餐热线见门口，餐厅10点开门','电话接听时间为09:00至17:00'],
    ['客服电话服务时间','客服热线见公告','客服热线全天接听'],
    ['客用无线网密码是什么','用餐可以连接Wi-Fi','无线网密码请向前台索取'],
    ['能刷银行卡结账吗','支持微信支付','仅可刷银行卡'],
    ['停车免费多长时间','停车免费，每人限时用餐两小时','泊车免费九十分钟']
  ]
  for(const [question,negative,positive] of pairs) {
    const results=await index.searchMany([{...base,rules:negative},{...base,id:12,rules:positive}],question)
    assert.deepEqual(results[11],[],question)
    assert.deepEqual(results[12].map(h=>h.text),[positive],question)
  }
})

test('无相关主题时不引用；明确否定仍是证据',async t=>{
  const index=await createIndex(fake)
  t.after(()=>index.close())
  const batch=await index.searchMany([base,{...base,id:12,rules:'不提供停车位。无需预约。'}],'可以停车吗')
  assert.deepEqual(batch[11],[])
  assert.deepEqual(batch[12],[{section:'商户规则第1条',text:'不提供停车位'}])
  const mixed=await index.searchMany([base],'需要预约吗，有停车位吗')
  assert.deepEqual(mixed[11].map(h=>h.text),['需提前一天预约'])
  const family={...base,id:13,rules:'身高不足一米免单。晚上九点打烊。'}
  for (const [question,expected] of [['小孩收费吗','身高不足一米免单'],['几点关门','晚上九点打烊']]) {
    const found=await index.searchMany([base,family],question)
    assert.deepEqual(found[11],[])
    assert.deepEqual(found[13].map(h=>h.text),[expected])
  }
})

test('失效券不影响同批有效券，核销截止日当天仍有效',async t=>{
  const index=await createIndex(fake)
  t.after(()=>index.close())
  const result=await index.searchMany([{...base,status:'PAUSED'}, {...base,id:12,validTo:'2026-12-22'},
    {...base,id:13,validTo:'2026-12-23'}],'要预约吗','2026-12-23')
  assert.deepEqual(result[11],[])
  assert.deepEqual(result[12],[])
  assert.equal(result[13].length,1)
})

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
