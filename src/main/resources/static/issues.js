'use strict';
// 三个菜单共享一张问题单。问题库保留全部来源和历史，两个处理页按服务端当前状态分工。
const issueViews={
    issues:['问题库（Bad Case）','收集评测失败和质检反馈。只有进入长期保护范围的用例才参加历史问题回归。'],
    repairs:['问题修复','核对证据，确认责任人。研发在被测 Agent 中修复并部署后，再提交复验。'],
    verification:['修复复验','按原标准验收修复，跟进全量验证和发布复核。已关闭的记录可在问题库查阅。']
};

// 问题状态由服务端计算。已关闭问题只归档，复发时会随新的状态重新出现在处理列表。
function issueStage(i){
    if(i.state==='已关闭')return 'issues';
    return ['待确认','待修复','修复中'].includes(i.state)?'repairs':'verification';
}

// 老质检单可能没有标题或操作历史，展示原问题和业务条件，避免把两种退款场景混在一起。
function issueName(i){
    const spec=i.items[0]?.spec;
    return i.history[0]?.title||spec?.profile?.title||spec?.question||i.cause;
}

// 按当前必测修订逐一核对保护范围，部分命中不会显示为全部纳入。
function issueCoverage(i,protectedKeys){
    const count=i.items.filter(x=>protectedKeys.has(key(x))).length;
    return count===0?'未纳入':count===i.items.length?'已纳入':'部分纳入';
}

// 业务问题按单计数，回归清单按用例计数。来源与纳入状态分列，搜索支持完整编号。
function issuePage(){
    const [title,note]=issueViews[route];
    const library=route==='issues',repair=route==='repairs';
    const all=library?issues:issues.filter(i=>issueStage(i)===route);
    const protectedKeys=new Set(state.protection.map(key));
    if(arg){
        const found=issues.find(i=>i.id===arg||i.sourceId===arg);
        if(!found)return heading(title,'未找到该问题，或当前账号无权查看。',btn('go','返回问题库','issues'));
        return issueDetail(found,protectedKeys);
    }
    const tools=library?btn('go',canWrite?'从评测报告登记':'查看评测报告','history')+btn('go','查看质检记录','quality'):btn('go','全部问题','issues');
    const head=heading(title,note,tools);
    if(!all.length)return head+nextAction(library?'从报告的失败行登记问题，或在质检中转入问题。':repair?'当前没有待确认或修复中的问题。可查看已提交的复验。':'当前没有待跟进的复验。部署修复后，从问题修复页提交。',btn('go',library?'评测报告':repair?'修复复验':'问题修复',library?'history':repair?'verification':'repairs'));
    const groups=all.map(i=>issueCoverage(i,protectedKeys));
    const rows=all.map((i,n)=>{
        const h=i.history[0]||{},src=i.sourceId?'线上质检':'评测报告',stage=issueStage(i);
        const meta=[short(i.id),src,h.category,h.severity].filter(Boolean).map(esc).join(' · ');
        const label=library?(stage==='issues'?'查看记录':stage==='repairs'?'跟进修复':'查看复验'):
            repair?({'待确认':'核对问题','待修复':'查看修复任务','修复中':'填写修复信息'})[i.state]:'查看验证进度';
        const cells=[link('go',issueName(i),route+'/'+i.id)+'<small>'+meta+'</small>',esc(i.owner),tag(i.state),
            library?groups[n]:repair?esc(i.cause):i.steps.length?link('report','最近报告 · '+short(i.steps[0].runId),i.steps[0].runId):'等待首次复验',
            btn('go',label,stage+'/'+i.id)];
        const search=[i.id,i.sourceId,i.cause,...i.items.map(x=>x.spec.question)].join(' ');
        return `<tr data-issue="${esc(i.state)}" data-source="${src}" data-cover="${groups[n]}" data-query="${esc(search)}">${cells.map(c=>'<td>'+c+'</td>').join('')}</tr>`;
    });
    const hint=library?'点标题查看原始回答和处理记录，按右侧操作进入对应阶段。':repair?'先核对原始证据，确认后开始修复。已部署的修复需注明版本。':'先查看上次复测结论。有调用待核实时，先查运行监控。';
    return head+`<section class="ticket-list"><div class="row"><h2>${library?'全部问题':repair?'待处理问题':'验证与跟进'} · ${all.length} 单</h2>
        <span id="issueCount" role="status"></span></div><p>下一步 · ${hint}</p>
        <div class="ticket-filters"><label>搜索问题<input id="issueQuery" type="search" placeholder="标题、原问题、编号或责任人"></label>
        ${bizSelect('issueState','处理状态',['',...all.map(i=>i.state)])}
        ${bizSelect('issueSource','问题来源',['','评测报告','线上质检'])}
        ${bizSelect('issueCover','长期回归',['','已纳入','部分纳入','未纳入'])}
        ${btn('issue-reset','重置')}</div>
        ${table(['问题 / 来源','责任人','处理状态',library?'长期回归':repair?'问题依据':'验证结果','下一步'],rows)}
        <p id="issueEmpty" hidden>没有匹配的问题，请调整条件或点「重置」。</p></section>`;
}

// 轮询、查看详情后返回和手动筛选共用条件，只影响当前列表的显示。
const issueFilterIds=['issueQuery','issueState','issueSource','issueCover'];
// 按状态、来源、保护和关键字共同筛选。仅在本页历史项中保留条件，不将搜索内容写入地址。
function filterIssues(){
    if(!$('issueQuery'))return;
    const [q,status,source,cover]=issueFilterIds.map(val);
    let count=0;
    for(const row of document.querySelectorAll('[data-issue]')){
        const d=row.dataset;
        row.hidden=!!((status&&d.issue!==status)||(source&&d.source!==source)||(cover&&d.cover!==cover)||
            !(d.query+' '+row.textContent).toLowerCase().includes(q.toLowerCase()));
        if(!row.hidden)count++;
    }
    $('issueCount').textContent='匹配 '+count+' 条';
    $('issueEmpty').hidden=count>0;
    history.replaceState({...history.state,issueFilters:{route,values:[q,status,source,cover]}},'');
}

// 轮询期间状态可能变化。已经不存在的选项恢复为全部，避免空条件卡住列表。
function restoreIssueFilters(){
    const saved=history.state?.issueFilters;
    if(saved?.route===route)issueFilterIds.forEach((id,n)=>{$(id).value=saved.values[n];if($(id).selectedIndex===-1)$(id).value=''});
    filterIssues();
}

// 只显示当前问题和当前角色可以执行的动作。正式复验、全量合并和关闭仍走原来的后端校验。
function issueGuidance(i,changed,valid){
    const stage=issueStage(i),last=i.steps[0],tip=issueHint(i);
    const open=(label,path)=>nextAction(tip,btn('go',label,path));
    if(stage!==route)return open(stage==='issues'?'查看归档':'进入'+issueViews[stage][0],stage+'/'+i.id);
    if(i.state==='已关闭')return open('历史问题回归','badcase');
    if(stage==='repairs'){
        const action={'待确认':'CONFIRM','待修复':'START','修复中':'READY'}[i.state];
        return nextAction(canWrite?tip:'由评测员处理。'+tip,canWrite?primary('biz-step',bizSteps[action],action+'/'+i.id):btn('go','查看问题档案','issues/'+i.id));
    }
    if(i.state==='调用待核实')return open('运行监控','ops');
    if(i.state==='执行中')return open('查看执行进度','report/'+last.runId);
    if(['待发布复核','需核对最新全量'].includes(i.state))return open('发布决策','release');
    if(i.state==='待观察')return nextAction(tip,canReview()&&state.member.name!==i.owner?
        primary('biz-step',bizSteps.CLOSE,'CLOSE/'+i.id):btn('go','发布决策','release'));
    if(!valid)return nextAction('请先将草稿送审。已失效的标准须经审核员批准换版。',btn('go','标准答案审核','review'));
    if(['待沉淀回归','判据纠错待入集','其他保护项阻断','复核阻断'].includes(i.state))
        return nextAction(tip,canWrite?primary('regress',last?.phase==='FULL'?'重新核对全量回归':'加入回归测试集并全量验证',i.id):btn('go','核对保护范围','REGRESSION'));
    if(!i.original.length)return nextAction('历史原判据不完整，请从可追溯的失败记录重新确认问题。',btn('go','评测报告','history'));
    if(changed)return nextAction('必测判据已换版，请审核员对照新旧标准独立确认纠错。此步骤不计为修复通过。',canReview()?primary('correct','审核并运行判据纠错',i.id):btn('go','查看审核记录','review'));
    if(i.state==='待复验')return nextAction(canWrite?tip:'等待评测员按原标准复验。',canWrite?primary('verify','按原标准复验',i.id):btn('go','查看问题档案','issues/'+i.id));
    return open('查看运行监控','ops');
}

// 旧问题和质检的来源链接仍可直接打开。详情按工作阶段安排证据与记录，不复制问题或重置处理进度。
function issueDetail(i,protectedKeys){
    const h=i.history[0]||{};
    const changed=i.original.length>0&&(i.items.length!==i.original.length||i.items.some((v,n)=>key(v)!==key(i.original[n])));
    const valid=i.items.every(x=>byKey(key(x))?.state==='APPROVED');
    const edit=canWrite&&!['已关闭','执行中'].includes(i.state)?btn('biz-step','编辑与转交','EDIT/'+i.id):'';
    const meta=[issueViews[route][0],i.id.slice(0,8),i.sourceId?'线上质检':'评测报告',h.category,h.severity,'责任人 '+i.owner].filter(Boolean).join(' · ');
    const head=heading(issueName(i),meta,btn('go','返回'+issueViews[route][0],route)+edit);
    const evidence=`<section class="issue-evidence"><div class="row"><h2>问题依据</h2>${tag(i.state)}</div>
        <p>${esc(i.cause)}</p><div class="bar">${btn('origin','原始执行详情',i.origin)}
        ${i.sourceId?link('go','查看质检记录','quality'):''}
        ${i.events.length?link('report','查看失败报告',i.events.find(e=>e.trialId===i.origin)?.runId||i.events[0].runId):''}
        <span>长期回归 · ${issueCoverage(i,protectedKeys)}</span></div>
        ${i.events.length?'<details><summary>失败记录 · '+i.events.length+' 次</summary>'+i.events.map(e=>'<p>'+link('report',e.runId.slice(0,8),e.runId)+'　'+link('origin','单次执行 '+e.trialId.slice(0,8),e.trialId)+'　'+stamp(e.created)+'</p>').join('')+'</details>':''}
        ${bizIssue(i)}</section>`;
    const rules=`<section><h2>必测用例 · ${i.items.length} 题</h2>
        ${table(['问题','预期结果','审核状态','操作'],i.items.map(x=>tr(question(x),expectation(x.spec),tag(byKey(key(x)).state),actions(byKey(key(x))))))}
        ${changed?'<details><summary>判据已换版 · 核对原判据与现行判据</summary>'+json({原始:i.original,当前:i.items})+'</details>':''}</section>`;
    const results=!i.steps.length?'':`<section><h2>复验和全量记录 · ${i.steps.length} 批</h2>
        ${table(['报告','修复版本或依据','状态','结果'],i.steps.map(s=>tr(link('report',(s.phase==='VERIFY'?'修复复验 ':s.phase==='RULE'?'判据纠错 ':'全量回归 ')+s.runId.slice(0,8),s.runId),esc(s.fix)+'<small>'+esc(s.actor)+'</small>'+(s.sourceTrial?link('origin','原始执行 '+s.sourceTrial.slice(0,8),s.sourceTrial):''),tag(s.status),s.passed?'全部通过':s.status==='DONE'?'未全部通过':'暂无完整结果')))}</section>`;
    return head+issueGuidance(i,changed,valid)+(route==='verification'?results+evidence:evidence+results)+rules;
}

// 执行弹窗优先呈现可核对的问答和原判证据，完整原始字段供技术排查。
async function originalExecution(id){
    const t=await api('trials/'+id+'/evidence');
    return openDialog('执行详情',question(t.item)+`<h3>实际回答</h3><p class="answer">${esc(t.result?.answer||'未取得回答')}</p>
        <h3>判定依据</h3>${tag(t.result?.verdict||t.status)} ${esc(t.result?.reason)}
        ${specOverview(t.item)}<details><summary>完整执行记录</summary>${json(t)}</details>`);
}
