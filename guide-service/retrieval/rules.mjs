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

export async function createIndex(encode) {
  const db = new PGlite({extensions:{vector}})
  await db.exec(`CREATE EXTENSION vector;
    CREATE TABLE clause (shop BIGINT, voucher BIGINT, revision TEXT, pos INT,
      section TEXT, body TEXT, keywords TEXT[], embedding vector(512),
      PRIMARY KEY(shop,voucher,pos));`)
  return {
    close:()=>db.close(),
    async searchMany(vouchers,question) {
      const [query]=await encode([rewrite(question)])
      const results={}
      for (const v of vouchers) {
        const {hits}=await this.search(v,question,query)
        results[v.id]=hits.map(({section,text})=>({section,text}))
      }
      return results
    },
    async search(v,question,prepared) {
      if (v.status!=='PUBLISHED'||!v.id||!v.shopId||!v.version) throw Error('inactive')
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
      return {hits:rows.slice(0,3),semantic:rows.find(r=>r.semantic===1)?.section,
        lexical:rows.filter(r=>r.matches>0).sort((a,b)=>a.lexical-b.lexical||a.pos-b.pos)[0]?.section}
    }
  }
}
