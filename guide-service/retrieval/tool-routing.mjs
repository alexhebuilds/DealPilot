// BGE emits L2-normalized vectors. Only cache the fixed public tool descriptions.
export function toolRanker(encode) {
  let signature, vectors
  return async (tools,query)=>{
    const entries=Object.entries(tools)
    const key=JSON.stringify(entries)
    if (signature!==key) {
      vectors=await encode(entries.map(([,description])=>description))
      signature=key
    }
    const [q]=await encode([query])
    const scores=entries.map(([name],i)=>({name,score:q.reduce((s,x,j)=>s+x*vectors[i][j],0)}))
      .sort((a,b)=>b.score-a.score)
    const [first,second]=scores
    return {tool:first.score>=0.60 && first.score-second.score>=0.04 ? first.name : ''}
  }
}
