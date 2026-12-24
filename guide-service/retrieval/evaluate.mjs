import {createIndex} from './rules.mjs'
import {encoder} from './encoder.mjs'
const model=encoder()
const index=await createIndex(model.encode)
const v={shopId:1,id:11,version:1,status:'PUBLISHED',weekdays:'1234567',
  validFrom:'2026-12-17',validTo:'2026-12-31',minSpend:12000,
  rules:'仅限堂食，不找零。需要提前一天预约。法定节假日停用。酒水不参与抵扣。'}
const questions=[
  ['周六能用吗','适用星期'],['周末可以吗','适用星期'],['有效期是多久','使用日期'],['哪天到期','使用日期'],
  ['最低消费多少','最低消费'],['门槛是多少','最低消费'],['可以两张一起用吗','限购与叠加'],
  ['每人可以买几张','限购与叠加'],['能打包吗','商户规则第1条'],['剩下的钱找零吗','商户规则第1条'],
  ['要提前订位吗','商户规则第2条'],['节假日能用吗','商户规则第3条'],['酒水可以抵扣吗','商户规则第4条'],
  ['这张券能外带吗？请按实际条款回答。','商户规则第1条']
]
try {
  const rows=[]
  for(const [query,expected] of questions) {
    const r=await index.search(v,query,undefined,'2026-12-17')
    rows.push({query,expected,lexical:r.lexical||null,semantic:r.semantic,hybrid:r.hybrid})
  }
  const totals=Object.fromEntries(['lexical','semantic','hybrid'].map(k=>[k,rows.filter(r=>r[k]===r.expected).length]))
  console.log(JSON.stringify({size:rows.length,totals,rows},null,2))
} finally {
  model.close()
  await index.close()
}
