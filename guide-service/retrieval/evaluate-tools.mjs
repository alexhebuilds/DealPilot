import {createInterface} from 'node:readline'
import {encoder} from './encoder.mjs'
import {toolRanker} from './tool-routing.mjs'
const model=encoder()
const rank=toolRanker(model.encode)
try {
  for await (const line of createInterface({input:process.stdin})) {
    const {tools,question}=JSON.parse(line)
    console.log(JSON.stringify(await rank(tools,question)))
  }
} finally { model.close() }
