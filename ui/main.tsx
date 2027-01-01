import React, {useEffect, useState} from 'react'
import {createRoot} from 'react-dom/client'
import './style.css'

const fields = ['target','cluster','service','deployment'] as const
const labels = ['Account & region','ECS cluster','Service','Deployment']
const endpoints = ['targets','clusters','services','deployments']
const empty = {target:'',cluster:'',service:'',deployment:'',mode:'combined',minutes:30,changelog:'',ai:false}
type Query = typeof empty
type Report = Query & {demo:boolean,generated:string,
  evidence:{status:string,previous:string,candidate:string,current:string,differences:string[],signals:string[],gaps:string[]},
  result:{ai:string,finding:{application:string,database:string,cause:string,checks:string[]}}}

async function post(action:string, query:Query) {
  const r = await fetch('/api/'+action,{method:'POST',headers:{'Content-Type':'application/json','X-Desk':'local'},
    body:JSON.stringify(query)})
  if(!r.ok) throw Error(await r.text())
  return r.json()
}

function Findings({report:r}:{report:Report}) {
  const e=r.evidence, f=r.result.finding
  function download(){
    const a=document.createElement('a')
    a.href=URL.createObjectURL(new Blob([JSON.stringify(r,null,2)],{type:'application/json'}))
    a.download='report-'+Date.now()+'.json'
    a.click()
    setTimeout(()=>URL.revokeObjectURL(a.href),1000)
  }
  return <>
    <div className="row"><span className="eyebrow">{r.demo?'Synthetic scenario':'AWS snapshot'} · {r.service}</span>
      <button className="export" onClick={download}>↓ Export JSON</button></div>
    <h2>{f.cause}</h2>
    <small>{e.status.replaceAll('_',' ')} · {new Date(r.generated).toUTCString()}</small>
    <div className="pair">{[f.application,f.database].map((x,i)=>x!=='Outside scope' &&
      <article key={i}><div className="eyebrow">{i?'Database recovery':'Application rollback'}</div><strong>{x}</strong></article>)}</div>
    <h3>Deployment evidence</h3>
    <div className="revs">{[e.previous,e.candidate,e.current].map((x,i)=><div key={i}>
      <small>{['Source','Candidate','Configured now'][i]}</small><b>{x}</b></div>)}</div>
    <p>{e.differences.join(' • ')||'No field differences reported'}</p>
    {e.signals.map(x=><code key={x}>{x.toLowerCase().replaceAll('_',' ')}</code>)}
    {!r.demo && <p>Shared log streams may include other revisions. Current configuration does not establish which tasks served traffic.</p>}
    {e.gaps.map((x,i)=><p className="warn" key={i}>{x}</p>)}
    <h3>Checks before a decision</h3>
    <ol>{f.checks.map(x=><li key={x}>{x}</li>)}</ol>
    {r.result.ai && <aside><b>Bedrock · unverified suggestions</b><p>{r.result.ai}</p></aside>}
  </>
}

function Desk(){
  const [q,set]=useState(empty), [options,update]=useState<string[][]>([[],[],[],[]])
  const [report,show]=useState<Report>(), [busy,wait]=useState(false), [error,warn]=useState('')
  const [live,accounts]=useState<string[]>([]),[model,enable]=useState(false)
  const change=(patch:Partial<Query>)=>{set({...q,...patch});show(undefined);warn('')}
  async function load(index:number,value=''){
    wait(true);warn('');show(undefined)
    const next={...q,ai:false,changelog:''}
    const choices=options.slice()
    for(let i=index;i<4;i++){
      next[fields[i]]=''
      choices[i]=[]
    }
    try{
      for(let i=index;i<4;i++){
        const key=fields[i]
        if(i===index && value){ next[key]=value; choices[i]=options[i]; continue }
        const data=await post(endpoints[i],next)
        if(i===0){accounts(data.live);enable(data.model);choices[i]=[...data.demo,...data.live]}
        else choices[i]=data
        if(!choices[i].length) throw Error('No available options for '+labels[i])
        next[key]=choices[i][0]
      }
    } catch(e){warn(String(e))}
    finally {update(choices);set(next);wait(false)}
  }
  useEffect(()=>{void load(0)},[])
  async function analyze(){
    wait(true);warn('');show(undefined)
    try{show(await post('analyze',q))}catch(e){warn(String(e))}finally{wait(false)}
  }
  const aws=live.includes(q.target)
  return <>
    <header><div className="row"><b><i>∿</i> Reliability Desk</b><span>● &nbsp; Read-only</span></div></header>
    <main><div className="eyebrow">ECS &nbsp; / &nbsp; Release diagnostics</div>
      <h1>Rollback & recovery</h1>
      <p>Investigate one deployment at a time. No changes are applied to your service or database.</p>
      <div className="layout"><fieldset disabled={busy}>
        <div className="row"><h3>Analysis scope</h3><code>{aws?'AWS SSO':'Demo'}</code></div>
        {fields.map((key,i)=><label key={key}>{labels[i]}
          <select value={q[key]} onChange={e=>load(i,e.target.value)}>
            {options[i].map(x=><option key={x} value={x}>{x.split('/').at(-1)}</option>)}
          </select></label>)}
        <label>Review<select value={q.mode} onChange={e=>change({mode:e.target.value,changelog:''})}>
          <option value="combined">Application + database</option>
          <option value="application">Application only</option><option value="database">Database only</option></select></label>
        {aws && <label>From deployment start<select value={q.minutes} onChange={e=>change({minutes:Number(e.target.value)})}>
          {[15,30,60,120].map(n=><option key={n} value={n}>{n} minutes</option>)}</select></label>}
        {q.mode!=='application' && <label key={q.deployment+q.mode}>Optional changelog · 128 KiB max
          <input type="file" onChange={async e=>{
            const file=e.target.files?.[0]
            change({changelog:''})
            if(!file)return
            if(file.size>131072){e.target.value='';warn('Choose a smaller file.');return}
            wait(true)
            try{change({changelog:await file.text()})}finally{wait(false)}
          }}/></label>}
        {model && <label><input type="checkbox" checked={q.ai} onChange={e=>change({ai:e.target.checked})}/> Ask Bedrock about signal labels (may incur cost)</label>}
        <button disabled={!q.deployment} onClick={analyze}>{busy?'Loading…':'Analyze deployment →'}</button>
        {error && <button className="export" onClick={()=>load(0)}>Reset selections</button>}
      </fieldset>
      <section aria-live="polite">{error?<p className="warn">{error}</p>:report?<Findings report={report}/>:
        <div className="empty"><i>∿</i><h2>{busy?'Gathering evidence…':'Ready for review'}</h2>
        <p>{aws?'Check the selected AWS target before analysis.':'Try the port conflict sample to see why a restored application can still require a schema review.'}</p></div>}</section></div>
    </main></>
}
createRoot(document.getElementById('root')!).render(<Desk/>)
