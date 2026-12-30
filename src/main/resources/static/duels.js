'use strict';
// 临时选择只在当前工作台持有，真正的目标、版本、任务和回答均来自控制库。
let dvCatalog,dvActive,dvProbe,dvPending,dvDraft;
const dvNames={profileProtocol:'清单协议',maxTasks:'委派上限',maxParallel:'并行上限',taskTimeout:'委派超时',
    turnInputTokens:'整轮输入上限',budgetEnabled:'输入预算开关',historyTokens:'历史预算',encoding:'分词编码',
    knowledgeEnabled:'知识库开关',generationTimeout:'生成超时',memoryPolicy:'记忆策略',build:'Agent 制品',prompt:'主提示词',model:'被测模型',modelEndpoint:'模型端点',
    mainTools:'主助手工具',tools:'已发现工具',retrieval:'检索参数',knowledgeVersion:'知识库版本',
    maxInput:'输入预算',maxCompletion:'输出预算',routing:'受控路由',permissions:'权限与映射',
    ledger:'账本',environment:'隔离环境',mcpEnabled:'MCP 服务',promptProtocol:'提示词协议'};
// 识别允许主动变化的因素。服务端重新校验字段全集及不可变条件。
const dvVariables=new Set(['maxTasks','maxParallel','taskTimeout','turnInputTokens','budgetEnabled','historyTokens','encoding','knowledgeEnabled','generationTimeout','memoryPolicy','build','prompt','model','modelEndpoint','mainTools','tools','retrieval','knowledgeVersion','maxInput','maxCompletion','routing','mcpEnabled']);
// 统一显示固定版本，不随日后目标改名而修改既有实验名称。
function dvLabel(v){return v.name+' / '+v.label}
// 字段展示保留完整指纹，空值明确标识为未配置。
function dvValue(v){return v==null?'字段缺失':v===''?'未配置':v==='UNPINNED'?'未锁定':esc(v)}
// 按签名清单展示真实环境，不允许手填制品摘要。
function dvManifest(raw){
    const m=JSON.parse(raw);
    return '<div class="dv-data">'+table(['配置项','冻结值'],Object.entries(m).map(([k,v])=>tr(esc(dvNames[k]||k),dvValue(v))))+'</div>';
}
// 由操作者逐项确认允许变化的变量，权限域差异只能回到部署层更正。
function dvChanges(rows,select=false){
    return '<div class="dv-data">'+table(['变化项','基线 A','候选 B'],rows.map(x=>tr(
        (select?(dvVariables.has(x.field)?`<input type="checkbox" aria-label="声明${esc(dvNames[x.field])}" name="factor" value="${esc(x.field)}"> `:'不可变 · '):'')+
        esc(dvNames[x.field]||x.field),dvValue(x.before),dvValue(x.after))),'没有实际配置差异，请选择其他版本')+'</div>';
}
// 目标与版本共同维护。历史版本只允许查看，改名和停用只作用于目标。
function dvTargets(c){
    const free=c.ports.filter(p=>!c.targets.some(t=>t.port===p));
    const actions=state.member.role==='admin'&&free.length?primary('dv-add','＋ 登记目标'):'';
    return heading('被测 Agent','仅连接部署方授权的本机实例。检测真实运行配置，确认后冻结为不可修改的版本。',actions+btn('go','版本对比 →','duels'))+
        `<section><div class="row"><h2>评测目标 · ${c.targets.length}</h2>${link('refresh','刷新')}</div>`+
        table(['目标名称','服务地址','可用状态','已冻结','操作'],c.targets.map(t=>tr(esc(t.name),'127.0.0.1:'+t.port,
            t.enabled?(c.ports.includes(t.port)?'已启用':'未授权'):'已停用',c.versions.filter(v=>v.targetId===t.id).length,
            '<div class="bar">'+(t.enabled?btn('dv-probe',canWrite?'检测并保存版本':'检测连接',t.id):'')+(state.member.role==='admin'?link('dv-edit','管理',t.id):'')+'</div>')),
            '尚未登记目标。先登记基线和候选实例，再分别检测并保存版本。')+
        `<small>已授权端口　${c.ports.join('、')}　·　其他实例由部署方配置 AQP_COMPARE_TARGETS。</small></section>`+
        '<section><h2>版本记录</h2>'+(canWrite?'<p>在<a href="#run">批量评测</a>选择与当前部署一致的版本。</p>':'')+'<input type="search" data-filter-table placeholder="按名称、端口、模型或说明查找版本">'+table(['版本 / 目标','模型 / 知识库','制品','变更说明','冻结时间','操作'],c.versions.map(v=>{
            const m=JSON.parse(v.manifest);
            return tr(esc(v.label)+'<small>'+esc(v.name)+' · '+v.port+'</small>',esc(m.model)+'<small>'+dvValue(m.knowledgeVersion)+'</small>',
                '<code>'+esc(m.build.slice(0,12))+'</code>',esc(v.note),esc(new Date(v.created).toLocaleString()),link('dv-version','查看快照',v.id));
        }),'暂无固定版本')+'</section>';
}
// 只给新任务检查真实部署。单个实例离线时仍保留其他实例和全部历史记录。
async function dvCurrentCatalog(){
    const c=await api('duels');
    const live=new Map();
    const enabled=c.targets.filter(t=>t.enabled&&c.ports.includes(t.port));
    await Promise.all(enabled.map(async t=>{
        try{
            const probe=await api('duels/targets/'+t.id+'/probe');
            live.set(t.id,probe.manifest);
        }catch{
            // 未通过探测的目标不能加入新计划，具体原因可在「评测目标与版本」单独检测。
        }
    }));
    return {...c,live};
}
// 对比完整签名清单，拒绝端口相同但制品或配置已变化的旧快照。
function dvUsable(c){
    return c.versions.filter(v=>JSON.parse(v.manifest).profileProtocol==='execution-profile-v2'&&
        c.live.get(v.targetId)===v.manifest);
}
// 普通离线和正式验证共用同一版本选择器，实际目标仍由服务端复验。
function dvPicker(c,id){
    return '<label>执行版本<select id="'+id+'"><option value="">默认被测 Agent · 当前部署</option>'+
        dvUsable(c).map(v=>`<option value="${v.id}">${esc(dvLabel(v))}${v.label.includes(String(v.port))?'':' · 端口 '+v.port}</option>`).join('')+'</select></label>';
}
// 计划分母和实际纳入数分开，缺测明确保留为探索结论。
function dvCoverage(c){
    if(!c)return '';
    return `<div class="dv-coverage"><strong>每侧计划覆盖 · ${c.positions} 个位置</strong>
        <p>M10 工具选择 ${c.tools}　 M11 参数 ${c.arguments}　 M12 结果 ${c.outcomes}　 检索标注 ${c.retrieval}　 回答标准答案 ${c.answers}</p>
        ${c.uncovered.map(x=>'<p class="tip">'+esc(x)+'</p>').join('')}
        ${!c.sufficient?'<b>缺少变更证据，仅供探索。</b> '+link('go','去用例库补题','bank'):''}
        <small>计划数按判据统计，执行后以实际证据为准。</small></div>`;
}
// 预填固定集合或上次实验，始终要求重新声明变化项并执行运行前检查。
function dvHome(c,snapshot){
    const available=canWrite?dvUsable(c):[];
    const d=dvDraft||{};
    // 优先沿用上一批的基线与候选角色，重新匹配当前构建。复跑草稿保留原版本以提示人工确认。
    const last=c.jobs[0]?.request;
    const previousTarget=key=>c.versions.find(v=>v.id===last?.[key])?.targetId;
    const base=d.baseline||available.find(v=>v.targetId===previousTarget('baseline'))?.id||
        available.find(v=>v.port!==target.agentPort)?.id||available.at(-1)?.id;
    const other=available.filter(v=>v.targetId!==available.find(x=>x.id===base)?.targetId);
    const next=d.candidate||other.find(v=>v.targetId===previousTarget('candidate'))?.id||other[0]?.id;
    // 同名版本也能通过端口和编号区分。
    function choices(current){
        const missing=current&&!available.some(v=>v.id===current);
        return (missing?'<option value="" selected>原版本不可用，请重新选择</option>':'')+available.map(v=>`<option value="${v.id}" ${v.id===current?'selected':''}>${esc(dvLabel(v))}${v.label.includes(String(v.port))?'':' · 端口 '+v.port}</option>`).join('');
    }
    const ready=new Set(available.map(v=>v.targetId)).size>=2;
    const fixed=d.snapshotId||snapshot;
    const form=`<section class="dv-form" data-parent="${esc(d.parentId||'')}"><h2>选择两个 Agent，用相同的题对比回答</h2>
        ${d.parentId?'<p>来源实验 '+short(d.parentId)+' · 若更换版本、题集或次数将记录为派生任务。</p>':''}
        <div class="dv-cols"><label class="dv-side"><b>A</b> 现有版本<select id="dvBase">${choices(base)}</select></label>
        <label class="dv-side next"><b>B</b> 待验证版本<select id="dvNext">${choices(next)}</select></label></div>
        <div class="dv-fields">${field('dvTitle','任务名称',d.title||'')}<label>题集版本<select id="dvSuite"><option value="">选择版本</option>
        ${versionsOptions(versions).replace('value="'+fixed+'"','value="'+fixed+'" selected')}</select></label>
        <label>每题每侧次数<select id="dvN">${[1,2,3,4,5].map(n=>`<option ${n===d.repeats?'selected':''}>${n}</option>`).join('')}</select></label></div>
        <div id="scopePreview"></div><div class="bar">${primary('dv-diff','核对版本差异 →')}<small>每次新建独立会话，初态描述仅为标注。默认按用例聚合，同实体多题可在标签中填写 entity=编号。</small></div></section>`;
    return heading('版本对比','同题配对比较，观察候选版本带来的恢复、新增失败与指标变化。',btn('go','目标与版本','targets'))+
        (!canWrite?'':!ready?'<section class="zero"><h2>当前可用的签名版本不足两组</h2><p>请确认两个实例正在运行。制品或配置变化后，请重新检测并保存版本。历史任务仍可查看。</p>'+primary('go','登记评测目标','targets')+'</section>':
            !versions.length?'<section class="zero"><h2>请先冻结题集</h2>'+primary('go','维护评测集','DATA')+'</section>':form)+
        '<section><div class="row"><h2>最近任务</h2>'+link('refresh','刷新')+'</div>'+
        '<input data-filter-table type="search" placeholder="按任务或版本名查找对比记录">'+table(['任务','基线 A','候选 B','创建时间','操作'],c.jobs.map(j=>tr(esc(j.request.title)+'<small>'+short(j.id)+'</small>',
            esc(dvLabel(c.versions.find(v=>v.id===j.request.baseline)))+' '+tag(j.baseState),
            esc(dvLabel(c.versions.find(v=>v.id===j.request.candidate)))+' '+tag(j.nextState),
            esc(new Date(j.created).toLocaleString()),link('go','对比分析','duels/'+j.id))),'暂无历史任务')+'</section>';
}
// 通过率只对可比单次执行计算，未采集的数据保持空值。
function dvNumber(x){return x==null?'—':x.toFixed(2)}
// 双栏展示两个批次状态和原始报告，保留全部不可比位置。
function dvReport(data){
    const {job,summary:s,matches,metrics,interval,left,right,baseline,candidate,changes}=data;
    const running=s.status==='运行中';
    // 旧工作台深链按真实单次执行编号定位，题目重复时不能按题面或用例编号代替。
    const focus=location.hash.split('/')[2];
    const at=focus?left.detail.trials.findIndex((t,i)=>t.id===focus||right.detail.trials[i].id===focus):-1;
    const notice=focus?'<p>'+(at<0?'原单次执行不在本实验中，已显示全部位置':'已定位原报告第 '+matches[at].position+' 项，仅筛选列表，统计与重跑范围不变')+
        '　'+link('go','查看全部位置','duels/'+job.id)+'</p>':'';
    // 原报告是归因、重判和完整执行诊断的统一入口。
    function card(v,r,side){
        const count=r.detail.trials.filter(t=>t.result||t.status==='CANCELLED').length;
        return `<div class="dv-side ${side==='B'?'next':''}"><div class="row"><span><b>${side}</b> ${esc(dvLabel(v))}</span>${tag(r.detail.run.status)}</div>
        <strong>${dvNumber(side==='A'?s.baseRate:s.nextRate)}${s.comparable?'%':''}</strong> 可比项通过率
        <div class="row"><span>进度 ${count} / ${s.total}　·　${r.counts.FAIL||0} 失败</span>${link('report','打开原报告',r.detail.run.id)}</div></div>`;
    }
    return heading(job.request.title,'双版本对比 · '+s.status+' · 仅供分析，不改变发布复核候选',
        btn('go','任务列表','duels')+(!running?btn('dv-export','导出对比报告'):'')+
        (canWrite?(running?btn('dv-stop','取消两侧运行'):primary('dv-retry','按原配置重跑')):''))+
        `<section><div class="dv-cols">${card(baseline,left,'A')}${card(candidate,right,'B')}</div>
        <div class="dv-count"><span>可比 <b>${s.comparable} / ${s.total}</b></span><span>恢复 <b>${s.improved}</b></span>
        <span>新增失败 <b>${s.regressed}</b></span><span>均失败 <b>${s.bothFail}</b></span><span>不可比 <b>${s.total-s.comparable}</b></span></div>
        ${s.warnings.map(w=>'<p class="tip">'+esc(w)+'</p>').join('')}
        ${job.request.parentId?'<p>'+esc(data.origin)+'　'+link('go','查看来源实验','duels/'+job.request.parentId)+'</p>':''}
        ${dvCoverage(data.coverage)}${dvInterval(interval)}<details><summary>实验条件 · ${changes.length} 项变化</summary>${dvChanges(changes)}
        <p>冻结题集 ${esc(job.request.snapshotId)}　每题每侧 ${job.request.repeats} 次</p>
        <p>裁判 ${esc(left.detail.run.plan.grader)}　·　计划摘要 <code>${esc(job.digest)}</code></p>
        ${manifestPanel(left.detail.run.plan)}${manifestPanel(right.detail.run.plan)}</details></section>
        <section><div class="row"><h2>逐题对比</h2>${notice}<select ${at>=0?'hidden':''} id="dvFilter" aria-label="筛选变化"><option value="">全部变化</option>
        ${['新增失败','恢复','均失败','均通过','不可比'].map(t=>'<option>'+t+'</option>').join('')}</select></div>`+
        '<div id="dvRows">'+table(['位置','问题','基线 A','候选 B','变化','证据'],matches.map((m,i)=>{
            if(at>=0 && at!==i)return '';
            const a=left.detail.trials[i],b=right.detail.trials[i];
            return tr(m.position+'<small>第 '+m.repeat+' 次</small>',esc(a.item.spec.question),tag(a.result?.verdict||a.status),
                tag(b.result?.verdict||b.status),'<span class="dv-change">'+esc(m.change)+'</span><small>'+esc(m.reason)+'</small>',
                link('dv-item','并排查看',String(i)));
        }))+'</div></section><section><h2>指标变化 · 候选减基线</h2><p>百分比差值使用百分点。样本或口径不同不计算差值。含排队 P95 受调度顺序影响。</p>'+
        table(['指标','基线 A','候选 B','纳入 A / B','差值','结论'],metrics.map(m=>tr(m.id+' '+esc(m.name)+' · '+esc(m.unit),
            dvNumber(m.baseline),dvNumber(m.candidate),m.leftCount+' / '+m.rightCount,
            (m.delta>0?'+':'')+dvNumber(m.delta),esc(m.change))))+'</section>';
}
// 小样本或缺失配对时不作发布推断，逐次通过率与实体等权差值分列。
function dvInterval(x){
    const range=x.lower==null?'未估计区间':'95% 区间 ['+dvNumber(x.lower)+', '+dvNumber(x.upper)+']';
    return '<details open><summary>实体配对分析 · '+x.complete+' / '+x.entities+' 个完整实体</summary>'+
        '<p>平均通过率变化 '+dvNumber(x.effect)+' 个百分点　·　'+range+'</p><small>'+esc(x.method)+
        '。同一实体内先平均，再按实体等权。缺一对则整组不参与此估计。结果不证明全量非劣。</small></details>';
}
// 针对同一单次执行打开原答、证据和单侧报告。
function dvItem(i){
    const c=dvActive,m=c.matches[i];
    // 只以文本插入真实模型回答，防止回答中的标记进入页面。
    function detail(r,side){
        const t=r.detail.trials[i],x=t.result;
        return `<article><h3>${side}　${tag(x?.verdict||t.status)}</h3><div class="dv-answer">${esc(x?.answer||'尚无有效回答')}</div>
        <p>${esc(x?.reason)}</p><small>单次执行 ${esc(t.id)}</small>${assessmentPanel(t)}<details><summary>完整证据</summary>${json(x)}</details>
        ${link('report','原报告与失败归因',r.detail.run.id)}</article>`;
    }
    openDialog(m.change+' · '+c.left.detail.trials[i].item.spec.question,
        '<div class="dv-cols dv-detail">'+detail(c.left,'基线 A')+detail(c.right,'候选 B')+'</div>');
}
// 页面请求结果交由主路由核对请求序号，防止旧报告覆盖新路由。
async function duelView(page,id){
    if(page==='duels'&&id&&!versions.some(v=>v.id===id)){
        if(!/^[a-f0-9-]{36}$/.test(id))throw Error('对比任务编号无效');
        const data=await api('duels/'+id);
        if(route===page&&arg===id)dvActive=data;
        return {html:dvReport(data),running:data.summary.status==='运行中'};
    }
    const c=page==='duels'&&canWrite?await dvCurrentCatalog():await api('duels');
    if(route===page&&arg===id)dvCatalog=c;
    const html=page==='targets'?dvTargets(c):dvHome(c,id);
    dvDraft=null;
    return {html};
}

// 仅在点击确认时提交已运行前检查的原始参数和摘要，网络错误后重试复用同一操作编号。
async function duelAction(action,key){
    const t=dvCatalog?.targets.find(x=>x.id===key);
    switch(action){
    case 'dv-add':return openDialog('登记评测目标',field('dvName','目标名称')+
        '<label>授权端口<select id="dvPort">'+dvCatalog.ports.filter(p=>!dvCatalog.targets.some(x=>x.port===p)).map(p=>'<option>'+p+'</option>').join('')+
        '</select></label><p>提交时校验真实实例及签名。凭据由服务端配置。</p>',primary('dv-register','检测并登记'));
    case 'dv-register':
        if(!val('dvName'))throw Error('请填写目标名称');
        await api('duels/targets',{name:val('dvName'),port:Number(val('dvPort'))});break;
    case 'dv-edit':return openDialog('管理目标',field('dvName','目标名称',t.name)+
        `<label><input id="dvEnabled" type="checkbox" ${t.enabled?'checked':''}> 启用目标</label><p>停用后无法提交新任务，已确认的运行与历史版本保留。</p>`,primary('dv-update','保存目标',key));
    case 'dv-update':
        await api('duels/targets/'+key,{name:val('dvName'),enabled:$('dvEnabled').checked,generation:t.generation});break;
    case 'dv-probe':{
        dvProbe=await api('duels/targets/'+key+'/probe');
        return openDialog('验签通过 · '+t.name,(canWrite?field('dvVersion','版本名称')+field('dvNote','变更说明', '',2):'')+
            dvManifest(dvProbe.manifest),canWrite?primary('dv-freeze','保存固定版本',key):'');
    }
    case 'dv-freeze':
        if(!val('dvVersion')||!val('dvNote'))throw Error('请填写版本名称和变更说明');
        await api('duels/targets/'+key+'/versions',{label:val('dvVersion'),note:val('dvNote'),generation:dvProbe.target.generation,digest:dvProbe.digest});break;
    case 'dv-version':{
        const v=dvCatalog.versions.find(x=>x.id===key);
        return openDialog(dvLabel(v),'<p>'+esc(v.note)+'</p><small>'+esc(v.actor)+' · '+esc(v.id)+'</small>'+dvManifest(v.manifest));
    }
    case 'dv-diff':{
        const r={parentId:document.querySelector('.dv-form').dataset.parent||null,title:val('dvTitle'),snapshotId:val('dvSuite'),baseline:val('dvBase'),candidate:val('dvNext'),repeats:Number(val('dvN'))};
        if(!r.title||!r.snapshotId)throw Error('请填写任务名称并选择冻结题集');
        if(!r.baseline||!r.candidate)throw Error('请选择可用的基线和候选版本');
        if(r.baseline===r.candidate)throw Error('请选择两个不同版本');
        const changes=await api('duels/differences?baseline='+r.baseline+'&candidate='+r.candidate);
        dvPending={request:r,key:uuid(),changes};
        return openDialog('声明实验变量','<p>勾选本次有意变更的字段。存在未声明差异时不能执行。</p>'+dvChanges(changes,true),
            changes.length?primary('dv-plan','运行前检查两侧计划'):'');
    }
    case 'dv-plan':{
        const r=dvPending.request;
        r.variables=picked('factor');
        if(r.variables.length!==dvPending.changes.length)throw Error('请核对并声明所有差异，存在不可变条件时请更换部署');
        const p=await api('duels/plan',r);
        dvPending.digest=p.digest;
        const selected=dvCatalog.versions;
        return openDialog('确认双版本运行','<h3>'+esc(r.title)+'</h3><p>基线 A　'+esc(dvLabel(selected.find(v=>v.id===r.baseline)))+
            '<br>候选 B　'+esc(dvLabel(selected.find(v=>v.id===r.candidate)))+'</p><p>'+esc(p.suite)+'　·　每题每侧 '+r.repeats+' 次　·　合计 '+p.total+
            ' 次真实执行，可能产生模型和裁判费用。</p>'+'<p>'+esc(p.origin)+'</p>'+dvChanges(p.changes)+dvCoverage(p.coverage)+p.warnings.map(x=>'<p class="tip">'+esc(x)+'</p>').join(''),
            primary('dv-submit','确认运行 '+p.total+' 次'));
    }
    case 'dv-submit':{
        const j=await api('duels',{request:dvPending.request,digest:dvPending.digest},dvPending.key);
        return go('duels/'+j.id);
    }
    case 'dv-stop':return openDialog('取消双版本运行','<p>两侧都将停止派发，已发出的请求可能继续计费，结果仍将保留。</p>',primary('dv-cancel','确认取消两侧',dvActive.job.id));
    case 'dv-cancel':await api('duels/'+key+'/cancel',{});break;
    case 'dv-retry':dvDraft={...dvActive.job.request,parentId:dvActive.job.id};return go('duels');
    case 'dv-export':return download('comparison-'+dvActive.job.id,dvActive);
    case 'dv-item':return dvItem(Number(key));
    default:throw Error('无法识别的双版本操作');
    }
    $('modal').close();return render();
}
// 只筛选逐题明细，保留原始配对和指标分母。
document.addEventListener('change',e=>{
    if(e.target.id==='dvFilter')document.querySelectorAll('#dvRows tbody tr').forEach(row=>{
        row.hidden=!!e.target.value&&row.querySelector('.dv-change')?.textContent!==e.target.value;
    });
});
