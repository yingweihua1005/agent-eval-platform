import {goldFields,sameGold,populateGold,step,setupStudio,reviewHtml,renderOrigin,showOrigin,promoteTrial,showQuality,pauseQuality} from './quality.js';
// 单页壳负责路由与登录。子树只容纳原快测和线上质检的输入、对话框及结果。
const root=document.getElementById('quick').attachShadow({mode:'open'});
root.append(document.getElementById('quickTemplate').content.cloneNode(true));
export { $, root, esc, badge, short, names, api, fail, run, generation, target, bank, detail, chosen, editing,
    currentItem, drawCases, updateButtons, statusOf, failed, openRun };
// 更新题库时由所属模块写入，避免跨模块直接修改导入绑定。
export function syncBank(items,clear=false){bank=items;if(clear)editing=null}

// 按固定编号读取工作台控件。
const $ = id => root.getElementById(id);
// 将用户问题、回答和服务消息转义后再插入模板。
const esc = value => String(value ?? '').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')
    .replaceAll('"','&quot;').replaceAll("'",'&#39;');
const names = {INCIDENT:'问答异常',PASS:'通过',FAIL:'失败',UNKNOWN:'暂时无法判断',ERROR:'执行错误',QUEUED:'排队中',RUNNING:'执行中',
    CANCELLING:'取消中',CANCELLED:'已取消',DONE:'已完成'};
// 统一展示单次执行状态和判分结论。
const badge = state => `<span class="badge ${esc(state)}">${esc(names[state] || state)}</span>`;
// 缩短列表中的标识，接口请求仍使用完整编号。
const short = id => esc(id.slice(0,8));
// 更新当前操作提示，避免沿用上一次成功状态。
const notice = msg => {
    $('notice').classList.remove('success');
    $('notice').hidden = !msg;
    $('notice').textContent = msg;
};
// 优先展示接口返回的失败原因，连接异常时使用统一提示。
const fail = e => notice(e.message || '服务未连接，请重试');
// 支持中英文逗号和换行，去空并按首次出现顺序去重。
const words = value => [...new Set(value.split(/[,，\n]/).map(s=>s.trim()).filter(Boolean))];
// 同时读取关键词检查和当前模式开启的语义标准。
// 快速编辑器未展示的维护信息和过程判据随原修订保留。
const readSpec = () => ({...editing?.spec,gold:goldFields().gold,question:$('question').value.trim(),must:words($('must').value),forbid:words($('forbid').value)});
// 比较当前编辑器支持的题面与判据，判断能否沿用原修订。
const sameSpec = (a,b) => sameGold(a.gold,b.gold) && a.question===b.question && JSON.stringify(a.must)===JSON.stringify(b.must)
    && JSON.stringify(a.forbid)===JSON.stringify(b.forbid);
// 未入库的用例用空题号和零修订表示。
const temporary = spec => ({caseId:null,revision:0,spec});
// 改过题目或规则但尚未保存时按临时题运行，避免把旧修订号写入新内容。
const currentItem = () => editing && sameSpec(editing.spec,readSpec()) ? editing : temporary(readSpec());
// 取消中的批次仍可能有已发出的单次执行，需继续轮询。
const inFlight = status => ['QUEUED','RUNNING','CANCELLING'].includes(status);
// 单次执行完成前显示执行状态，完成后优先展示判分结果。
const statusOf = t => t.result?.verdict || t.status;
// 只将失败和执行错误列为部分复测候选。
const failed = t => ['FAIL','ERROR'].includes(statusOf(t));
const chosen = new Set();
let bank=[], editing, target, detail, parentDetail, poll, generation=0, busy=false, filter='', evidenceId, runningId;
let pending = null, selectedTrial = null, pendingSave = null;
let suites=[], freezing=[], freezeIntent;

// 写请求携带工作台标记，支持用同一操作键安全重试。
async function api(path, body, intent) {
    const headers = {};
    if (body) {
        headers['X-AQP']='1';
        headers['Content-Type']='application/json';
        if (intent) headers['Idempotency-Key']=intent;
    }
    const response = await fetch('/aqp/v1/'+path,{
        headers,method:body?'POST':'GET',body:body?JSON.stringify(body):undefined,
        signal:AbortSignal.timeout(12000)
    });
    if (response.status===401) { location.reload(); throw Error('请重新登录'); }
    const text = await response.text();
    let data;
    try { data=text ? JSON.parse(text) : null; } catch { throw Error('服务响应格式异常'); }
    if (!response.ok) throw Error(data?.message || ({
        400:'输入超出限制，每种规则最多 24 条、每条 200 字',401:'请重新登录',403:'没有操作权限',
        404:'记录不存在',409:'请核对当前修订',503:'服务暂不可用'
    })[response.status] || '请求失败，请核对运行记录');
    return data;
}

// 根据目标就绪情况、当前请求和已选题数更新可执行操作。
function updateButtons() {
    const locked = !!runningId || busy || !target;
    $('single').disabled=locked;
    $('fillQuote').disabled=locked;
    $('goldRun').disabled=locked || !bank.some(i=>i.spec.gold);
    $('goldRun').textContent='运行标准答案 · '+bank.filter(i=>i.spec.gold).length;
    $('seed').disabled=busy || !target;
    $('save').disabled=busy || !target;
    $('all').disabled=locked || !bank.length;
    $('freeze').disabled=busy || !chosen.size;
    $('dailyRun').disabled=locked || !suites.length;
    $('all').textContent=`运行全部用例 · ${bank.length}`;
    $('selected').disabled=locked || !chosen.size;
    $('selected').textContent=`运行所选 · ${chosen.size}`;
    root.querySelectorAll('[data-run]').forEach(b=>b.disabled=locked);
    $('controls').hidden=$('test').hidden;
}

// 恢复题目修订与判据，重置编辑标记以便识别后续修改。
function loadItem(item,focus=true) {
    $('editor').dataset.dirty='';
    populateGold(item?.spec.gold);
    editing=item?.caseId ? item : null;
    $('question').value=item?.spec.question || '';
    $('must').value=item?.spec.must.join('，') || '';
    $('forbid').value=item?.spec.forbid.join('，') || '';
    $('revision').textContent=editing ? `${editing.caseId.slice(0,8)} · 修订 ${editing.revision}` : '临时题';
    $('save').textContent=editing ? '保存新修订' : '保存到题库';
    previewQuestion();
    if(focus) $('question').focus();
}

// 根据当前搜索条件计算可见题目，保留筛选范围外的勾选。
function visibleCases() {
    const k=$('search').value.trim().toLowerCase();
    return bank.filter(({spec})=>[spec.question,...spec.must,...spec.forbid,...(spec.gold?.required||[]),...(spec.gold?.prohibited||[]),spec.gold?.category||""].some(s=>s.toLowerCase().includes(k)));
}

// 按可见用例重绘题库和修订标识。
function drawCases() {
    const visible=visibleCases();
    $('count').textContent=`${visible.length} / ${bank.length}`;
    $('cases').innerHTML=visible.map(({caseId:id,revision,spec})=>`<tr>
        <td><input type="checkbox" data-pick="${id}" aria-label="选择 ${esc(spec.question)}" ${chosen.has(id)?'checked':''}></td>
        <td>${spec.gold?'<span class="badge gold">标准答案</span> ':''}${esc(spec.question)}</td><td>v${revision}</td><td>${esc([...(spec.gold?.required||[]),...spec.must].join('、')||'—')}</td>
        <td>${esc([...(spec.gold?.prohibited||[]),...spec.forbid].join('、')||'—')}</td><td><button class="link" data-edit="${id}">载入</button>
        <button class="link" data-run="${id}">试跑</button></td></tr>`).join('') ||
        `<tr><td colspan="6">${bank.length?'没有匹配的用例':'填写上方问题并保存，即可勾选批量运行。'}</td></tr>`;
    updateSelection();
}

// 勾选变化后同步选择计数和批量操作入口。
function updateSelection() {
    const items=visibleCases(), picked=items.filter(c=>chosen.has(c.caseId)).length;
    $('pickAll').checked=!!items.length && picked===items.length;
    $('pickAll').indeterminate=picked>0 && picked<items.length;
    updateButtons();
}

// 保存请求超时后，相同编辑内容复用同一个提交键，避免多追加一次修订。
async function save() {
    if (!$('editor').reportValidity())return;
    if (busy || !$('question').value.trim()) return notice('请填写客户问题');
    busy=true;
    updateButtons();
    const spec=readSpec();
    try {
        const payload={...temporary(spec),...editing,spec};
        const key=JSON.stringify(payload);
        if (pendingSave?.key!==key) pendingSave={key,intent:crypto.randomUUID()};
        const saved=await api('cases',payload,pendingSave.intent);
        pendingSave=null;
        bank=[saved,...bank.filter(i=>i.caseId!==saved.caseId)];
        $('search').value='';
        if (sameSpec(readSpec(),spec)) loadItem(saved);
        drawCases();
        $('notice').classList.add('success');
        $('notice').hidden=false;
        $('notice').innerHTML='已保存到用例库 · 修订 '+saved.revision+'　<button class="link" data-run="'+saved.caseId+'">立即试跑 →</button>';
    } catch(e) { fail(e); }
    finally {busy=false;updateButtons();}
}

// 刷新固定题集选项，供快速测试按单个题集复跑。
function drawSuites() {
    $('daily').hidden=!suites.length;
    $('suite').replaceChildren(...suites.map(s=>new Option(
        s.title+' · '+s.items.length+' 题 · '+s.id.slice(0,6),s.id)));
    updateButtons();
}

// 查看已有快照或用当前所选修订准备冻结确认。
function openSuite(suite) {
    freezing=suite ? suite.items : bank.filter(c=>chosen.has(c.caseId));
    freezeIntent=crypto.randomUUID();
    $('suiteItems').innerHTML=`<b>${esc(suite?.title||'确认选中的用例')} · ${freezing.length} 题</b>
        <p class="sub">保存时锁定题目和规则，之后的用例修改不会改变此题集。</p>`+
        freezing.map(i=>`<div class="check">${esc(i.spec.question)} · v${i.revision}
            ${i.spec.gold?'<div class="sub">标准答案 · '+esc(i.spec.gold.category)+' · 应做到 '+esc(i.spec.gold.required.join(' / '))+' · 禁止 '+esc(i.spec.gold.prohibited.join(' / ')||'—')+'</div>':''}
            <div class="sub">必含 ${esc(i.spec.must.join('、')||'—')}　禁用 ${esc(i.spec.forbid.join('、')||'—')}</div></div>`).join('');
    $('suiteError').textContent='';
    $('suiteTitle').value='';
    $('suiteForm').hidden=!!suite;
    $('snapshot').showModal();
}

$('freeze').onclick=()=>openSuite(null);
// 按快照编号读取冻结内容，避免混入题库后续修改。
const selectedSuite=()=>suites.find(s=>s.id===$('suite').value);
$('inspect').onclick=()=>openSuite(selectedSuite());
$('dismiss').onclick=()=>$('snapshot').close();
$('dailyRun').onclick=()=>run(selectedSuite().items,null,Number($('repeats').value),[],selectedSuite().id);
$('suiteForm').onsubmit=async e=>{
    e.preventDefault();
    $('confirmSuite').disabled=true;
    try {
        const snapshot=await api('suites',{title:$('suiteTitle').value.trim(),items:freezing},freezeIntent);
        suites=[snapshot,...suites.filter(s=>s.id!==snapshot.id)];
        drawSuites();
        $('snapshot').close();
        $('dailyRun').focus();
    } catch(e) { $('suiteError').textContent=e.message; }
    finally { $('confirmSuite').disabled=false; }
};

// 单题、选题、固定题集和复测共用运行前检查与提交。运行前检查本身不会调用 Agent。
async function run(items, parent=null, repeats=Number($('repeats').value),sourceTrials=[],snapshotId=null) {
    if (busy || runningId || !target) return;
    if (items.length>500 && !parent) return notice('单任务最多 500 题，请分组运行');
    if (!items.length || items.some(i=>!i.spec.question)) return notice('请先填写问题或选择题目');
    busy=true;
    updateButtons();
    notice('');
    try {
        const request={items,repeats,parentId:parent,sourceTrials,snapshotId};
        const preview=await api('runs/plan',request);
        if (preview.plan.build!==target.build || preview.plan.agentPort!==target.agentPort)
            throw Error('执行目标已改变，请刷新确认');
        if (preview.total>1 && !confirm(`预计问答 ${preview.total} 次、裁判最多 ${items.filter(i=>i.spec.gold).length*repeats} 次，实际费用未知。确认运行？`)) return;
        // 响应丢失时保留原键，收到批次编号后才允许把下一次点击视为新运行。
        if (pending?.digest!==preview.planDigest) pending={digest:preview.planDigest,key:crypto.randomUUID()};
        const submitted=await api('runs',{request,planDigest:preview.planDigest},pending.key);
        pending=null;
        runningId=submitted.runId;
        openRun(submitted.runId);
    } catch(e) {fail(e);}
    finally {busy=false;updateButtons();}
}

// 将上报的回答、规则检查、模型评审和诊断定位信息放在同一单次执行下。
function renderResult(t,inspected=false) {
    const {spec}=t.item;
    const r=t.result;
    const trace=r?.trace;
    const port=detail.run.plan.agentPort;
    const canLocate=trace?.receipt && target.agentPort===port && target.build===detail.run.plan.build;
    return `<div class="line"><b>${esc(spec.question)}</b>${badge(statusOf(t))}</div>
        ${r ? `<p class="answer">${esc(r.answer ?? (trace?(inspected?'原答已隐藏或不在授权范围内':'原答未展示，请查看执行详情'):r.reason))}</p>${r.answer||trace?esc(r.reason):''}` : '<p class="meta">尚无回答</p>'}
        ${(r?.checks||[]).map(c=>`<div class="check">${badge(c.passed?'PASS':'FAIL')}${!c.type||c.type==='LITERAL'?
            (c.required?'必含':'禁用')+'「'+esc(c.word)+'」 · '+(c.offset>=0?'命中':'未出现'):
            esc(c.word)+' · '+esc(c.detail)}</div>`).join('')}
        ${reviewHtml(r?.review,spec.gold)}
        <div class="meta sub">执行 ${short(t.id)} · ${t.elapsedMs==null?'未计时':t.elapsedMs+' ms'}
        ${trace?' · 第 '+trace.attemptNo+' 次尝试':''}</div>
        <div class="actions">${r && r.verdict!=='PASS' && !spec.gold?'<button data-promote-trial="'+t.id+'">分析并转标准答案</button>':''}
        <button data-reload="${t.id}">载入本题</button>
        ${trace && canLocate?`<a href="http://127.0.0.1:${port}/monitor.html?turn=${encodeURIComponent(trace.turnId)}&amp;attempt=${trace.attemptNo}" rel="noreferrer" target="_blank">查看单轮诊断 ↗</a>`:
        '<small>没有可定位的本机诊断</small>'}</div>`;
}

// 同一题目可重复执行多次，先确认样本和次序一致，再按位置统计变化。
function comparison() {
    if (!parentDetail || detail.run.status!=='DONE') return '';
    const a=parentDetail.run.plan,b=detail.run.plan;
    // 按原顺序比较完整用例，避免仅按题目文字误配修订。
    const items=p=>JSON.stringify(p.request.items);
    if (a.grader!==b.grader || a.request.repeats!==b.request.repeats || items(a)!==items(b)
        || a.agentPort!==b.agentPort) return '题目、重复策略或环境不同，仅展示本次结果';
    const changes=detail.trials.map((t,i)=>[statusOf(parentDetail.trials[i]),statusOf(t)]);
    const regressions=changes.filter(([x,y])=>x==='PASS'&&y==='FAIL').length;
    const fixed=changes.filter(([x,y])=>x==='FAIL'&&y==='PASS').length;
    const missing=changes.filter(pair=>pair.some(v=>!['PASS','FAIL'].includes(v))).length;
    return `与原批逐次对比 · 新增失败 ${regressions} · 转为通过 ${fixed} · 无法判定 ${missing}`;
}

// 分开展示执行进度和已返回的判分结果，刷新后尽量保留所选单次执行。
function renderReport() {
    const {run:r,trials}=detail;
    const active=inFlight(r.status);
    // 分支保留原始批次详情，整对分析、复现和诊断统一回到有版本约束的入口。
    const arm=r.plan.comparison;
    const pinned=arm||r.plan.request.versionId;
    const returned=trials.filter(t=>t.result);
    // 仅按已返回单次执行计数，排队项不能提前算作通过。
    const count=s=>returned.filter(t=>statusOf(t)===s).length;
    const totals=['PASS','FAIL','ERROR','UNKNOWN'].map(k=>names[k]+' '+count(k)).join('　');
    const retry=trials.filter(failed);
    $('state').innerHTML=`${short(r.id)}　${badge(r.status)}`;
    const graded=count('PASS')+count('FAIL');
    const rate=graded ? (count('PASS')*100/graded).toFixed(1)+'%' : '—';
    $('summary').innerHTML=`<div class="line"><b>已返回 ${returned.length}/${trials.length}</b>
        ${active?'<button id="cancel" class="link" '+(r.status==='CANCELLING'?'disabled':'')+'>'+(arm?'取消两侧运行':'取消运行')+'</button>':
        r.status==='DONE'?`<strong>已判定 ${graded} 项 · 通过率 ${rate}</strong>`:''}</div>
        <small>${totals}</small><progress value="${returned.length}" max="${trials.length}"></progress>`;
    const shown=trials.find(t=>t.id===selectedTrial)||returned.at(-1)||trials[0];
    $('outputTitle').textContent=trials.length>1?'执行结果 · 第 '+shown.position+' 项':'执行结果';
    $('answer').innerHTML=renderResult(shown);
    // 汇总结果不含受控原答。只对当前选中的已完成试次取证，不把正文写回批次或导出数据。
    if(!active && shown.result?.trace && shown.result.answer==null)showAnswer(shown);
    renderOrigin();
    step(active?1:2);
    if (!active && !selectedTrial) $('answer').scrollTop=0;
    $('report').hidden=false;
    $('report').innerHTML=`<div class="bar"><h2>逐题报告</h2><div class="actions">
        ${r.plan.request.parentId?`<a href="#run/${r.plan.request.parentId}">原批 ${short(r.plan.request.parentId)}</a>`:''}
        ${arm?`<a href="#duels/${esc(arm.id)}/${esc(shown.id)}">双版本分析与重跑</a>`:''}
        ${pinned?`<a href="#report/${esc(r.id)}">原版本报告与诊断${retry.length?' · 复现失败':''}</a>`:r.status==='DONE'?`<button data-run id="again">整批重跑</button>
            ${retry.length?`<button class="primary" data-run id="retry">复测失败与错误 · ${retry.length} 项</button>`:''}`:''}
        <select id="filter" aria-label="判定筛选"><option value="">全部判定</option>${['PASS','FAIL','ERROR','UNKNOWN'].map(k=>`<option value="${k}">${names[k]}</option>`).join('')}</select>
        </div></div><div class="pad sub">${esc(r.plan.build)} · 每题 ${r.plan.request.repeats} 次 · ${new Date(r.created).toLocaleString()}
        · 计划 ${short(r.digest)} ${r.plan.request.snapshotId?' · 题集 '+short(r.plan.request.snapshotId):''}　${comparison()}</div><div class="table"><table><thead><tr><th>#</th><th>问题</th><th>执行</th><th>判定</th><th>耗时</th><th>操作</th></tr></thead>
        <tbody id="rows"></tbody></table></div>`;
    $('filter').value=filter;
    $('filter').onchange=()=>{filter=$('filter').value;drawRows();};
    drawRows();
    updateButtons();
}

// 只更新仍在展示的原节点，避免切题、切页或登录过期后迟到的证据覆盖其他试次。
async function showAnswer(trial){
    const answer=$('answer').querySelector('.answer');
    const seq=generation;
    answer.textContent='正在核对原答…';
    try{
        const row=await api('trials/'+trial.id+'/evidence');
        if(seq===generation && answer.isConnected && row.id===trial.id)
            answer.textContent=row.result?.answer||'原答已隐藏或不在授权范围内';
    }catch(e){
        if(seq===generation && answer.isConnected)answer.textContent='暂时无法读取原答 · '+e.message;
    }
}

// 按筛选条件重绘单次执行列表，点击后使用单次执行编号读取详情。
function drawRows() {
    $('rows').innerHTML=detail.trials.filter(t=>!filter||statusOf(t)===filter).map(t=>`<tr>
        <td>${t.position}</td><td><button class="link question" data-show="${t.id}">${esc(t.item.spec.question)}</button></td><td>${short(t.id)}</td><td>${badge(statusOf(t))}</td>
        <td>${t.elapsedMs==null?'—':t.elapsedMs+' ms'}</td><td><button class="link" data-detail="${t.id}">执行详情</button></td>
        </tr>`).join('')||'<tr><td colspan="6">暂无匹配结果</td></tr>';
}

// 切换到指定批次，已在该页面时主动重新读取。
function openRun(id) {
    const hash='#run/'+id;
    if (location.hash===hash) route();
    else location.hash=hash;
}

// 页面切换后丢弃上一个批次的迟到响应，避免旧结果覆盖当前面板。
async function route() {
    const seq=++generation;
    clearTimeout(poll);
    $('details').close();
    const area=location.hash==='#baseline'?'experiment':location.hash.slice(1).split('/')[0];
    const extra=['quality','experiment'].includes(area);
    $('quality').hidden=area!=='quality';
    $('experiment').hidden=area!=='experiment';
    // 两个在线页面有同名状态控件。离开时释放旧视图，轮询结果只能写回当前页面。
    pauseQuality();
    $('quality').replaceChildren();
    $('experiment').replaceChildren();

    $('origin').hidden=true;
    // 首次测试只呈现表单和结果。复盘已有批次时才需要跳转到题目、回答或题库。
    $('journey').hidden=extra||!location.hash.startsWith('#run/');
    step(0);
    const id=location.hash.match(/^#run\/([a-f0-9-]{36})$/)?.[1];
    $('fillQuote').hidden=!!id;
    $('heading').textContent=area==='quality'?'质检记录':area==='experiment'?(location.hash==='#baseline'?'检索参数':'A/B 配置'):id?'测试与复盘':'快速测试';
    $('history').hidden=true;
    $('test').hidden=extra;

    filter='';
    parentDetail=null;
    selectedTrial=null;
    runningId=null;
    notice('');
    updateButtons();
    window.scrollTo(0,0);
    if (extra) return showQuality(area,seq);
    if (!id) {
        if (detail || $('state').textContent) {
            $('outputTitle').textContent='执行结果';
            $('summary').replaceChildren();
            $('state').replaceChildren();
            $('answer').innerHTML='<p class="empty">填写问题并运行测试。历史批次保留在运行记录中。</p>';
            $('report').hidden=true;
        }
        detail=null;
        return;
    }
    $('report').hidden=true;
    showOrigin(id,seq);
    $('state').textContent='正在读取…';
    $('summary').replaceChildren();
    $('answer').replaceChildren();
    runningId=id;
    updateButtons();
    // 轮询当前批次及其父批次，终态后停止，并保留未保存的编辑内容。
    async function refresh() {
        try {
            const next=await api('runs/'+id);
            if (seq!==generation) return;
            if (next.run.plan.request.parentId && !parentDetail) {
                const parent=await api('runs/'+next.run.plan.request.parentId);
                if (seq!==generation) return;
                parentDetail=parent;
            }
            if (detail?.run.id!==id && !$('editor').dataset.dirty) {
                loadItem(next.trials[0].item,false);
            }
            detail=next;
            runningId=inFlight(next.run.status)?id:null;
            renderReport();
            if (runningId) poll=setTimeout(refresh,800);
        } catch(e) {
            if(seq!==generation) return;
            fail(e);
            $('state').innerHTML='<button id="refresh">重新读取批次</button>';
        }
    }
    await refresh();
}

// 读取单次执行的完整证据，切换批次或关闭弹窗后忽略迟到响应。
async function showEvidence(id) {
    evidenceId=id;
    $('evidence').textContent='正在读取本次执行…';
    $('details').showModal();
    try {
        const t=await api('trials/'+id+'/evidence');
        if (id!==evidenceId || !$('details').open || !detail.trials.some(row=>row.id===t.id)) return;
        const trace=t.result?.trace;
        $('evidence').innerHTML=`${renderResult(t,true)}<div class="meta sub">批次 ${esc(detail.run.id)}<br>
            执行 ${esc(t.id)}<br>用例 ${esc(t.item.caseId||'临时题')} · 修订 ${t.item.revision}<br>
            构建 ${esc(detail.run.plan.build)} · ${esc(detail.run.plan.grader)}<br>
            ${trace?`轮次 ${esc(trace.turnId)} · 尝试 ${trace.attemptNo} · ${trace.replayed?'回放':'新执行'}`:'未取得轮次标识'}</div>`;
    } catch(e) { if (id===evidenceId) $('evidence').textContent=e.message; }
}

// 只预览当前表单计划，修改次数或切换评分方式不会发起问答。
function previewQuestion(){
    const n=Number($('repeats').value);
    const labels=['预计问答 '+n+' 次'];
    if(!$('semantic').hidden)labels.push('AI 评分最多 '+n+' 次');
    const count=words($('must').value).length+words($('forbid').value).length;
    if(count)labels.push('检查 '+count+' 个关键词');
    if(editing?.spec.criteria)labels.push('保留用例原有判据');
    $('quickPreview').textContent=labels.join('　·　');
}
$('repeats').addEventListener('change',previewQuestion);
$('editor').addEventListener('input',previewQuestion);
$('editor').addEventListener('click',e=>{
    if(['textMode','goldMode'].includes(e.target.id))previewQuestion();
});
previewQuestion();
$('editor').oninput=()=>{$('editor').dataset.dirty='yes';step(0);};
$('editor').onsubmit=e=>{e.preventDefault();run([currentItem()]);};
$('editor').onkeydown=e=>{
    if ((e.ctrlKey||e.metaKey) && e.key==='Enter' && !$('details').open) {
        e.preventDefault();
        if (!$('single').disabled) $('editor').requestSubmit();
    }
};
$('save').onclick=save;
// 始终把示例作为临时题，保留用户取消替换的机会。只有用户主动运行或保存才发请求。
$('fillQuote').onclick=()=>{
    if(busy||runningId||!target)return;
    if((editing||$('editor').dataset.dirty||!$('semantic').hidden||$('question').value!==$('question').defaultValue)
        &&!confirm('用报价示例替换当前输入？未保存的内容会丢失。'))return;
    loadItem({spec:{question:'主件安装费 238 元，配件安装费 46 元。合计多少钱？请用阿拉伯数字回答。',must:['284'],forbid:['300']}});
    $('repeats').value='1';previewQuestion();
    $('editor').dataset.dirty='yes';
    step(0);
    notice('');
    $('revision').textContent='报价示例 · 未保存';
    $('editor').scrollIntoView({block:'nearest'});
};
$('clear').onclick=()=>loadItem(null);
$('search').oninput=drawCases;
$('pickAll').onchange=e=>{
    for (const c of visibleCases()) e.target.checked?chosen.add(c.caseId):chosen.delete(c.caseId);
    drawCases();
};
$('cases').onchange=e=>{
    const id=e.target.dataset.pick;
    if (id) e.target.checked ? chosen.add(id) : chosen.delete(id);
    updateSelection();
};
$('selected').onclick=()=>run(bank.filter(c=>chosen.has(c.caseId)));
$('all').onclick=()=>run(bank);
$('close').onclick=()=>$('details').close();
root.addEventListener('click',async e=>{
    const b=e.target.closest('button');
    if(!b) return;
    const {run:id,edit,detail:trial,reload}=b.dataset;
    if (b.dataset.show) {
        selectedTrial=b.dataset.show;
        renderReport();
        $('outputTitle').scrollIntoView({block:'center'});
        return;
    }
    if (id) {
        const item=bank.find(c=>c.caseId===id);
        if(!$('editor').dataset.dirty)loadItem(item,false);
        return run([item]);
    }
    if (edit) return loadItem(bank.find(c=>c.caseId===edit));
    if (trial) return showEvidence(trial);
    if (b.dataset.promoteTrial) return promoteTrial(b.dataset.promoteTrial);
    if (reload) {
        $('details').close();
        return loadItem(detail.trials.find(t=>t.id===reload).item);
    }
    if (b.id==='refresh') return route();
    if (b.id==='cancel') {
        const runId=detail.run.id;
        if (!confirm(detail.run.plan.comparison?'确认同时停止两侧派发？在途调用仍会返回并可能计费。':'停止派发新问题？已发出的请求会继续收尾。')) return;
        try {
            await api('runs/'+runId+':cancel',{},crypto.randomUUID());
            if (runningId===runId) route();
        } catch(e) {fail(e);}
    }
    if (b.id==='again'||b.hasAttribute('data-verify')) {
        const {items,repeats,snapshotId}=detail.run.plan.request;
        return run(items,detail.run.id,repeats,[],snapshotId);
    }
    if (b.id==='retry') {
        // 同题多次失败时按执行编号逐条复测，保留父批次中的原始顺序。
        const rows=detail.trials.filter(failed);
        return run(rows.map(t=>t.item),detail.run.id,1,rows.map(t=>t.id));
    }
});

let initialized=false;
// 隐藏子树时使在途结果失效，并关闭顶层对话框。
export function deactivate(){
    generation++;clearTimeout(poll);pauseQuality();
    root.querySelectorAll('dialog[open]').forEach(dialog=>dialog.close());
}
// 切回时重读最新题库，保留未保存的输入，不重复注册事件监听。
export async function activate(editable,role){
    const seq=++generation;
    const data=await Promise.all([api('target'),api('cases'),api('suites')]);
    if(seq!==generation)return;
    [target,bank,suites]=data;
    target.editable=editable;
    target.admin=role==='admin';
    $('target').textContent='127.0.0.1:'+target.agentPort+' · '+target.build.slice(0,12)+' · 独立会话';
    $('monitor').href='http://127.0.0.1:'+target.agentPort+'/monitor.html';
    $('chat').href='http://127.0.0.1:'+target.agentPort+'/';
    if(!initialized){setupStudio();initialized=true}
    drawCases();drawSuites();
    await route();
}
