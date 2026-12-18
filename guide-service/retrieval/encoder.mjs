import {spawn} from 'node:child_process'
import {createInterface} from 'node:readline'

export function encoder() {
  const child = spawn(process.env.GUIDE_PYTHON || 'python',['-u','embed.py'],{
    windowsHide:true,stdio:['pipe','pipe','inherit'],env:{...process.env,PYTHONUTF8:'1'}
  })
  const output = createInterface({input:child.stdout})[Symbol.asyncIterator]()
  child.on('error',()=>child.stdout.destroy())
  child.stdin.on('error',()=>child.stdout.destroy())
  return {
    async encode(texts) {
      child.stdin.write(JSON.stringify(texts)+'\n')
      const {value,done}=await output.next()
      if(done) throw Error('encoder unavailable')
      return JSON.parse(value)
    },
    close(){child.stdin.end()}
  }
}
