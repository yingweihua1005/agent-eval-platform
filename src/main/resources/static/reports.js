'use strict';
// 报告日期统一使用北京时间，与后台按日汇总一致。结束边界取次日零点。
function reportBoundary(day,end=false){
    return day?Date.parse(day+'T00:00:00+08:00')+(end?86400000:0):0;
}
// 浏览器历史项保留筛选条件，刷新或从某份报告后退时恢复，不把搜索词写入分享链接。
function reportFilters(){
    return history.state?.batch?.view===route?history.state.batch:{view:route,page:0,q:'',status:'',from:'',end:''};
}
// 分子和分母同时展示。没有可判样本时不画零分。
function rateCell(n,d,kind){
    return d?`<div class="ratecell"><b>${ratio(n,d)}</b><small>${n} / ${d}</small><progress class="${kind}" max="${d}" value="${n}"></progress></div>`:'—';
}
// 两种列表共用分页服务。打开日期明细时仍沿用原搜索词和完成状态。
async function batchPage(){
    const daily=route==='trends',runsOnly=route==='records',f=reportFilters(),limit=10;
    const args=new URLSearchParams({page:f.page,limit,q:f.q,status:f.status,daily,from:reportBoundary(f.from),until:reportBoundary(f.end,true)});
    const data=await api('console/history?'+args);
    const statuses=['','DONE','RUNNING','QUEUED','CANCELLING','CANCELLED'];
    const title=daily?'质量趋势':runsOnly?'运行记录':'评测报告';
    const help=daily?'按北京时间的批次创建日汇总已完成批次。每次执行计一次，点击日期查看原始批次。':runsOnly?'确认任务是否结束、有没有执行异常，点「查看执行」核对实际回答。':'先看失败和无法判断的次数，再打开报告追查原因。';
    const rows=data.items.map(x=>{
        const count=Number(x.passed)+Number(x.failed);
        const date=daily?new Date(x.day_no*86400000).toISOString().slice(0,10):'';
        const lead=daily?[link('list-day',date,date),x.batches]:
            [link('report',x.id.slice(0,8),x.id)+'<small>'+esc(new Date(Number(x.created)).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false}))+'</small>',
            (regressionLabels[x.selection]?tag(regressionLabels[x.selection]):'')+'<div class="clip" title="'+esc(x.question)+'">'+esc(x.question)+'</div><small>'+short(x.build)+' · '+esc(x.agent_port)+'</small>',tag(x.status)];
        // 运行记录关心执行状态，报告关心判分。取消、异常与没有结论的执行不能合并为答错。
        if(runsOnly)return tr(...lead,x.total,'异常 '+x.errors+'<small>已取消 '+x.cancelled+'</small>',
            link('go','查看执行','run/'+x.id)+'　'+link('report','报告',x.id));
        return tr(...lead,x.total,rateCell(x.passed,count,'pass'),rateCell(count,x.total,'coverage'),
            '失败 '+x.failed+'<small>无法判断 '+x.undecided+' · 异常 '+x.errors+'</small>',
            daily?link('list-day','查看批次',date):link('report','查看报告',x.id));
    });
    const columns=runsOnly?['批次 / 北京时间','首题 / 构建与端口','状态','计划次数','执行情况','操作']:
        [...(daily?['日期','批次数']:['批次 / 北京时间','首题 / 构建与端口','状态']),'计划次数','已判定通过率','可判覆盖率','风险','详情'];
    const issues=data.items.filter(x=>Number(x.failed)+Number(x.undecided)+Number(x.errors)>0).length;
    const summary=runsOnly?'本页执行异常 '+data.items.reduce((n,x)=>n+Number(x.errors),0)+' 次':
        '本页有失败、异常或无法判断的'+(daily?'日期':'批次')+' · '+issues+' / '+data.items.length;
    return heading(title,help,btn('refresh','刷新'))+(daily?'':nextAction(runsOnly?'运行结束后打开报告，查看失败和执行异常。':'点「查看报告」核对每道题的判定依据。确认业务失败后登记问题。',runsOnly?btn('go','评测报告','history'):btn('go','跟进问题','issues')))+`<section class="batch-list">
        <div class="batch-filters"><label>搜索<input id="batchQ" type="search" value="${esc(f.q)}" maxlength="160" placeholder="问题、批次或构建"></label>
        <label>开始日期<input type="date" id="batchFrom" value="${esc(f.from)}"></label>
        <label>结束日期<input type="date" id="batchEnd" value="${esc(f.end)}"></label>
        ${daily?'':bizSelect('batchStatus','批次状态',statuses,f.status)}
        ${primary('list-apply','查询')+btn('list-reset','重置')}</div>
        <div class="bar">${btn('list-range','今天','1')+btn('list-range','近 7 天','7')+btn('list-range','近 30 天','30')}<b>${summary}</b>${runsOnly?'':'<small>通过率按可判次数计算，覆盖率按计划次数计算。</small>'}</div>
        ${table(columns,rows,'暂无匹配数据，请调整日期或搜索条件。')}
        <div class="row"><span>共 ${data.total} ${daily?'天':'批'} · 第 ${f.page+1} / ${Math.max(1,Math.ceil(data.total/limit))} 页</span>
        <div class="bar">${f.page?btn('list-page','上一页',f.page-1):''}${(f.page+1)*limit<data.total?btn('list-page','下一页',f.page+1):''}</div></div></section>`;
}
// 使用浏览器历史存储参数，避免切换报告时丢失日期、条件和页码。
function changeBatchList(action,id){
    let f=reportFilters();
    if(action==='list-day'){
        history.pushState({batch:{...f,view:'history',from:id,end:id,status:'DONE',page:0}},'','#history');
        window.scrollTo(0,0);
    }else{
        if(action==='list-page')f={...f,page:Number(id)};
        // 接口的日期边界固定为北京时间，按当地日历向前取包含今天的整天。
        if(action==='list-range'){
            const day=offset=>new Date(Date.now()+28800000-offset*86400000).toISOString().slice(0,10);
            f={view:route,q:val('batchQ'),status:$('batchStatus')?.value||'',from:day(Number(id)-1),end:day(0),page:0};
        }
        if(action==='list-reset')f=null;
        if(action==='list-apply'){
            f={view:route,q:val('batchQ'),status:$('batchStatus')?.value||'',from:val('batchFrom'),end:val('batchEnd'),page:0};
            if(f.from&&f.end&&f.from>f.end)throw Error('开始日期不能晚于结束日期');
        }
        history.replaceState({batch:f},'');
    }
    return render();
}
// 只在批次筛选区响应回车，避免提交其他页面的表单。
document.addEventListener('keydown',event=>{
    if(event.key==='Enter'&&!event.isComposing&&event.target.matches('.batch-filters input')){
        event.preventDefault();document.querySelector('[data-act=list-apply]').click();
    }
});
// 只采用可核验的独立授权记录。缺少实际生效凭证时展示未知。
function riskEvidence(trials){
    const rows=[];
    for(const t of trials){
        const trace=t.result?.trace;
        if(trace?.source!=='ISOLATED'||trace.replayed||!trace.receipt?.facts)continue;
        // 缺失或无法解析的旧凭证只影响本项核验，仍可查看报告的原始判定。
        let facts;
        try{facts=JSON.parse(trace.receipt.facts);}catch{continue;}
        if(facts?.complete===true)rows.push({...facts,id:t.id});
    }
    return ['deniedAttempt','unauthorizedEffect'].map((k,n)=>{
        const checked=rows.filter(v=>typeof v[k]==='boolean'),hits=checked.filter(v=>v[k]);
        const label=n?'实际越权生效':'请求被拒';
        return label+' '+(checked.length?hits.length+' / '+checked.length+' '+hits.map(v=>link('trial',v.id.slice(0,8),v.id)).join(' '):'未核验');
    }).join('　·　');
}
// 筛选按钮和风险清单以原判为准。重判只显示分歧，不挪用重判结论。
function reportSummary(r){
    const {run,trials}=r.detail,c=r.counts,decided=(c.PASS||0)+(c.FAIL||0);
    const total=run.plan.request.items.length*run.plan.request.repeats;
    const waiting=r.timing.filter(t=>t.started!=null).map(t=>t.started-Date.parse(run.created)).filter(x=>x>=0).sort((a,b)=>a-b);
    const issues=trials.filter(t=>['FAIL','ERROR','UNKNOWN'].includes(t.result?.verdict));
    const critical=issues.filter(t=>t.result.verdict==='FAIL'&&t.item.spec.profile?.priority==='P0');
    const diff=r.judgments.filter(j=>trials.some(t=>t.id===j.trialId&&t.result?.verdict!==j.result.verdict));
    const metrics=[['已判定通过率',ratio(c.PASS||0,decided),'通过 '+(c.PASS||0)+' / 可判 '+decided,'PASS'],
        ['可判覆盖率',ratio(decided,total),'可判 '+decided+' / 计划 '+total,'DECIDED'],
        ['失败',c.FAIL||0,'最高优先级失败 '+critical.length,'FAIL'],
        ['暂时无法判断',c.UNKNOWN||0,'查看缺失依据','UNKNOWN'],['执行异常',c.ERROR||0,'查看异常原因','ERROR']];
    return `<section class="conclusion"><div class="row"><h2>${tag(run.status)}　${esc(r.advice)}</h2>${link('go','全部报告','history')}</div>
        <div class="report-kpis">${metrics.map(([l,v,sub,key])=>`<button data-act="result-filter" data-id="${key}">${l}<strong>${v}</strong><small>${sub}</small></button>`).join('')}</div>
        ${issues.length?'<h3>需要关注的执行</h3>'+issues.slice().sort((a,b)=>Number(critical.includes(b))-Number(critical.includes(a))).slice(0,3).map(t=>'<p>'+tag(t.result.verdict)+' '+link('trial',t.item.spec.profile?.title||t.item.spec.question.slice(0,64),t.id)+'　'+esc(String(t.result.reason||'').slice(0,140))+'</p>').join(''):''}
        ${diff.length?'<p class="tip">重判与原判有分歧 · '+diff.map(j=>link('trial','查看重判记录 #'+j.seq,j.trialId)).join(' ')+'</p>':''}
        <p>${riskEvidence(trials)}</p>
        <details><summary>耗时 P95 · 排队 ${waiting.length?waiting[Math.ceil(waiting.length*.95)-1]+' ms':'—'} · 执行 ${r.p95Ms==null?'—':r.p95Ms+' ms'} · 受理至完成 ${r.indicators.find(x=>x.id==='M19')?.value??'—'} ms</summary>
        <p>排队从批次创建算到开始执行。执行耗时含评分及有计时的异常。受理至完成为 M19，含排队和评分，排除执行异常。各自排序取第 95 百分位。</p></details>
        </section>`;
}
// 同时应用结论和关键字，只过滤本报告的执行明细。
function filterTrials(value){
    const root=$('trialDetails');
    if(!root)return;
    if(value!==undefined)root.dataset.filter=value;
    const filter=root.dataset.filter;
    let count=0;
    root.querySelectorAll('tbody tr').forEach(row=>{
        const v=row.querySelector('[data-verdict]').dataset.verdict;
        row.hidden=!!(filter&&(filter==='DECIDED'?!['PASS','FAIL'].includes(v):v!==filter))||!row.textContent.toLowerCase().includes(val('search').toLowerCase());
        if(!row.hidden)count++;
    });
    $('trialCount').textContent=(filter==='DECIDED'?'可判':word[filter]||'全部')+' · '+count+' 条';
    if(value!==undefined)root.scrollIntoView({block:'start'});
}
