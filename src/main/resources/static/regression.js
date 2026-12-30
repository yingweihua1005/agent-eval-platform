'use strict';
// 导航使用可读地址，批次按服务端 selection 保存运行时的分类，避免用今天的问题单重写历史报告。
const regressionModes={
    basecase:['BASE_CASE','基础业务回归','基础业务','检查改版后正常业务能否照常办理。'],
    badcase:['BAD_CASE','历史问题回归','历史问题','检查已经纳入保护的历史问题有没有复发。'],
    fullcase:['FULL_REGRESSION','全量回归','全部保护项','发布复核前，按固定版本一次跑完项目全部保护题。']
};
const regressionLabels=Object.fromEntries(Object.values(regressionModes).map(([value,title])=>[value,title]));

// 一条引导只说明此阶段该做的事，并提供可直接完成或继续核对的入口。
function nextAction(message,actions){
    return `<div class="next-action"><strong>下一步</strong><span>${esc(message)}</span><div class="bar">${actions}</div></div>`;
}

// 同一必测修订可以来自多张问题单，保留全部来源，同时让执行清单中每题只出现一次。
function regressionScope(mode,tickets){
    const linked=new Map();
    for(const ticket of tickets)for(const item of ticket.items){
        const id=key(item);
        if(!linked.has(id))linked.set(id,[]);
        linked.get(id).push(ticket);
    }
    const all=state.protection,base=[],bad=[];
    for(const item of all)(linked.has(key(item))?bad:base).push(item);
    // 旧版可能少题或引用已替换的修订。只允许和当前项目清单完全相同的快照，实际运行沿用冻结顺序。
    const snapshots=mode==='fullcase'?versions.filter(v=>v.kind==='REGRESSION'&&v.items.length===all.length&&!coverage(v.items).length):[];
    return {linked,base,bad,all,snapshots,items:mode==='basecase'?base:mode==='badcase'?bad:all};
}

// 回归页显示实际清单、分类依据和问题单。只读成员可以检查来源，不探测部署或提交计划。
function regressionPage(mode,tickets,catalog){
    const [,title,category,desc]=regressionModes[mode];
    const {linked,base,bad,all,snapshots,items}=regressionScope(mode,tickets);
    const full=mode==='fullcase',history=mode==='badcase';
    const invalid=items.some(i=>byKey(key(i))?.state!=='APPROVED');
    const related=new Set(items.flatMap(i=>linked.get(key(i))||[]));
    const unresolved=[...related].filter(i=>i.state==='调用待核实');
    const head=heading(title,desc,btn('go','维护回归测试集','REGRESSION')+btn('go','评测报告','history'));
    const summary=`<p class="reg-scope">当前项目共保护 <b>${all.length} 题</b>，其中基础业务 ${base.length} 题，历史问题 ${bad.length} 题。</p>`;
    const empty=history?'当前没有关联问题单的保护题。修复复验通过后，从问题单加入回归测试集。':
        '先在回归测试集中选取已审核的主流程用例，保存版本后纳入长期保护。';
    if(!items.length)return head+summary+nextAction(empty,history?btn('go','查看问题库','issues'):canWrite?primary('group','新建回归测试集','REGRESSION'):btn('go','查看回归测试集','REGRESSION'));
    const rows=items.map(i=>{
        const refs=linked.get(key(i))||[];
        return tr(link('view',i.spec.profile?.title||i.spec.question,key(i))+'<small>第 '+i.revision+' 版 · '+esc(categoryOf(i))+'</small>',
            refs.length?'历史问题'+refs.map(t=>`<small><a href="#issues/${t.id}">${short(t.id)} · ${esc(t.state)} →</a></small>`).join(''):'基础业务',
            expectation(i.spec),tag(byKey(key(i))?.state));
    });
    const warning=unresolved.length?`<p class="reg-warn">有 ${unresolved.length} 张问题单的历史调用待核实。先到 <a href="#ops">运行监控</a> 核对回执，避免重复调用。新批次不会处理旧回执。</p>`:'';
    const list=`<section class="reg-items"><div class="row"><h2>本次范围 · ${category} · ${items.length} 题</h2>
        ${history||full?link('go','查看问题库 →','issues'):link('go','查看用例库 →','bank')}</div>
        <p>长期保护题中，关联问题单必测修订的归入历史问题，其余归入基础业务。全量按题目和修订去重，不包含未入集的题。</p>
        ${table(['用例 · 点击查看原题','归类与来源','预期结果','审核状态'],rows)}</section>`;
    if(!canWrite)return head+summary+nextAction('核对用例和审核状态，运行由评测员发起。',btn('go','查看报告','history'))+warning+list;
    if(invalid)return head+summary+nextAction('存在未通过审核的修订。请先审核或批准换版，再运行回归。',btn('go','标准答案审核','review'))+list;
    if(full&&!snapshots.length)return head+summary+nextAction('没有完整覆盖当前保护范围的固定版本。按清单建集，保存草稿和版本后再来运行。',primary('group','按保护清单建集','PROJECT'))+list;
    const picker=full?`<label>完整回归版本<select id="regSnapshot">${versionsOptions(snapshots)}</select></label>`:'';
    return head+summary+`<section class="reg-plan"><div class="reg-fields">${dvPicker(catalog,'runVersion')}${picker}
        ${primary('reg-plan','下一步 · 核对运行计划（'+items.length+' 题）',mode)}</div>
        <p>${full?'只列出完整覆盖当前清单的版本。确认提交后，会按项目规则更新全量候选。':'本次只检查选定范围。要验收修复，请从「问题管理 → 修复复验」发起。'} 核对计划不会调用模型。</p>${warning}</section>`+list;
}

// 由刚刚展示的保护范围生成请求。运行接口将在预检与真正提交时再次核对，防止清单变化。
function previewRegression(mode){
    if(!canWrite||route!==mode)throw Error('请返回回归测试重新选择范围');
    const {items,snapshots}=regressionScope(mode,issues);
    const snapshot=mode==='fullcase'?snapshots.find(v=>v.id===val('regSnapshot')):null;
    if(mode==='fullcase'&&!snapshot)throw Error('请先保存覆盖所有保护题的回归版本');
    return plan(snapshot?.items||items,snapshot?.id||null,1,null,[],null,regressionModes[mode][0]);
}

// 把报告中的执行状态转换成可操作的下一步。未取得完整回执时优先核查，避免推荐直接重跑。
function reportNext(r,tickets){
    const {run,trials}=r.detail,req=run.plan.request;
    // 原始失败批次也可能已经登记，直接指向关联单。多单时仍由各失败行确认归属。
    const related=tickets.filter(t=>t.steps.some(s=>s.runId===run.id)||trials.some(row=>row.id===t.origin));
    const ticket=related.length===1?related[0]:null;
    const follow=ticket?btn('go','打开关联问题单',issueStage(ticket)+'/'+ticket.id):'';
    if(run.status==='CANCELLED')return nextAction('批次已取消。先核对已执行的题目和费用，再决定是否重新评测。',btn('go','运行监控','ops')+follow);
    if(run.status!=='DONE')return nextAction('正在等待本批结果，页面会自动刷新。完成后先看失败和异常。',btn('go','运行监控','ops'));
    if(r.counts.ERROR)return nextAction('有执行异常。先查调用和裁判回执，再判断是否需要重试。',btn('go','运行监控','ops')+btn('result-filter','看异常明细','ERROR')+follow);
    if(r.counts.FAIL)return nextAction(canWrite?'查看失败行的判定依据，确认后点「登记或查看问题」。':'核对失败原因和执行证据，交给评测员登记问题。',btn('result-filter','定位失败用例','FAIL')+(follow||btn('go','查看问题库','issues')));
    if(r.counts.UNKNOWN)return nextAction('判定依据不足，先对照实际回答、工具回执和判据。',btn('result-filter','看未判明细','UNKNOWN')+follow);
    if(run.plan.comparison)return nextAction('到版本对比页确认两侧执行结果和新增失败。',btn('go','查看版本对比','duels/'+run.plan.comparison.id));
    if(ticket)return nextAction('该批次关联问题单，按问题单当前状态继续。'+issueHint(ticket),follow);
    if(r.scope==='REGRESSION'&&!coverage(req.items).length&&!req.sourceTrials.length){
        return nextAction(r.reviewable?'当前全量具备复核条件，由审核员独立复核。':'核对当前全量候选、阻断项和缺少的证据。',btn('go','发布决策','release'));
    }
    if(req.selection==='BASE_CASE')return nextAction('基础业务已检查。可继续查看历史问题，发布复核前还要跑全量。',btn('go','历史问题回归','badcase')+btn('go','全量回归','fullcase'));
    return nextAction('本批只验证了所选范围。发布复核前请检查全部保护题。',btn('go','全量回归','fullcase')+btn('go','维护回归测试集','REGRESSION'));
}

// 问题单保留原有权限和状态机。提示只指明处理人及操作顺序，不代替复验或人工复核。
function issueHint(i){
    const messages={
        '待确认':'核实失败证据和责任人，再确认问题。',
        '待修复':'由负责人开始修复，检查被测 Agent 的代码和配置。',
        '修复中':'部署修复版本后，填写版本和处理说明并提交复验。',
        '待复验':'按原标准复验，选择已部署的修复版本。',
        '待沉淀回归':'复验已通过，从本单加入回归测试集并全量验证。',
        '判据纠错待入集':'核对新判据，再从本单纳入全量回归。',
        '其他保护项阻断':'打开全量报告，先解决其他未通过的保护题。',
        '复核阻断':'先检查复核意见，再从问题单重新核对全量回归。',
        '调用待核实':'到运行监控核对回执，请管理员核实后再继续。',
        '执行中':'打开最新复测批次查看进度，完成后返回本单。',
        '需核对最新全量':'核对项目最新全量报告和当前保护范围。',
        '审核已失效':'先重新审核有效修订，必要时请审核员批准换版。',
        '待发布复核':'由审核员核查当前全量候选与证据。',
        '待观察':'补齐上线观察依据后，由非责任人的审核员关闭。',
        '已关闭':'后续版本继续通过 历史问题回归检查是否复发。'
    };
    return messages[i.state]||'展开处理进度，核对必测修订和最近一次复测报告。';
}

// 草稿更新后不再默认运行旧版本。正式选题先过审，保存固定清单后再跳到对应的评测入口。
function collectionNext(g,fixed,matched,n,approved,snapshot){
    if(!canWrite)return nextAction('核对题目、判据和版本历史，执行结果在评测报告中查看。',btn('go','查看报告','history'));
    if(!fixed&&!n)return nextAction('先从用例库选题，再保存草稿。',btn('group','从用例库选择',g.id));
    if(!fixed&&route!=='DATA'&&approved<n)return nextAction('先送审草稿，待审核员通过全部修订后再保存版本。',btn('go','标准答案审核','review'));
    if(!fixed&&!matched)return nextAction('选题已变更。核对当前清单，保存版本后即可按该版运行。',btn('set-freeze','核对并保存版本',g.id));
    if(route==='REGRESSION')return nextAction('下方是单个题集。要检查整个项目，请按长期保护范围选择回归类型。',btn('go','查看全量范围','fullcase'));
    return nextAction('题目已固定。到批量评测选择被测 Agent，系统会带入当前题集版本。',btn('go','选择执行版本','run-set/'+snapshot.id));
}
