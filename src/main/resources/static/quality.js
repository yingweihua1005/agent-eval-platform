// 快测与质检共用一个隔离的表单区域，防止重名输入和事件污染外层工作台。
import { $, root, esc, badge, short, names, api, fail, run, generation, target, bank, detail, chosen, editing,
    currentItem, drawCases, updateButtons, statusOf, failed, openRun, syncBank } from './workbench.js';
export {goldFields,sameGold,populateGold,step,setupStudio,reviewHtml,renderOrigin,showOrigin,promoteTrial,showQuality};
// 离开视图后取消定时器，不再把迟到的质检结果填入下一批。
export function pauseQuality(){clearTimeout(qualityTimer);sourceLink=null}

// 与工作台共用题库、运行前检查、幂等提交和批次报告。页面仅保存未提交的表单状态。
let dashboard, selectedSample, qualityTimer, metricVersion;
const causes={INTENT:'理解或路由偏差',RETRIEVAL:'知识检索缺失',UNSUPPORTED:'回答缺少依据',BEHAVIOR:'未满足行为要求',POLICY:'合规问题',TOOL:'工具执行异常',SLOW:'响应过慢',OTHER:'其他'};
const faithText={SUPPORTED:'证据支持',CONTRADICTED:'与证据矛盾',INSUFFICIENT:'证据不足',NO_EVIDENCE:'无知识证据',UNKNOWN:'无法判断'};
// 一行对应一条行为要求，顺序与裁判返回的布尔数组一致。
const linesOf=id=>$(id).value.split('\n').map(x=>x.trim()).filter(Boolean);
// 仅语义模式提交标准答案，文本模式不会携带隐藏的旧判据。
const goldFields=()=>$('semantic').hidden?{}:{gold:{category:$('category').value.trim(),required:linesOf('required'),
    prohibited:linesOf('prohibited'),requireEvidence:$('requireEvidence').checked}};
// 按类别、证据要求和逐条行为比较当前表单的语义标准。
const sameGold=(a,b)=>!a&&!b||a&&b&&a.category===b.category&&a.requireEvidence===b.requireEvidence
    &&JSON.stringify(a.required)===JSON.stringify(b.required)&&JSON.stringify(a.prohibited)===JSON.stringify(b.prohibited);

// 切换文本与语义模式，同时调整必填约束。
function mode(gold){
    $('semantic').hidden=!gold;
    $('modeHelp').textContent=gold?'写清回答必须做到和禁止做的事。AI 评分会额外调用裁判模型。':'输入必含词和禁用词。两项都不填时仅查看回答。';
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
    root.querySelectorAll('[data-step]').forEach((b,i)=>b.classList.toggle('active',i===n));
}
// 绑定质检入口、内置标准答案导入和工作台导航。
function setupStudio(){
    Object.assign(names,{WARN:'预警',METRIC:'仅指标'});

    $('textMode').onclick=()=>mode(false);
    $('goldMode').onclick=()=>mode(true);
    $('goldRun').onclick=()=>run(bank.filter(i=>i.spec.gold));
    $('seed').onclick=async()=>{
        if (!confirm('将客服工程的 15 条标准答案加入用例库，保留已编辑的修订。导入不会调用模型。')) return;
        try {
            $('seed').disabled=true;
            await api('quality/import',{});
            syncBank(await api('cases'));
            $('search').value='';
            drawCases();
            $('notice').classList.add('success'); $('notice').hidden=false;
            $('notice').innerHTML='已导入客服标准答案。请在用例库核对行为要求，勾选试跑或点击「运行标准答案」。';
        } catch(e){fail(e);} finally {updateButtons();}
    };
    $('journey').onclick=e=>{
        const id=e.target.closest('button')?.dataset.step;
        if(!id)return;
        // 步骤栏只定位，实际执行留给用户核对题目后明确提交。
        if(id==='single'){
            $('single').scrollIntoView({block:'center'});
            return $('single').focus({preventScroll:true});
        }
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
    $('origin').innerHTML=`<b>标准答案复测 · ${esc(causes[link.cause])}</b>　${esc(link.reason)}
        <div class="compare"><div>原始答复<p class="answer">${esc(link.originalAnswer||'未获得有效回答')}</p></div>
        <div>本次答复　${badge(statusOf(t))}<p class="answer">${esc(t.result?.answer||t.result?.reason||'正在等待执行结果')}</p></div></div>
        <div class="actions">${detail.run.status==='DONE'?'<button class="primary" data-run data-verify>按原标准再验证</button>':''}
        ${statusOf(t)==='PASS'?'本次已通过':failed(t)?'尚未通过，请修正 Agent 后再验证。':''}
        <a href="#issues/${encodeURIComponent(link.sourceId)}">查看原单、送审与回归保护 →</a>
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
// 从当前单次执行恢复问题和原答，准备人工确认标准答案。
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
    $('onlineContext').hidden=origin!=='online';
    for(const id of ['priorChat','priorState','priorBasis'])$(id).value='';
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
            const receipt=await api('quality/promote',{origin,sourceId,cause:$('cause').value,reason:$('reason').value,gold,
                ...(origin==='online'?{context:$('priorChat').value.trim(),precondition:$('priorState').value.trim(),basis:$('priorBasis').value.trim()}:{})});
            syncBank(await api('cases'));
            drawCases();
            $('promote').close();
            syncBank(bank,true);
            $('editor').dataset.dirty='';
            openRun(receipt.runId);
        }catch(error){$('promoteError').textContent=error.message;}
        finally{$('confirmPromote').disabled=false;}
    };
    $('promote').showModal();
}

// 模型预警、明确失败、用户未解决和低分都需要关注。
const isBad=o=>o.humanFailed||['FAIL','WARN','INCIDENT'].includes(o.status)||o.sample.resolved===false||(o.sample.rating!=null&&o.sample.rating<=2);
// 已转正的样本按验证结果判断，其余样本按原始反馈和无标准答案评分判断。
const unresolved=o=>o.runId?o.verification!=='PASS':isBad(o);
// 缺失指标显示占位符，避免把未反馈解释成零分。
const fmt=(v,suffix='')=>v==null?'—':esc(v)+suffix;
// 分母为零时不计算百分比。
const percent=(n,d)=>d?(100*n/d).toFixed(1)+'%':'—';
// 将指标值和统计说明一起展示。
const tiles=arr=>`<div class="tiles">${arr.map(([k,v,h])=>`<div><small>${k}</small><strong>${v}</strong><small>${h}</small></div>`).join('')}</div>`;

let samplePage=0, sampleStatus='', sampleDate='', sampleEnd='', sampling, loadNo=0;
const ruleTypes={NORMAL:'普通问答',REFUND:'退款关键词',TOOL_ERROR:'工具异常',BAD:'用户评分 ≤ 2',UNRESOLVED:'未解决',SLOW:'慢响应或超时',FAILED:'失败或中断'};
// 按本地自然日生成半开时间区间，不以同步时间代替业务发生时间。
function querySamples(){
    const turn=location.hash.match(/^#quality\/([a-f0-9-]{36})$/)?.[1];
    if(turn)return '&turn='+turn;
    const start=sampleDate?new Date(sampleDate+'T00:00:00'):null;
    const end=sampleEnd?new Date(sampleEnd+'T00:00:00'):null;
    return '&page='+samplePage+'&status='+sampleStatus+(start?'&from='+start.getTime():'')+(end?'&until='+end.setDate(end.getDate()+1):'');
}
// 时间输入使用浏览器时区，传输和保存均使用毫秒时间戳。
function dateInput(ms){
    return ms?new Date(ms-new Date(ms).getTimezoneOffset()*60000).toISOString().slice(0,19):'';
}
// 新规则保持关闭，管理员明确开启才会生效。
function ruleFields(r){
    return `<fieldset class="actions"><label>名称<input name="name" maxlength="60" required value="${esc(r.name)}"></label>
    <label>条件<select name="type">${Object.entries(ruleTypes).map(([k,v])=>`<option value="${k}" ${k===r.type?'selected':''}>${v}</option>`).join('')}</select></label>
    ${[['percent','比例 %',0,100],['priority','优先级',1,999],['daily','每日上限',1,1000000],['slowMs','慢响应毫秒',0,3600000]].map(([key,v,min,max])=>`<label>${v}<input type="number" name="${key}" required min="${min}" max="${max}" value="${r[key]}"></label>`).join('')}
    <label>生效<input type="datetime-local" step="1" name="from" value="${dateInput(r.from)}"></label>
    <label>截止<input type="datetime-local" step="1" name="until" value="${dateInput(r.until)}"></label>
    <label><input type="checkbox" name="enabled" ${r.enabled?'checked':''}>启用</label>
    <button type="button" data-remove>移除</button></fieldset>`;
}
// 名单只向管理员加载。只提交显式字段，保存冲突时保留当前表单供核对。
function samplingForm(){
    if(!target.admin)return;
    const {plan,history,port}=sampling;
    $('samplingBox').innerHTML=`<details><summary>抽检策略 · Agent ${port} · 已发布 v${plan.version}</summary>
    <form id="samplingPlan"><label>已获授权的 Agent 登录名，每行一个。留空关闭采集和实验分组
    <textarea id="accounts" rows="3">${esc(plan.accounts.join('\n'))}</textarea></label>
    <p>优先级数字越小越先匹配，首条命中后即使额度已满也不再匹配。需要优先保留中断时，请将失败规则排在业务规则前。每日按规则名计数。差评和未解决仅对尚未入样的轮次补采。失联超过一天停止新采集。</p>
    <div id="rules">${plan.rules.map(ruleFields).join('')}</div><div class="actions"><button type="button" id="addRule">添加规则</button>
    <button class="primary" type="submit">发布抽检策略</button><span id="publishError" role="alert"></span></div></form>
    <details><summary>最近发布记录</summary>${history.map(h=>`<details><summary>v${h.version} · ${esc(h.actor)} · ${esc(h.created_at)}</summary><pre>${esc(JSON.stringify(JSON.parse(h.config),null,2))}</pre></details>`).join('')}</details></details>`;
    $('addRule').onclick=()=>$('rules').insertAdjacentHTML('beforeend',ruleFields({name:'',type:'NORMAL',priority:1+Math.max(0,...Array.from($('rules').querySelectorAll('[name=priority]'),x=>Number(x.value))),percent:10,daily:100,slowMs:10000}));
    $('rules').onclick=e=>{if(e.target.hasAttribute('data-remove'))e.target.closest('fieldset').remove()};
    if(!dashboard.health.exchange)$('samplingPlan').querySelector('button[type=submit]').disabled=true;
    $('samplingPlan').onsubmit=async e=>{
        e.preventDefault();
        const rules=Array.from($('rules').children,f=>{
            const el=f.elements;
            const r={name:el.namedItem('name').value.trim(),type:el.namedItem('type').value,enabled:el.namedItem('enabled').checked};
            for(const key of ['percent','priority','daily','slowMs'])r[key]=Number(el.namedItem(key).value);
            for(const key of ['from','until'])r[key]=Date.parse(el.namedItem(key).value)||0;
            return r;
        });
        const accounts=$('accounts').value.trim().split(/[\s,，]+/).filter(Boolean);
        if(!confirm(`确认发布 ${accounts.length} 个授权账号、${rules.length} 条规则？`))return;
        const seq=generation;
        try{
            await api('management/sampling',{version:plan.version,accounts,rules});
            if(generation===seq)await showQuality('quality',seq);
        }catch(error){if($('publishError'))$('publishError').textContent=error.message}
    };
}

// 加载当前策略和指标，仅在质检页请求问答样本。
async function showQuality(area,seq){
    if(area==='quality'&&location.hash==='#quality'){
        const f=history.state?.samples||{};
        samplePage=f.page||0;sampleDate=f.from||'';sampleEnd=f.end||'';sampleStatus=f.status||'';
    }
    clearTimeout(qualityTimer);
    $(area).innerHTML='<div class="card pad">正在读取工作台…</div>';
    try{
        const ticket=++loadNo;
        const [data,config]=await Promise.all([api('quality?samples='+(area==='quality')+querySamples()),
            area==='quality'&&target.admin?api('management/sampling'):null]);
        if(seq!==generation||ticket!==loadNo)return;
        sampling=config;
        dashboard=data;
        metricVersion=data.policy.version;
        if(area==='quality') drawQuality();
        else drawExperiment();
    }catch(e){if(seq===generation)fail(e);}
}
// 根据同步状态和策略版本提示工作台与客服端是否连通。
function healthText(){
    const {health:h,policy:p}=dashboard;
    if(!h.exchange)return '当前目标未接入线上质检交换通道，可查看历史记录和配置';
    return (h.failures>=3?'同步告警 · 连续失败 '+h.failures+' 次':!h.connected?'质检通道未连接':h.version!==p.version||sampling&&sampling.plan.version!==h.samplingVersion?'配置同步中':'已连接 · '+(h.experimenting?'分流中':p.enabled?'未分流，请核对授权和到期时间':'默认检索'))+
        ' · 抽检 v'+h.samplingVersion+' · 有效账号 '+h.matched+' · 待确认 '+(h.pending<0?'未知':h.pending)+' · 最近同步 '+(h.synced?new Date(h.synced).toLocaleTimeString():'暂无');
}
// 知识支持率只纳入明确支持或矛盾的判断，排除证据缺失。
function stats(samples){
    const yes=samples.filter(o=>o.review?.faith==='SUPPORTED').length;
    const no=samples.filter(o=>o.review?.faith==='CONTRADICTED').length;
    return tiles([['本页样本',samples.length,'每页最多 25 条'],['待处理',samples.filter(unresolved).length,'含复测未通过的样本'],
        ['知识支持率',percent(yes,yes+no),'支持 '+yes+' / 可判定 '+(yes+no)],['证据矛盾率',percent(no,yes+no),'无证据和证据不足不计入']]);
}
// 渲染在线抽检配置和待处理样本。
function drawQuality(){
    const {samples,policy:p,health}=dashboard;
    $('quality').innerHTML=`<section class="card">
    <div class="bar"><h2>回答抽检</h2><div class="actions"><span class="sub" id="health">${healthText()}</span>
        <button id="refreshQuality">刷新</button></div></div>
    <div class="pad"><div id="samplingBox"></div><details class="sample-overview" ${matchMedia('(min-width:761px)').matches?'open':''}><summary>查看抽检指标和采集说明</summary><div id="stats">${stats(samples)}</div>
        <small>${esc(health.model||'未配置裁判')} · 仅采集授权账号的新对话。<a href="${$('chat').href}" target="_blank" rel="noreferrer">打开 Agent 发送问题 ↗</a>　完成后在这里查看答复、确认根因并加入回归。</small></details>
    </div></section>
    <section class="card"><div class="bar"><h2>问题复盘</h2><div class="actions">
        <input aria-label="开始日期" id="sampleDate" type="date" value="${esc(sampleDate)}"> 至 <input aria-label="结束日期" id="sampleEnd" type="date" value="${esc(sampleEnd)}">
        <select id="sampleFilter" aria-label="质检筛选">${Object.entries({'':'全部记录',BAD:'用户低分或未解决',PASS:'通过',FAIL:'不通过',WARN:'预警',INCIDENT:'问答异常',QUEUED:'等待评分',RUNNING:'评分中',ERROR:'评分出错'}).map(([v,l])=>`<option value="${v}" ${v===sampleStatus?'selected':''}>${l}</option>`).join('')}</select>
        <button id="lowSamples">只看用户低分或未解决</button><button id="clearSamples">清空筛选</button><button id="prevPage" ${samplePage?'':'disabled'}>上一页</button>第 ${samplePage+1} 页<button id="nextPage" ${dashboard.more?'':'disabled'}>下一页</button>
        <span id="incoming" class="sub"></span></div></div>
    <div class="inbox"><div id="sampleList"></div><div id="sampleDetail" class="pad"></div></div></section>`;
    samplingForm();
    // 翻页和改条件都重新查询，避免仅过滤已加载的几条记录。
    const reload=n=>{
        history.replaceState({samples:{page:n,from:sampleDate,end:sampleEnd,status:sampleStatus}},'');
        showQuality('quality',generation);
    };
    // 沿用服务端低分或未解决筛选，保留用户选定的日期范围。
    $('lowSamples').onclick=()=>{sampleStatus='BAD';reload(0)};
    $('clearSamples').onclick=()=>{sampleStatus=sampleDate=sampleEnd='';reload(0)};
    $('prevPage').onclick=()=>reload(samplePage-1);
    $('nextPage').onclick=()=>reload(samplePage+1);
    if(location.hash.startsWith('#quality/')){
        $('lowSamples').hidden=$('clearSamples').hidden=$('prevPage').hidden=$('nextPage').hidden=$('sampleEnd').hidden=$('sampleFilter').hidden=$('sampleDate').hidden=true;
        $('incoming').innerHTML='<a href="#quality">返回全部样本</a>';
    }
    $('sampleFilter').onchange=$('sampleDate').onchange=$('sampleEnd').onchange=()=>{
        sampleEnd=$('sampleEnd').value;
        if(sampleEnd&&$('sampleDate').value>sampleEnd){sampleEnd=history.state?.samples?.end||'';$('sampleEnd').value=sampleEnd;$('sampleDate').value=sampleDate;fail(Error('开始日期不能晚于结束日期'));return}

        sampleStatus=$('sampleFilter').value;sampleDate=$('sampleDate').value;reload(0);
    };
    $('refreshQuality').onclick=()=>reload(samplePage);
    drawInbox();
    watchQuality('quality',generation);
}
// 根据筛选保留所选样本，优先定位尚未转正的异常回答。
function drawInbox(){
    const rows=dashboard.samples;
    $('nextPage').disabled=!dashboard.more;
    const row=rows.find(o=>o.sample.turnId===selectedSample)||rows.find(o=>isBad(o)&&!o.runId)||rows[0];
    $('sampleList').innerHTML=rows.map(o=>`<button class="sample ${row===o?'picked':''}" data-sample="${esc(o.sample.turnId)}">
        <b>${esc(o.sample.question)}</b><div>${badge(o.status)}　${o.runId?'加入用例后试跑'+esc(names[o.verification]||'待确认'):isBad(o)?'待处理':'轮次 '+short(o.sample.turnId)} · ${esc(o.sample.arm)}</div></button>`).join('');
    $('sampleList').onclick=e=>{
        const b=e.target.closest('[data-sample]');
        if(b){selectedSample=b.dataset.sample;drawInbox();if(matchMedia('(max-width:760px)').matches)$('sampleDetail').scrollIntoView({block:'start'});}
    };
    if(!row){$('sampleDetail').innerHTML='<div class="empty"><h3>暂无匹配记录</h3>管理员发布抽检策略后，在 Agent 对话中发送一个测试问题。</div>';return;}
    const {sample:s,review:r,status,runId}=row;
    const href=`http://127.0.0.1:${target.agentPort}/monitor.html?turn=${encodeURIComponent(s.turnId)}&attempt=${s.attempt}`;
    $('sampleDetail').innerHTML=`<div class="line">${badge(status)}<small>${esc(s.arm)} · v${s.version} · ${s.elapsed} ms · 抽检 v${s.samplingVersion} · ${esc(s.rule||'历史记录')} · ${esc(s.outcome||'')} · ${s.occurredMs?new Date(s.occurredMs).toLocaleString():''}</small></div>
        <h3>${esc(s.question)}</h3><p class="answer">${esc(s.answer)}</p>
        <details><summary>原始证据与工具摘要</summary><pre>${esc(s.evidence||'无知识证据')}</pre><p>${esc(s.tools||'无工具记录')}</p></details>
        <div class="sub">用户反馈　${fmt(s.rating,' 分')} · ${s.resolved==null?'尚未反馈':s.resolved?'已解决':'未解决'}</div>
        ${reviewHtml(r)}<div class="meta"><b>${row.confirmedCause?'已确认根因':'裁判建议'} · ${esc(causes[row.confirmedCause||r?.cause]||'暂无')}</b>
        <p>${esc(row.confirmedReason||r?.rationale||'等待判分')}</p></div>
        <div class="actions">${runId?`<a href="#run/${runId}">加入用例后试跑${esc(names[row.verification])} · 查看与再验证 →</a> <a href="#issues/${encodeURIComponent(s.turnId)}">跟踪审核与回归 →</a>`:isBad(row)?'<button class="primary" id="promoteOnline">确认根因并转标准答案 →</button>':''}
        ${status==='ERROR'?'<button id="retryReview">重新判分</button>':''}${dashboard.health.exchange?`<a target="_blank" rel="noreferrer" href="${href}">查看单轮诊断 ↗</a>`:''}</div>`;
    if(!target.editable){for(const b of $('sampleDetail').querySelectorAll('button'))b.hidden=true;return;}
    if($('promoteOnline'))$('promoteOnline').onclick=()=>openPromotion('online',s.turnId,s.question,s.answer,r,r?.rationale);
    if($('retryReview'))$('retryReview').disabled=!dashboard.health.exchange;
    if($('retryReview'))$('retryReview').onclick=async()=>{
        try{await api('quality/retry/'+s.turnId,{});await showQuality('quality',generation);}catch(e){fail(e);}
    };
}

// 按页面和指标版本丢弃过期轮询结果，检测到新策略时提示刷新以保护编辑内容。
function watchQuality(area,seq){
    clearTimeout(qualityTimer);
    const ticket=loadNo;
    qualityTimer=setTimeout(async()=>{
        if(generation!==seq)return;
        try {
            const v=metricVersion, data=await api('quality?version='+v+'&samples='+(area==='quality')+querySamples());
            if(generation!==seq || ticket!==loadNo || metricVersion!==v)return;
            if(dashboard.policy.version!==data.policy.version){
                if(area==='experiment'&&dashboard.policy.enabled&&!data.policy.enabled){dashboard=data;drawExperiment();return;}
                if(area==='quality'){dashboard=data;$('health').textContent=healthText();drawInbox();return;}
                $('health').textContent='配置已更新，请刷新';
            }else{
                const changed=area==='quality' && JSON.stringify(dashboard.samples)!==JSON.stringify(data.samples);
                dashboard=data;
                $('health').textContent=healthText();
                if(area==='quality')$('nextPage').disabled=!data.more;
                if (changed){$('stats').innerHTML=stats(data.samples);drawInbox();}
                if(area==='experiment')drawMetrics();
            }
        }catch(e){if(generation===seq)fail(e);}
        finally{if(generation===seq&&ticket===loadNo)watchQuality(area,seq);}
    },3000);
}

// 携带当前策略版本保存，成功后从服务端重读生效配置。
async function savePolicy(policy){
    const seq=generation;
    try {
        await api('quality/policy',policy);
        if(generation!==seq)return;
        await showQuality(location.hash==='#baseline'?'experiment':location.hash.slice(1),seq);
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
        <b>${p.enabled?'实验已启动 · B 组 '+p.ratio+'%':'当前未分流'}</b>
        <p class="sub">按账号稳定分组，仅影响授权账号的新对话。离线测试始终使用原 Agent 配置。</p></div>
        <div class="actions"><button type="button" id="stopAB" ${!p.enabled?'disabled':''}>停止分流</button>
        <button type="submit" class="primary">启动实验 →</button></div></div>
        <div class="actions meta"><label>B 组占比 <input type="number" id="ratio" required min="1" max="99" value="${p.ratio}"> %</label>
        <label>截止时间<input id="expires" type="datetime-local" step="1" required value="${dateInput(p.expiresAt||Date.now()+7*86400000)}"></label>
        <label>分组标识 <input id="salt" required maxlength="64" value="${esc(p.salt)}"></label>
        <small>更换标识会重新分配用户。每次保存生成新版本。</small></div>
        <div class="pad"><b id="profileDiff" aria-live="polite"></b> <button type="button" id="undoProfile">撤销本页修改</button></div>
        <div class="profiles">${profileColumn('base','默认检索',p.baseline||health.defaults||p.a)}
        ${profileColumn('a','A · 对照组',p.a)}${profileColumn('b','B · 实验组',p.b)}</div>
        <div class="actions"><button type="button" id="applyBase">仅应用默认参数</button>
        <button type="button" class="link" id="resetBase">恢复 Agent 默认值</button><small>请先停止分流再修改默认参数</small></div>
        </form></div><section class="card"><div class="bar"><h2>效果对比</h2>
        <div class="actions"><label>策略版本 <select id="version">${history.map(h=>`<option value="${h.version}">v${h.version} · ${h.enabled?'A/B 分流':'默认检索'}</option>`).join('')}</select></label>
        <button id="restoreVersion" ${p.enabled||!target.editable?'disabled':''}>恢复所选参数（不分流）</button>
        <a href="${$('chat').href}" target="_blank" rel="noreferrer">发起真实对话 ↗</a></div></div>
        <div id="metricTable" class="pad"></div></section>`;
    // 独立的默认参数与 A/B 编辑视图共用同一策略版本，隐藏组不参与约束校验。
    const baseOnly=location.hash==='#baseline';
    const form=$('experimentForm');
    // 默认参数与打开页面时的值比较，实验参数直接对照 A 与 B，未保存修改只在浏览器计算。
    const original=readProfile('base');
    function showDifferences(){
        const left=baseOnly?original:readProfile('a'),right=readProfile(baseOnly?'base':'b');
        // 将开关和数值给出具体的改动前后值，保存前便可核对方向。
        const display=v=>typeof v==='boolean'?(v?'开启':'关闭'):v;
        const changed=fields.filter(([key])=>left[key]!==right[key])
            .map(([key,label])=>label+' '+display(left[key])+' → '+display(right[key]));
        $('profileDiff').textContent=(baseOnly?'待修改参数':'A 与 B 的差异')+' · '+(changed.join('、')||'无');
    }
    form.oninput=showDifferences;
    $('undoProfile').onclick=()=>{form.reset();showDifferences()};
    showDifferences();
    const cols=form.querySelectorAll('fieldset');
    cols.forEach((el,i)=>{el.hidden=el.disabled=(i===0)!==baseOnly});
    form.querySelector('.profiles').classList.toggle('baseOnly',baseOnly);
    form.querySelector('.meta').hidden=baseOnly;
    $('restoreVersion').onclick=()=>{
        const old=history.find(h=>h.version===Number($('version').value));
        if(old&&confirm('以新版本恢复所选参数，保持分流关闭？'))savePolicy({...old,version:p.version,sample:0,enabled:false,expiresAt:null});
    };
    for(const b of [form.querySelector('button[type=submit]'),$('applyBase'),$('resetBase')])b.disabled=p.enabled;
    $('expires').disabled=$('ratio').disabled=$('salt').disabled=baseOnly;
    $('applyBase').parentElement.hidden=!baseOnly;
    form.querySelector('button[type=submit]').hidden=baseOnly;
    if(baseOnly)$('experiment').querySelector('h2').textContent='默认检索参数';
    if(!health.exchange)$('restoreVersion').disabled=true;
    if(!target.editable||!health.exchange){
        for(const control of form.elements)control.disabled=true;
    }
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
        if(baseOnly || !target.editable)return;
        if(!confirm('对已授权的账号启用检索分流？'))return;
        savePolicy({...p,enabled:true,expiresAt:Date.parse($('expires').value),a:readProfile('a'),b:readProfile('b'),ratio:Number($('ratio').value),salt:$('salt').value.trim()});
    };
    $('applyBase').onclick=()=>{
        if($('experimentForm').reportValidity()&&confirm('将默认参数应用到授权账号？'))
            savePolicy({...p,enabled:false,baseline:readProfile('base')});
    };
    $('resetBase').onclick=()=>{if(confirm('恢复 Agent 原始检索配置？'))savePolicy({...p,enabled:false,baseline:null});};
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
    // 质检与分流面板使用独立样式树，窄屏卡片需要在此处为数据单元格绑定表头。
    const table=$('metricTable').querySelector('table');
    for(const row of table.tBodies[0].rows)for(const cell of row.cells){
        if(cell.colSpan===1)cell.dataset.title=table.tHead.rows[0].cells[cell.cellIndex].textContent;
    }
}
