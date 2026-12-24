import {PGlite} from '@electric-sql/pglite'
import {vector} from '@electric-sql/pglite-pgvector'
import {createHash} from 'node:crypto'

function clauses(v) {
  const days = [...v.weekdays].map(d=>'周'+'一二三四五六日'[d-1])
  const rules = (v.rules || '').split(/[。；;\n]+/u).map(s=>s.trim()).filter(Boolean)
  return [
    ['使用日期', v.validFrom+' 至 '+v.validTo+' 可核销'],
    ['适用星期',days.join('、')+'可用'],
    ['最低消费','满'+(v.minSpend/100).toFixed(2)+'元可用'],
    ['限购与叠加','每人限一张，不可叠加'],
    ...rules.map((s,i)=>['商户规则第'+(i+1)+'条',s])
  ].map(([section,text])=>({section,text}))
}

function terms(s) {
  const words = s.toLowerCase().match(/[a-z0-9]+|[\u4e00-\u9fff]+/g) || []
  return [...new Set(words.flatMap(w => w.length<2 || /^[a-z0-9]/.test(w) ? [w] :
    Array.from({length:w.length-1},(_,i)=>w.slice(i,i+2))))]
}

function rewrite(q) {
  return q.replaceAll('周末','周六 周日').replaceAll('星期天','周日')
    .replace(/外卖|外带|带走|打包/g,'堂食 外带').replace(/同时用|一起用|两张/g,'叠加')
    .replace(/门槛|多少起|满多少/g,'最低消费').replace(/到期|有效期|截止/g,'使用日期')
}

// Only constrain recognized topics. An unfamiliar paraphrase still gets semantic search.
const topics = [
  /支付|付款|付钱|结账/, /电话|热线|联系方式|联系号码/, /充电桩|充电车位/,
  /营业时间|开始营业|开门|关门|打烊|营业时段|几点营业/, /小朋友|儿童|小孩|宝宝|身高/,
  /停车|车位|泊车/, /包间|包厢|雅间/, /退款|退钱|退券|退费/,
  /预约|订位|预订|订座|预定/, /发票|开票/, /宠物|带狗|带猫/,
  /节假日|节日|假期|春节|国庆|元旦/, /酒水|饮料|饮品/,
  /堂食|外卖|外带|打包|带走/, /找零|找回零钱/,
  /最低消费|门槛|满多少|多少起|满\d+元/, /叠加|同时用|一起用|两张/,
  /使用日期|到期|有效期|截止/, /周末|星期[一二三四五六日天]|周[一二三四五六日天]|适用星期/
]

// A specific fact needs direct evidence. In particular, a booking requirement
// is not a phone number, and an ordinary space is not a charging space.
const details = [
  [/预约电话|预订电话|订座电话|订位电话|电话号码|联系电话|热线|电话.{0,4}(多少|几号|是什么)/,
    /(?:电话|预约|预订|订座|订位|热线|联系).{0,10}(?:\d[\d -]{5,}\d|未公布|不提供)/],
  [/微信(?:支付|付款|付钱|结账|扫码|能用|可以用)|用微信/,/微信/],
  [/支付宝/,/支付宝/], [/现金/,/现金/], [/积分/,/积分/],
  [/银行卡|刷卡|银联/,/银行卡|刷卡|银联/],
  [/无线网|wi[- ]?fi|无线网络/i,/无线网|wi[- ]?fi/i],
  [/充电桩|充电车位|充电停车/,/充电桩|充电车位|车位.{0,6}充电/],
  [/儿童椅|宝宝椅|儿童座椅|小孩.{0,4}座椅/,/儿童椅|宝宝椅|儿童座椅|小孩.{0,4}座椅/],
  [/纸质发票/,/纸质|纸票/], [/电子发票/,/电子发票|电子票/]
]

const costs = [
  /开瓶费|开酒费/, /茶位费|茶水费/, /餐具费/, /消毒费/, /服务费/,
  /外送费|配送费|送餐费|外卖费|运费/, /停车费|泊车费/, /包厢费|包间费|雅间费/
]
const amount = /[\d零一二两三四五六七八九十百千万]+(?:\.\d+)?\s*(?:元|块|%|％)|百分之[零一二三四五六七八九十百\d]+|免费|免收|不收|无需支付/
const duration = /[\d零一二两三四五六七八九十百半]+\s*(?:个?小时|分钟|钟头)|不限时|全天/
const clock = /(?:\d{1,2}[:：]\d{2}|[\d零一二两三四五六七八九十]+[点时]|全天|昼夜|随时接听)/
const room = /包厢|包间|雅间/
const hall = /大厅|大堂|散台|散座/
const minimum = /最低消费|低消|最低餐标|消费门槛/
const phone = /电话|热线|客服|接听/
const wifi = /无线网|wi[- ]?fi/i
const parking = /停车|车位|泊车|免费停|停放/

// Keep the requested attribute and its subject together, within one subclause.
function factCheck(part) {
  const asksAmount=/多少|怎么算|怎么收费|收费标准|价格|费率|几元|几块/.test(part)
  const area=[room,hall].find(pattern=>pattern.test(part))
  if (area && minimum.test(part))
    return [area,minimum,...(asksAmount ? [/没有最低消费|无低消|无最低消费|不设低消|不设最低消费|[\d一二两三四五六七八九十百千]+元/] : [])]
  if (wifi.test(part) && /名称|名字|叫什|ssid/i.test(part))
    return [wifi,/名称|名字|名为|ssid/i]
  if (wifi.test(part) && /密码|口令|密钥/.test(part))
    return [wifi,/密码|口令|密钥|无需认证|免密|开放网络/]
  if (phone.test(part) && /几点|接听时间|服务时间|什么时候|时段|何时/.test(part))
    return [phone,clock]
  if (phone.test(part) && /周[一二三四五六日天末]|星期|工作日|节假日/.test(part))
    return [phone,/周[一二三四五六日天末]|星期|工作日|节假日|每天|每日/]
  if (/寄存|存包|行李/.test(part) && /多久|几天|多长时间|多少天/.test(part))
    return [/寄存|存包|行李/,/[\d零一二两三四五六七八九十百半]+(?:天|日|小时|分钟)|不限时|当天/]
  if (parking.test(part) && /多久|多长时间|几小时|几个小时|多少分钟|多长时/.test(part))
    return [parking,duration]
  if (parking.test(part) && /减免|抵扣/.test(part) && !asksAmount)
    return [parking,/减免|抵扣|免收|免费/]
  const cost=costs.find(pattern=>pattern.test(part))
  if (cost && asksAmount) return text=>{
    if (area && !area.test(text)) return false
    const match=cost.exec(text)
    if (!match) return false
    const before=text.slice(0,match.index)
    const after=text.slice(match.index+match[0].length)
    if (/(?:免收?|不收取?|无需支付|不另收)$/.test(before)) return true
    // Do not borrow a price from a second fee or a minimum-spend condition.
    const price=after.split(/满\d|最低消费|另收|另加|以及|和|及|另计|另算/)[0]
    return amount.test(price) && !costs.some(other=>other!==cost && other.test(price))
  }
  if (cost) return area ? [area,cost] : [cost]
  return null
}

function evidenceFor(question) {
  const checks=[]
  for (const part of question.split(/[，,。？?；;\n]|以及|还有/)) {
    const facts=factCheck(part)
    if (facts) {
      const supports=typeof facts==='function' ? facts : fragment=>facts.every(pattern=>pattern.test(fragment))
      checks.push(text=>text.split(/[，,]/).some(supports))
      continue
    }
    const specific=details.filter(([intent])=>intent.test(part)).map(([,fact])=>fact)
    const patterns=specific.length ? specific : topics.filter(pattern=>pattern.test(part))
    for (const pattern of patterns) checks.push(text=>pattern.test(text))
  }
  return row=>!checks.length || checks.some(check=>check(row.section+' '+row.text))
}

function shanghaiDate() {
  return new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai'}).format(new Date())
}

function active(v,today) {
  return v.status==='PUBLISHED' && v.id && v.shopId && v.version && v.validTo >= today
}

export async function createIndex(encode) {
  const db = new PGlite({extensions:{vector}})
  await db.exec(`CREATE EXTENSION vector;
    CREATE TABLE clause (shop BIGINT, voucher BIGINT, revision TEXT, pos INT,
      section TEXT, body TEXT, keywords TEXT[], embedding vector(512),
      PRIMARY KEY(shop,voucher,pos));`)
  return {
    close:()=>db.close(),
    async searchMany(vouchers,question,today=shanghaiDate()) {
      let query
      const results={}
      for (const v of vouchers) {
        if (!active(v,today)) {
          results[v.id]=[]
          continue
        }
        query ??= (await encode([rewrite(question)]))[0]
        const {hits}=await this.search(v,question,query,today)
        results[v.id]=hits.map(({section,text})=>({section,text}))
      }
      return results
    },
    async search(v,question,prepared,today=shanghaiDate()) {
      if (!active(v,today)) throw Error('inactive')
      const docs=clauses(v)
      const hash=createHash('sha256').update(JSON.stringify([v.version,docs])).digest('hex')
      const ids=[v.shopId,v.id,hash]
      const exists=(await db.query('SELECT 1 FROM clause WHERE shop=$1 AND voucher=$2 AND revision=$3 LIMIT 1',ids)).rows.length
      const q=rewrite(question)
      const source=docs.map(d=>d.section+' '+d.text)
      const [query,...vectors]=prepared ? [prepared,...(exists?[]:await encode(source))] : await encode([q,...(exists?[]:source)])
      if(!exists) await db.transaction(async tx=>{
        await tx.query('DELETE FROM clause WHERE shop=$1 AND voucher=$2',ids.slice(0,2))
        for (const [i,doc] of docs.entries()) {
          await tx.query('INSERT INTO clause VALUES ($1,$2,$3,$4,$5,$6,$7::text[],$8::vector)',
            [...ids,i,doc.section,doc.text,terms(source[i]),JSON.stringify(vectors[i])])
        }
      })
      const {rows}=await db.query(`WITH candidates AS (
          SELECT pos,section,body AS text, embedding <=> $4::vector AS distance,
            (SELECT count(*) FROM unnest(keywords) k WHERE k = ANY($5::text[])) AS matches
          FROM clause WHERE shop=$1 AND voucher=$2 AND revision=$3
        ), ranked AS (
          SELECT *,row_number() OVER(ORDER BY distance,pos) AS semantic,
            rank() OVER(ORDER BY matches DESC) AS lexical FROM candidates
        )
        SELECT pos,section,text,matches::int,semantic::int,lexical::int,
          1.0/(10+semantic) + CASE WHEN matches>0 THEN 1.0/(10+lexical) ELSE 0 END AS score
        FROM ranked ORDER BY score DESC,distance,pos`,[...ids,JSON.stringify(query),terms(q)])
      const supported=rows.filter(evidenceFor(question))
      return {hits:supported.slice(0,3),hybrid:rows[0]?.section,semantic:rows.find(r=>r.semantic===1)?.section,
        lexical:rows.filter(r=>r.matches>0).sort((a,b)=>a.lexical-b.lexical||a.pos-b.pos)[0]?.section}
    }
  }
}
