import {createInterface} from 'node:readline'
import {createIndex} from './rules.mjs'
import {encoder} from './encoder.mjs'

const input=createInterface({input:process.stdin})
const model=encoder()
const index=await createIndex(model.encode)
try {
  await model.encode(['规则检索预热'])
  console.log('READY')
  for await(const line of input) {
    try {
      const {vouchers,query}=JSON.parse(line)
      console.log(JSON.stringify(await index.searchMany(vouchers,query)))
    } catch {
      process.exitCode=1
      break
    }
  }
} finally {
  model.close()
  await index.close()
}
