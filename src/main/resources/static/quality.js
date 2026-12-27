'use strict';
// 与工作台共用题库、预检、幂等提交和批次报告。页面仅保存未提交的表单状态。
let dashboard, selectedSample, qualityTimer, metricVersion;
const causes={INTENT:'理解或路由偏差',RETRIEVAL:'知识检索缺失',UNSUPPORTED:'回答缺少依据',BEHAVIOR:'未满足行为要求',POLICY:'合规问题',TOOL:'工具执行异常',SLOW:'响应过慢',OTHER:'其他'};
const faithText={SUPPORTED:'证据支持',CONTRADICTED:'与证据矛盾',INSUFFICIENT:'证据不足',NO_EVIDENCE:'无知识证据',UNKNOWN:'无法判断'};
// 一行对应一条行为要求，顺序与裁判返回的布尔数组一致。
const linesOf=id=>$(id).value.split('\n').map(x=>x.trim()).filter(Boolean);
// 仅语义模式提交金标，文本模式不会携带隐藏的旧判据。
const goldFields=()=>$('semantic').hidden?{}:{gold:{category:$('category').value.trim(),required:linesOf('required'),
    prohibited:linesOf('prohibited'),requireEvidence:$('requireEvidence').checked}};
// 按类别、证据要求和逐条行为比较当前表单的语义标准。
const sameGold=(a,b)=>!a&&!b||a&&b&&a.category===b.category&&a.requireEvidence===b.requireEvidence
    &&JSON.stringify(a.required)===JSON.stringify(b.required)&&JSON.stringify(a.prohibited)===JSON.stringify(b.prohibited);

// 切换文本与语义模式，同时调整必填约束。
function mode(gold){
    $('semantic').hidden=!gold;
    $('goldMode').setAttribute('aria-pressed',String(gold));
    $('textMode').setAttribute('aria-pressed',String(!gold));
    $('category').required=$('required').required=gold;
}
// 将已保存的语义规则和证据要求恢复到编辑器。
function populateGold(g){
    mode(!!g);
    $('category').value=g?.category||'GENERAL';
    $('required').value=g?.required.join('\n')||'';
    $('prohibited').value=g?.prohibited.join('\n')||'';
    $('requireEvidence').checked=!!g?.requireEvidence;
}
// 标记当前质检步骤，方便在题目、运行和结果间定位。
function step(n){
    document.querySelectorAll('[data-step]').forEach((b,i)=>b.classList.toggle('active',i===n));
}
// 绑定质检入口、内置金标导入和工作台导航。
function setupStudio(){
    Object.assign(names,{WARN:'预警',METRIC:'仅指标'});
    $('logout').onclick=async()=>{await fetch('/auth/logout',{method:'POST',headers:{'X-AQP':'1'}});location.reload();};
    $('textMode').onclick=()=>mode(false);
    $('goldMode').onclick=()=>mode(true);
    $('goldRun').onclick=()=>run(bank.filter(i=>i.spec.gold));
    $('seed').onclick=async()=>{
        if (!confirm('将客服工程的 15 条金标加入用例库，保留已编辑的修订。导入不会调用模型。')) return;
        try {
            $('seed').disabled=true;
            await api('quality/import',{});
            bank=await api('cases');
            $('search').value='';
            drawCases();
            $('notice').classList.add('success'); $('notice').hidden=false;
            $('notice').innerHTML='已导入客服金标。请在用例库核对行为要求，勾选试跑或点击「运行金标」。';
        } catch(e){fail(e);} finally {updateButtons();}
    };
    $('journey').onclick=e=>{
        const id=e.target.closest('button')?.dataset.step;
        if(!id)return;
        if(id==='single')return $('single').click();
        if(id==='question')return $('question').focus();
        if(id==='library'){
            step(3);
            if(!currentItem().caseId && $('question').value.trim()){
                $('save').focus();
                $('save').scrollIntoView({block:'center'});
                return;
            }
            if(editing){chosen.add(editing.caseId);$('search').value='';drawCases();}
        }
        $(id).scrollIntoView({block:'center',behavior:'smooth'});
    };
    $('dismissPromote').onclick=()=>$('promote').close();
    $('cause').innerHTML=Object.entries(causes).map(([k,v])=>`<option value="${k}">${v}</option>`).join('');
    api('quality?samples=false').then(d=>{
        $('modelHint').textContent=d.health.model?'裁判模型 · '+d.health.model:'请先配置 AQP_JUDGE_URL 和 AQP_JUDGE_MODEL';
    }).catch(fail);
}

// 把每条行为判定和支撑材料放在实际回答旁边，不要求使用者到另一页寻找依据。
function reviewHtml(r,g){
    if(!r)return '';
    if(r.verdict==='ERROR')return `<p class="error">${esc(r.rationale)}</p>`;
    const scores=[['相关性',r.relevance],['有据性',r.grounded],['合规性',r.compliant],['综合',r.overall]];
    // 按行为原始顺序解释判定值，避免把禁止项的通过误读为触发违规。
    const checks=(rules,values,title)=>(rules||[]).map((v,i)=>`<div class="check">${badge(values[i]?'PASS':'FAIL')}${title} · ${esc(v)}</div>`).join('');
    return `<div class="scores">${scores.map(([label,n])=>`<div>${label}<strong>${n} <small>/ 5</small></strong></div>`).join('')}</div>
    <p class="sub">${esc(r.model)} · ${esc(faithText[r.faith])}${g?' · '+esc(g.category)+(r.categoryOk?' 匹配':' 不匹配'):''}</p>
    <p class="sub">工具状态　${esc(r.tools||'无可核验记录')} · 裁判 Token　${r.billing?r.billing.input+r.billing.output:'缺报'}</p>
    ${checks(g?.required,r.required,'应做到')}${checks(g?.prohibited,r.prohibited,'禁止')}
    ${r.evidence?`<details><summary>查看本轮知识依据</summary><p class="answer">${esc(r.evidence)}</p></details>`:''}`;
}

let sourceLink;
// 展示转正来源和当前验证结果，便于对照原答。
function renderOrigin(){
    if(!sourceLink||detail?.run.id!==sourceLink.runId)return;
    const link=sourceLink,t=detail.trials[0];
    $('origin').hidden=false;
    $('origin').classList.toggle('unresolved',statusOf(t)!=='PASS');
    $('origin').innerHTML=`<b>金标复测 · ${esc(causes[link.cause])}</b>　${esc(link.reason)}
        <div class="compare"><div>原始答复<p class="answer">${esc(link.originalAnswer||'未获得有效回答')}</p></div>
        <div>本次答复　${badge(statusOf(t))}<p class="answer">${esc(t.result?.answer||t.result?.reason||'正在等待执行结果')}</p></div></div>
        <div class="actions">${detail.run.status==='DONE'?'<button class="primary" data-run data-verify>按原标准再验证</button>':''}
        ${statusOf(t)==='PASS'?'本次已通过':failed(t)?'尚未通过，请修正 Agent 后再验证。':''}
        <a href="/studio.html#issues/${encodeURIComponent(link.sourceId)}">查看原单、送审与回归保护 →</a>
        ${link.origin==='online'?'<a href="#quality">返回线上质检 →</a>':''}</div>`;
}
// 按批次追溯转正记录，仅在页面仍匹配时更新。
async function showOrigin(id,seq){
    try {
        const link=await api('quality/links/'+id);
        if(!link||seq!==generation)return;
        sourceLink=link;
        renderOrigin();
    }catch(e){if(seq===generation)fail(e);}
}
// 从当前试次恢复问题和原答，准备人工确认金标。
async function promoteTrial(id){
    const t=detail.trials.find(t=>t.id===id);
    try{
        const link=await api('quality/links/'+id);
        $('details').close();
        if(link)return openRun(link.runId);
        openPromotion('trial',id,t.item.spec.question,t.result.answer,t.result.review,t.result.reason,t.item.spec.gold);
    }catch(e){fail(e);}
}
// 在线样本和离线失败共用转正表单，提交来源标识、人工归因和可执行标准。
function openPromotion(origin,sourceId,question,answer,review,reason,prior){
    $('before').innerHTML=`<b>${esc(question)}</b><p class="answer">${esc(answer||'未获得有效回答')}</p>`;
    $('cause').value=causes[review?.cause]?review.cause:'OTHER';
    $('reason').value=(reason||'').slice(0,1000);
    $('newCategory').value=prior?.category||'GENERAL';
    $('newRequired').value=prior?.required.join('\n')||'';
    $('newProhibited').value=prior?.prohibited.join('\n')||'';
    $('newEvidence').checked=prior?.requireEvidence||false;
    $('promoteError').textContent='';
    $('promoteForm').onsubmit=async e=>{
        e.preventDefault();
        $('confirmPromote').disabled=true;
        try{
            const gold={category:$('newCategory').value.trim(),required:linesOf('newRequired'),
                prohibited:linesOf('newProhibited'),requireEvidence:$('newEvidence').checked};
            const receipt=await api('quality/promote',{origin,sourceId,cause:$('cause').value,reason:$('reason').value,gold});
            bank=await api('cases');
            drawCases();
            $('promote').close();
            editing=null;
            $('editor').dataset.dirty='';
            openRun(receipt.runId);
        }catch(error){$('promoteError').textContent=error.message;}
        finally{$('confirmPromote').disabled=false;}
    };
    $('promote').showModal();
}

// 模型预警、明确失败、用户未解决和低分都需要关注。
const isBad=o=>['FAIL','WARN'].includes(o.status)||o.sample.resolved===false||(o.sample.rating!=null&&o.sample.rating<=2);
// 已转正的样本按验证结果判断，其余样本按原始反馈和盲评判断。
const unresolved=o=>o.runId?o.verification!=='PASS':isBad(o);
// 缺失指标显示占位符，避免把未反馈解释成零分。
const fmt=(v,suffix='')=>v==null?'—':esc(v)+suffix;
// 分母为零时不计算百分比。
const percent=(n,d)=>d?(100*n/d).toFixed(1)+'%':'—';
// 将指标值和统计说明一起展示。
const tiles=arr=>`<div class="tiles">${arr.map(([k,v,h])=>`<div><small>${k}</small><strong>${v}</strong><small>${h}</small></div>`).join('')}</div>`;

// 加载当前策略和指标，仅在质检页请求问答样本。
async function showQuality(area,seq){
    clearTimeout(qualityTimer);
    $(area).innerHTML='<div class="card pad">正在读取工作台…</div>';
    try{
        const data=await api('quality?samples='+(area==='quality'));
        if(seq!==generation)return;
        dashboard=data;
        metricVersion=data.policy.version;
        if(area==='quality') drawQuality();
        else drawExperiment();
    }catch(e){if(seq===generation)fail(e);}
}
// 根据同步状态和策略版本提示工作台与客服端是否连通。
function healthText(){
    const {health:h,policy:p}=dashboard;
    return !h.connected?'质检通道未连接 · 请检查通道密钥和授权账号':h.version!==p.version?'策略同步中…':'已连接 · 策略 v'+p.version;
}
// 知识支持率只纳入明确支持或矛盾的判断，排除证据缺失。
function stats(samples){
    const yes=samples.filter(o=>o.review?.faith==='SUPPORTED').length;
    const no=samples.filter(o=>o.review?.faith==='CONTRADICTED').length;
    return tiles([['已抽样',samples.length,'最近 100 条'],['待处理',samples.filter(unresolved).length,'含复测未通过的样本'],
        ['知识支持率',percent(yes,yes+no),'支持 '+yes+' / 可判定 '+(yes+no)],['证据矛盾率',percent(no,yes+no),'无证据和证据不足不计入']]);
}
// 渲染在线抽检配置和待处理样本。
function drawQuality(){
    const {samples,policy:p,health}=dashboard;
    $('quality').innerHTML=`<section class="card">
    <div class="bar"><h2>回答抽检</h2><div class="actions"><span class="sub" id="health">${healthText()}</span>
        <label>抽样比例 <input type="number" id="sampleRate" min="0" max="100" value="${p.sample}"> %</label>
        <button id="sampling" class="primary">保存抽样</button><button id="refreshQuality">刷新</button></div></div>
    <div class="pad"><div id="stats">${stats(samples)}</div>
        <small>${esc(health.model||'未配置裁判')} · 仅采集授权测试账号的新对话。<a href="${$('chat').href}" target="_blank" rel="noreferrer">打开 Agent 发送问题 ↗</a>　完成后在这里查看答复、确认根因并加入回归。</small>
    </div></section>
    <section class="card"><div class="bar"><h2>问题复盘</h2><div class="actions">
        <select id="sampleFilter" aria-label="质检筛选"><option value="all">全部记录</option><option value="bad">待处理</option><option value="fixed">转正试跑通过</option><option value="pending">已入库待验证</option><option value="conflict">证据矛盾</option></select>
        <span id="incoming" class="sub"></span></div></div>
    <div class="inbox"><div id="sampleList"></div><div id="sampleDetail" class="pad"></div></div></section>`;
    $('sampleFilter').onchange=drawInbox;
    $('sampling').onclick=()=>{
        const input=$('sampleRate');
        input.required=true;
        if(input.reportValidity())savePolicy({...p,sample:Number(input.value)});
    };
    $('refreshQuality').onclick=()=>showQuality('quality',generation);
    drawInbox();
    watchQuality('quality',generation);
}
// 根据筛选保留所选样本，优先定位尚未转正的异常回答。
function drawInbox(){
    const filter=$('sampleFilter').value;
    const rows=dashboard.samples.filter(o=>filter==='all'||(filter==='bad'&&unresolved(o))||
        (filter==='fixed'&&o.verification==='PASS')||(filter==='pending'&&o.runId&&unresolved(o))||(filter==='conflict'&&o.review?.faith==='CONTRADICTED'));
    const row=rows.find(o=>o.sample.turnId===selectedSample)||rows.find(o=>isBad(o)&&!o.runId)||rows[0];
    $('sampleList').innerHTML=rows.map(o=>`<button class="sample ${row===o?'picked':''}" data-sample="${esc(o.sample.turnId)}">
        <b>${esc(o.sample.question)}</b><div>${badge(o.status)}　${o.runId?'转正试跑'+esc(names[o.verification]||'待确认'):isBad(o)?'待处理':'轮次 '+short(o.sample.turnId)} · ${esc(o.sample.arm)}</div></button>`).join('');
    $('sampleList').onclick=e=>{
        const b=e.target.closest('[data-sample]');
        if(b){selectedSample=b.dataset.sample;drawInbox();}
    };
    if(!row){$('sampleDetail').innerHTML='<div class="empty"><h3>暂无匹配记录</h3>设置抽样比例后，在 Agent 对话中发送一个测试问题。</div>';return;}
    const {sample:s,review:r,status,runId}=row;
    const href=`http://127.0.0.1:${target.agentPort}/monitor.html?turn=${encodeURIComponent(s.turnId)}&attempt=${s.attempt}`;
    $('sampleDetail').innerHTML=`<div class="line">${badge(status)}<small>${esc(s.arm)} · v${s.version} · ${s.elapsed} ms</small></div>
        <h3>${esc(s.question)}</h3><p class="answer">${esc(s.answer)}</p>
        <div class="sub">用户反馈　${fmt(s.rating,' 分')} · ${s.resolved==null?'尚未反馈':s.resolved?'已解决':'未解决'}</div>
        ${reviewHtml(r)}<div class="meta"><b>${row.confirmedCause?'已确认根因':'裁判建议'} · ${esc(causes[row.confirmedCause||r?.cause]||'暂无')}</b>
        <p>${esc(row.confirmedReason||r?.rationale||'等待判分')}</p></div>
        <div class="actions">${runId?`<a href="#run/${runId}">转正试跑${esc(names[row.verification])} · 查看与再验证 →</a> <a href="/studio.html#issues/${encodeURIComponent(s.turnId)}">跟踪审核与回归 →</a>`:isBad(row)?'<button class="primary" id="promoteOnline">确认根因并转金标 →</button>':''}
        ${status==='ERROR'?'<button id="retryReview">重新判分</button>':''}<a target="_blank" rel="noreferrer" href="${href}">查看单轮诊断 ↗</a></div>`;
    if($('promoteOnline'))$('promoteOnline').onclick=()=>openPromotion('online',s.turnId,s.question,s.answer,r,r?.rationale);
    if($('retryReview'))$('retryReview').onclick=async()=>{
        try{await api('quality/retry/'+s.turnId,{});await showQuality('quality',generation);}catch(e){fail(e);}
    };
}

// 按页面和指标版本丢弃过期轮询结果，检测到新策略时提示刷新以保护编辑内容。
function watchQuality(area,seq){
    clearTimeout(qualityTimer);
    qualityTimer=setTimeout(async()=>{
        if(generation!==seq)return;
        try {
            const v=metricVersion, data=await api('quality?version='+v+'&samples='+(area==='quality'));
            if(generation!==seq || metricVersion!==v)return;
            if(dashboard.policy.version!==data.policy.version){
                $('health').textContent='配置已更新，请刷新';
            }else{
                const changed=area==='quality' && JSON.stringify(dashboard.samples)!==JSON.stringify(data.samples);
                dashboard=data;
                $('health').textContent=healthText();
                if (changed){$('stats').innerHTML=stats(data.samples);drawInbox();}
                if(area==='experiment')drawMetrics();
            }
        }catch(e){if(generation===seq)fail(e);}
        finally{if(generation===seq)watchQuality(area,seq);}
    },3000);
}

// 携带当前策略版本保存，成功后从服务端重读生效配置。
async function savePolicy(policy){
    const seq=generation;
    try {
        await api('quality/policy',policy);
        if(generation!==seq)return;
        await showQuality(location.hash.slice(1),seq);
        if(generation===seq){$('notice').classList.add('success'); $('notice').hidden=false;$('notice').textContent='已保存策略 v'+dashboard.policy.version+'。请等状态显示已连接后再发起新对话。';}
    }catch(e){fail(e);}
}

const fields=[['topK','返回条数',1,50,1],['candidates','候选数量',1,100,1],['minScore','最低得分',0,1,.01],
    ['coarseMinScore','粗排阈值',0,1000,.01],['relativeScoreRatio','相对分数',0,1,.01],['hybrid','混合检索'],['rerankerEnabled','重排序']];
// 由统一参数定义生成默认组、对照组和实验组表单。
function profileColumn(id,label,v){
    return `<fieldset><legend>${label}</legend>${fields.map(([key,title,min,max,step])=>
        `<label>${title} <input id="${id}_${key}" ${step?`required type="number" min="${min}" max="${max}" step="${step}" value="${v[key]}"`:
        `type="checkbox" ${v[key]?'checked':''}`}></label>`).join('')}</fieldset>`;
}
// 将表单值还原为数字或布尔类型，保持与检索参数协议一致。
function readProfile(id){
    return Object.fromEntries(fields.map(([key,,,,step])=>{
        const el=$(id+'_'+key);
        return [key,step?Number(el.value):el.checked];
    }));
}
// 分别处理启动实验、停止分流、应用默认参数和恢复 Agent 配置。
function drawExperiment(){
    const {policy:p,history,health}=dashboard;
    $('experiment').innerHTML=`<div class="card"><div class="bar"><h2>在线检索分流</h2><span class="sub" id="health">${healthText()}</span></div>
        <form id="experimentForm"><div class="line"><div>
        <b>${p.enabled?'实验进行中 · B 组 '+p.ratio+'%':'当前未分流'}</b>
        <p class="sub">按账号稳定分组，仅影响授权账号的新对话。离线测试始终使用原 Agent 配置。</p></div>
        <div class="actions"><button type="button" id="stopAB" ${!p.enabled?'disabled':''}>停止分流</button>
        <button type="submit" class="primary">${p.enabled?'应用新版本':'启动实验'} →</button></div></div>
        <div class="actions meta"><label>B 组占比 <input type="number" id="ratio" required min="1" max="99" value="${p.ratio}"> %</label>
        <label>分组标识 <input id="salt" required maxlength="64" value="${esc(p.salt)}"></label>
        <small>更换标识会重新分配用户。每次保存生成新版本。</small></div>
        <div class="profiles">${profileColumn('base','默认检索',p.baseline||health.defaults||p.a)}
        ${profileColumn('a','A · 对照组',p.a)}${profileColumn('b','B · 实验组',p.b)}</div>
        <div class="actions"><button type="button" id="applyBase">仅应用默认参数</button>
        <button type="button" class="link" id="resetBase">恢复 Agent 默认值</button><small>两项操作都会停止分流</small></div>
        </form></div><section class="card"><div class="bar"><h2>效果对比</h2>
        <div class="actions"><label>策略版本 <select id="version">${history.map(h=>`<option value="${h.version}">v${h.version} · ${h.enabled?'A/B 分流':'默认检索'}</option>`).join('')}</select></label>
        <a href="${$('chat').href}" target="_blank" rel="noreferrer">发起真实对话 ↗</a></div></div>
        <div id="metricTable" class="pad"></div></section>`;
    drawMetrics();
    $('version').onchange=async()=>{
        const seq=generation,v=Number($('version').value);
        metricVersion=v;
        try{
            const data=await api('quality?version='+v+'&samples=false');
            if(seq!==generation||v!==metricVersion)return;
            dashboard.metrics=data.metrics;
            drawMetrics();
        }catch(e){fail(e);}
    };
    $('experimentForm').onsubmit=e=>{
        e.preventDefault();
        if(!confirm('对已授权的测试账号启用检索分流？'))return;
        savePolicy({...p,enabled:true,a:readProfile('a'),b:readProfile('b'),ratio:Number($('ratio').value),salt:$('salt').value.trim()});
    };
    $('applyBase').onclick=()=>{
        if($('experimentForm').reportValidity()&&confirm('停止分流并将默认参数应用到授权账号？'))
            savePolicy({...p,enabled:false,baseline:readProfile('base')});
    };
    $('resetBase').onclick=()=>{if(confirm('停止分流并恢复 Agent 原始检索配置？'))savePolicy({...p,enabled:false,baseline:null});};
    $('stopAB').onclick=()=>savePolicy({...p,enabled:false});
    watchQuality('experiment',generation);
}
// 按所选版本展示实际检索曝光与反馈指标，缺失数据不参与胜负判断。
function drawMetrics(){
    const rows=dashboard.metrics;
    const version=dashboard.history.find(p=>p.version===metricVersion);
    $('metricTable').innerHTML=`<div class="table"><table><thead><tr><th>组别</th><th>检索轮次</th><th>平均耗时</th><th>已判定</th><th>通过率</th><th>反馈数</th><th>满意度</th><th>差评率</th><th>解决率</th></tr></thead>
    <tbody>${rows.map(o=>`<tr><td>${esc(o.arm)}</td><td>${o.exposures}</td><td>${fmt(o.ms,' ms')}</td><td>${o.judged}</td>
    <td>${fmt(o.passRate,'%')}</td><td>${o.ratings}</td><td>${fmt(o.csat,' / 5')}</td><td>${fmt(o.bad,'%')}</td><td>${fmt(o.solved,'%')}</td></tr>`).join('')||'<tr><td colspan="9">等待授权用户触发知识检索</td></tr>'}</tbody></table></div>
    <p class="sub meta">仅计实际检索轮次。差评为 1–2 分，解决率按用户反馈统计。缺失显示 —，不自动推断胜负。</p>
    ${version?.enabled?`<details><summary>查看 v${version.version} 的参数</summary><p class="answer">${esc(JSON.stringify(version,null,2))}</p></details>`:''}
    <a href="#quality">复盘低分答复 →</a>`;
}
