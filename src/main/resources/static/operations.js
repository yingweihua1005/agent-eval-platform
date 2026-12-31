'use strict';
// 页面只显示后端汇总的实际记录，页面内筛选与正式运行分开。
let inspectionPage=0,inspectionKind='',inspectionState='';
const origins={TRIAL:'离线单次执行',ONLINE:'线上抽样',HANDOFF:'坐席接管'};
const outcomes={PASS:'通过',FAIL:'不通过',UNKNOWN:'暂时无法判断'};
const businessMetrics={SOLVED:'反馈解决率',CSAT:'满意度均分',BAD:'低分率'};
// 从真实队列读取答复，不让浏览器自己拼接待评内容。
async function inspectionsPage(){
    const rows=await api('console/inspections?page='+inspectionPage+'&kind='+inspectionKind+'&state='+inspectionState);
    if(route!=='human')return '';
    inspectionRows=rows.slice(0,25);
    // 仅保留当前查询条件，不把本页其他记录带入待办数量。
    const options=(labels,selected)=>Object.entries(labels).map(([value,label])=>`<option value="${value}" ${value===selected?'selected':''}>${label}</option>`).join('');
    return heading('人工质检','授权抽样、脱敏接管与离线回答。待复核优先，人工结论独立保留。',btn('refresh','刷新')+(canWrite?primary('handoff','录入接管记录'):''))+
        `<section><div class="row"><h2>质检队列</h2><div class="filters"><select id="kind" aria-label="来源">${options({'':'全部来源',...origins},inspectionKind)}</select>
        <select id="reviewed" aria-label="质检状态">${options({'':'全部状态',todo:'待质检及待复核',done:'已质检',conflict:'人机分歧'},inspectionState)}</select></div></div>
        <div id="inspectTable"><input data-filter-table type="search" placeholder="查找本页问题或审核人">${inspectionTable(inspectionRows)}</div>
        <div class="actions">${inspectionPage?btn('inspectionPrev','上一页'):''} 第 ${inspectionPage+1} 页 ${rows.length>25?btn('inspectionNext','下一页'):''}</div></section>`;
}
// 独立标注先隐藏机器意见，提交后才揭示人机差异。
function inspectionTable(rows){
    return table(['来源','问题','质检状态','审核人','操作'],rows.map(o=>tr(
        `${origins[o.kind]}<small>${o.kind==='HANDOFF'?esc(o.batch):short(o.id)}</small>`,
        `<div class="review-question">${link('inspect',o.question,o.kind+'/'+o.id)}</div><small>${eventTime(o)}</small>`,o.action==='REQUEST'?'待复核':o.decision?tag(o.corrected||o.decision):'待质检',esc(o.actor||o.assignee||'—'),
        link('inspect',o.decision||!canReview()?'查看详情':'开始质检',o.kind+'/'+o.id))),'没有匹配的质检记录');
}
// 通过来源与编号定位，禁止使用被筛选或排序过的数组下标。
async function inspectItem(k){
    const o=inspectionRows.find(r=>r.kind+'/'+r.id===k);
    if(!o)throw Error('记录已变化，请刷新');
    const {reviewers,entries}=await api('console/inspection-actions?kind='+o.kind+'&source='+o.id);
    if(route!=='human')return;
    const last=entries.at(-1),pending=last?.action==='REQUEST';
    const first=canReview()&&!o.decision&&(!o.assignee||o.assignee===state.member.name);
    const second=pending&&canReview()&&![o.actor,last.actor].includes(state.member.name);
    const assign=canWrite&&!o.decision, request=o.decision&&!pending&&(canWrite||canReview());
    const categories={NONE:'无问题',INTENT:'意图理解',RETRIEVAL:'检索缺失',UNSUPPORTED:'缺乏依据',BEHAVIOR:'未满足要求',POLICY:'合规',TOOL:'工具异常',SLOW:'响应慢',OTHER:'其他'};
    const labels={ASSIGN:'指派',REQUEST:'申请复核',REVIEW:'追加复核'};
    openDialog(origins[o.kind]+' · '+o.id.slice(0,8),
        `<h3>问题</h3><p class="answer">${esc(o.question)}</p><h3>原始回答</h3><p class="answer">${esc(o.answer||'未获得回答')}</p>
        <details><summary>原始证据</summary><p class="answer">${esc(o.evidence||'无可用证据')}</p></details>`+
        (o.decision?`<div class="tip">首判 ${tag(o.decision)}　${esc(o.actor)} · ${stamp(o.reviewed)} · ${esc(categories[o.problem]||'未分类')}<p>${esc(o.reason)}</p>${o.machine?'机器判定 '+tag(o.machine):''}</div>`:'')+
        entries.map(e=>`<p>${eventTime(e)} · ${esc(e.actor)} · ${labels[e.action]} ${esc(e.assignee||categories[e.problem]||'')} ${e.decision?tag(e.decision):''} · ${esc(e.reason)}</p>`).join('')+
        (assign?`<label>指派审核员<select id="assignee">${reviewers.map(v=>`<option>${esc(v)}</option>`).join('')}</select></label>`:'')+
        (first||second?`<label>问题类型<select id="problem">${Object.entries(categories).map(([v,l])=>`<option value="${v}">${l}</option>`).join('')}</select></label>
            <label>独立判定<select id="verdict"><option value="">请选择</option><option value="PASS">通过</option><option value="FAIL">不通过</option><option value="UNKNOWN">待核实</option></select></label>`:'')+
        (first||second||assign||request?field('reason','判断依据或操作说明','',4):pending?'<p>等待其他审核员复核</p>':''),
        (first?primary('inspected','提交质检',k):second?primary('secondReview','追加复核结论',k):assign?primary('assignInspection','指派',k):request?btn('askReview','申请复核',k):'')+
        (o.kind==='TRIAL'?link('go','查看原报告','report/'+o.batch):o.kind==='ONLINE'&&canWrite?link('go','查看样本与转用例','quality/'+o.id):''));
}
// 策略生效时以授权账号稳定分配；未反馈、未曝光均单独计数。
async function businessPage(id){
    const [data,{health}]=await Promise.all([
        api('console/experiments'+(/^\d+$/.test(id||'')?'?version='+id:'')),api('quality?samples=false')]);
    if(route!=='business')return '';
    activeQuality=data.current;
    const p=data.current,v=id==null?p.version:Number(id),item=data.history.find(h=>h.version===v);
    if(!item)throw Error('该策略不在最近 100 个版本内');
    const expired=item.deadline&&Date.now()>=item.deadline;
    const stateText=v!==p.version?'历史策略':!p.enabled?'默认检索':expired?'已到期，等待确认恢复默认参数':'分流中';
    const rows=data.arms;
    const feedback=row=>item.metric==='SOLVED'?row.replies:row.ratings;
    const enough=item.minimum&&['A','B'].every(arm=>rows.some(r=>r.arm===arm&&feedback(r)>=item.minimum));
    return heading('业务实验','按策略版本统计授权账号的实际轮次。结论仅描述已收到的反馈。',btn('go','A/B 配置','experiment')+(canWrite&&health.exchange&&p.enabled?btn('businessStop','停止当前分流'):''))+
        `<section><div class="row"><h2>${esc(item.title||'策略 v'+v)}　<span class="tag">${stateText}</span></h2>
        <select class="pick" id="policyVersion" aria-label="查看策略版本">${data.history.map(h=>`<option value="${h.version}" ${h.version===v?'selected':''}>v${h.version} · ${esc(h.title||(h.active==='true'?'A/B 分流':'默认检索'))}</option>`).join('')}</select></div>
        ${item.title?`<p>${esc(item.hypothesis)}</p><p>${businessMetrics[item.metric]} · 每组至少 ${item.minimum} 份有效反馈 · ${stamp(item.started)} 至 ${stamp(item.deadline)}</p>
        <div class="tip">${enough?'已达反馈量要求，仅供描述性比较':'有效反馈不足，不判定胜负'}。观察期满自动停止分流。</div>`:''}`+
        table(['组别','分组人数','分配轮次','检索曝光','满意度 / 份数','低分率 / 份数','反馈解决率 / 份数','平均耗时'],rows.map(o=>tr(
            esc(o.arm),o.users,o.turns,o.exposures,(o.csat??'—')+' / '+o.ratings,ratio(o.bad,o.ratings)+' / '+o.ratings,
            ratio(o.solved,o.replies)+' / '+o.replies,o.latency+' ms')),'此版本还没有已授权的对话。请先核对分流配置和账号授权，再查看反馈。')+
        `<small>按原始问答时间分组。1–2 分为低分，未评分不进入低分率，未反馈解决状态不进入解决率。反馈解决率不表示首次接触解决率。</small></section>`+
        (!health.exchange?'<section>当前目标未接入线上质检交换通道，历史实验仍可查阅。</section>':canWrite&&!p.enabled?`<section><details><summary>登记并启动实验</summary><p>使用当前策略 v${p.version} 的 A、B 检索参数及分组标识，对已授权账号的新对话生效。</p>
        <form id="businessForm"><div class="grid"><label>实验名称<input required maxlength="100" name="title"></label>
        <label>主要指标<select name="metric"><option value="SOLVED">反馈解决率</option><option value="CSAT">满意度均分</option><option value="BAD">低分率</option></select></label>
        <label>每组最少反馈数<input required type="number" name="minimum" min="1" max="1000000" value="30"></label>
        <label>观察天数<input required type="number" min="1" max="90" value="7" name="days"></label>
        <label>B 组占比（%）<input type="number" min="1" max="99" required name="ratio" value="${p.ratio}"></label>
        <label>业务假设与停止条件<input required maxlength="500" name="hypothesis"></label></div>
        <details><summary>核对实际分组与参数</summary>${json({salt:p.salt,A:p.a,B:p.b})}</details>
        <button class="primary" type="submit">确认启动分流</button></form></details></section>`:'');
}
// 查询指标时沿用报告端口径，不将历史批次的缺报换算成零分。
async function analysisPage(type,id){
    const judge=type==='judge';
    // 先找有实际评分或文档标注的批次。指定的历史链接保持原批次，即使它不含此类记录。
    const {items:options}=await api('console/history?status=DONE&limit=50');
    const countFor=x=>Number(judge?x.judge_count:x.retrieval_count);
    const chosen=id||options.find(o=>o.id===state.candidate&&countFor(o))?.id||options.find(countFor)?.id||options[0]?.id;
    if(chosen&&!/^[a-f0-9-]{36}$/.test(chosen))throw Error('批次编号无效');
    const r=chosen?await wf('/reports/'+chosen):null;
    const head=heading(judge?'评分配置与复核':'检索评测',judge?'原始评分与追加重判分别展示。人工质检不修改原判。':'核对标注文档、实际召回顺序和签名证据。',judge?btn('go','标准答案审核','review'):btn('go','用例库','bank'))+(judge?await bizScoring():'');
    const picker=`<div class="row"><h2>批次分析 <small>最近 50 个已完成批次</small></h2><select id="chooseReport" class="pick" aria-label="选择批次">`+
        (chosen&&!options.some(x=>x.id===chosen)?`<option value="${chosen}">${short(chosen)}</option>`:'')+
        options.map(x=>`<option value="${x.id}" ${chosen===x.id?'selected':''}>${countFor(x)} 条${judge?'评分':'标注'} · ${esc(x.question.slice(0,32))} · ${short(x.id)}</option>`).join('')+'</select></div>';
    const marked=latest.filter(c=>c.item.spec.criteria?.documents&&!['EXPIRED','DISABLED'].includes(c.state));
    const runBox=judge?'':`<section><div class="row"><h2>知识库标注题 · ${marked.length}</h2>${canWrite?btn('edit','新增用例'):''}</div>`+
        table(['问题','期望文档','深度','操作'],marked.map(c=>tr(question(c.item),esc(Object.keys(c.item.spec.criteria.documents).join('、')),c.item.spec.criteria.k||3,link('view','查看标准',key(c.item)))),'请在题库添加含期望文档的判据')+
        (canWrite&&marked.length?primary('ragPlan','运行前检查标注题 '+marked.length+' 道'):'')+'</section>';
    if(!r)return head+runBox+'<section>暂无已完成的报告</section>';
    const trials=r.detail.trials;
    const stats=r.indicators.filter(i=>(judge?['M13','M14','M15']:['M07','M08','M09']).includes(i.id));
    const metrics=`<div class="stats measures">${stats.map(i=>`<div>${esc(i.name)}<strong>${i.value==null?'—':i.value.toFixed(1)+esc(i.unit)}</strong><small>纳入 ${i.included.length} / ${trials.length}</small></div>`).join('')}</div>`;
    const rows=judge?trials.filter(t=>t.result?.review).map(t=>{
        const m=t.result.review;
        return tr(question(t.item),esc(m.model),tag(m.verdict),tag(t.result.verdict),esc(m.rationale),r.judgments.filter(j=>j.trialId===t.id).map(j=>tag(j.result.verdict)).join(' ')||'—',
            canWrite?link('regrade','重判原答',t.id):'只读');
    }):trials.filter(t=>t.item.spec.criteria?.documents).map(t=>{
        const c=t.item.spec.criteria;
        const facts=t.result?.trace?.receipt?.facts;
        let docs;
        try{docs=facts?JSON.parse(facts).documents:null}catch{docs=null}
        return tr(question(t.item),esc(Object.keys(c.documents).join('、')),Array.isArray(docs)?docs.slice(0,c.k||3).map((v,i)=>`<div class="${Object.hasOwn(c.documents,v)?'match':''}">${i+1}. ${esc(v)}</div>`).join('')||'无命中':'缺少回执',tag(t.result?.verdict||t.status));
    });
    return head+'<section>'+picker+metrics+'<input data-filter-table type="search" placeholder="在本批次查找问题或判定依据">'+table(judge?['问题','裁判','语义','最终','理由','重判','操作']:['问题','标准文档','实际排名','整题结论'],rows,judge?'此批次没有 AI 评分。请选择包含 AI 必答要求的批次。':'此批次没有标注文档。请换一个批次，或在下方查看哪些题可做检索评测。')+
        link('report','完整报告与逐次证据 →',chosen)+'</section>'+runBox;
}
// 仅当前回归候选可提交复核，最终资格由后端重新检查。
async function releasePage(){
    const r=state.candidate?await wf('/reports/'+state.candidate):null;
    return heading('发布决策','仅记录独立复核意见，不执行生产发布。',btn('refresh','重新检查')+btn('go','核对保护用例','REGRESSION'))+gateBanner(r)+nextAction(r?(r.reviewable?'请审核员核对当前候选并独立复核。':'查看报告中的阻断项和缺失证据，解决后重新核对。'):'当前没有候选，请先核对保护题并完成全量回归。',r?btn('report','核对候选报告',r.detail.run.id):btn('go','全量回归','fullcase'))+
        (r?`<section><h2>当前全量候选 · ${short(r.detail.run.id)}</h2>
        <p>构建 ${esc(r.detail.run.plan.build.slice(0,14))}　通过 ${r.counts.PASS||0} / ${r.detail.trials.length}　保护题目 ${r.protection.length}</p>
        ${r.blockers.length?'<h3>需要解决的问题</h3>'+r.blockers.map(v=>`<p>${/^[0-9a-f-]{36}/i.test(v)?link('go','跟进问题 '+v.slice(0,8),'issues/'+v.slice(0,36))+esc(v.slice(36)):esc(v)}</p>`).join(''):''}
        <h3>尚缺的发布证据</h3><p>${esc(r.evidence.unavailable.join('、')||'请核查生产回执')}</p>
        ${r.opinion?`<p>${esc(r.opinion.actor)} · ${stamp(r.opinion.created)} · ${esc(r.opinion.reason)}</p>`:''}
        ${r.reviewable&&canReview()?primary('go','独立复核报告','report/'+r.detail.run.id):btn('go','查看全量报告','report/'+r.detail.run.id)}　${link('go','查看失败归因','issues')}</section>`:'')+
        '<section><h2>回归保护范围 · '+state.protection.length+' 题</h2>'+table(['题号','修订','当前保护的问题'],state.protection.map(v=>tr(short(v.caseId),v.revision,link('view',byKey(key(v)).item.spec.question,key(v)))))+'</section>';
}
// 运行保障页面只读取真实进程和队列状态，签名探测不派发问答。
async function opsPage(){
    const [execution,catalog,q,h]=await Promise.all([api('execution'),api('duels'),api('quality?samples=false'),fetch('/actuator/health').then(r=>r.json())]);
    const active=records.filter(r=>!['DONE','CANCELLED'].includes(r.status));
    return heading('运行监控','探测签名清单不会调用模型。',btn('refresh','刷新')+btn('go','管理目标','targets'))+
        `<section><h2>平台与质检通道</h2><p>最近 50 批中有 ${active.length} 批执行中或排队，待核实调用 ${execution.queue.pending} 条。 <a href="#records">查运行记录</a></p><div class="facts"><b>平台 ${h.status==='UP'?'运行正常':esc(h.status)}</b><b>${q.health.connected?'质检通道已连接':'质检通道未连接'}</b><b>策略 v${q.policy.version}</b><b>${esc(q.health.model||'未配置裁判')}</b></div>
        <a href="http://127.0.0.1:${Number(target.agentPort)}/monitor.html" target="_blank" rel="noreferrer">打开 Agent 监控面板 ↗</a></section>
        `+executionPanel(execution,state.member.role==='admin')+`<section><h2>评测目标</h2>`+table(['名称','端口','授权','保存固定版本','动作'],catalog.targets.map(t=>tr(esc(t.name),t.port,t.enabled&&catalog.ports.includes(t.port)?'已授权':'停用或未授权',catalog.versions.filter(v=>v.targetId===t.id).length,t.enabled?link('probe','检测签名',t.id):'—')))+
        '</section><section><h2>最近 50 批中的在途任务</h2>'+table(['批次','状态','计划次数','操作'],active.map(r=>tr(short(r.id),tag(r.status),r.total,link('report','进度与取消',r.id))),'暂无在途任务')+'</section>';
}
// MySQL 在查询时计算事件毫秒数，避免旧 stamp 字符串被浏览器再次叠加时区。
function eventTime(row){
    if(row.event_ms==null)return stamp(row.stamp??row.created_at);
    return esc(new Date(Number(row.event_ms)).toLocaleString('zh-CN',{hour12:false,timeZone:'Asia/Shanghai'}));
}
// 按实际发生的审计事件建立归档链接，未记录的身份保持空白。
function eventTable(rows){
    const jump={'评测批次':'report/','报告复核':'report/','双版本评测':'duels/','策略版本':'business/','业务实验':'business/'};
    return table(['时间（北京）','事件','对象','记录','操作人'],rows.map(r=>tr(eventTime(r),esc(r.kind),jump[r.kind]?link('go',r.source.slice(0,10),jump[r.kind]+r.source):esc(r.source.slice(0,12)),esc(['题目审核','人工质检','评测批次'].includes(r.kind)?word[r.action]||r.action:r.action),esc(r.actor||'—'))));
}
// 审计只导出事件摘要，不含客户对话、密钥或身份凭据。
async function auditPage(){
    const rows=await api('console/audit');
    if(route!=='audit')return '';
    auditRows=rows;
    return heading('操作记录','最近 500 条事件。未记录的操作人以空值显示。',(canWrite?btn('auditDownload','导出筛选结果'):''))+
        `<div class="stats">${[['题目修订',state.cases.length],['集合',state.groups.length],['冻结快照',versions.length],['回归保护',state.protection.length]].map(([label,num])=>`<div>${label}<strong>${num}</strong></div>`).join('')}</div>`+
        `<section><div class="row"><h2>操作记录</h2>${bizSelect('auditKind','事件类型',['',...rows.map(o=>o.kind)])}<input type="search" class="search" placeholder="查找事件、编号、操作人" id="auditFilter"></div><div id="auditRows">${auditList(0,rows)}</div></section>`;
}
// 将页面请求交给各自的只读投影，外层路由负责丢弃过期响应。
function consolePage(type,id){
    if(type==='retrieval'||type==='judge')return analysisPage(type,id);
    return ({home:homePage,human:inspectionsPage,business:businessPage,release:releasePage,ops:opsPage,audit:auditPage})[type](id);
}
// 审计检索和导出使用完全相同的筛选逻辑。
function filteredAudit(){
    const text=($('auditFilter')?.value||'').trim().toLowerCase();
    return auditRows.filter(o=>(!$('auditKind')?.value||o.kind===val('auditKind'))&&[...Object.values(o),eventTime(o),word[o.action]].join(' ').toLowerCase().includes(text));
}
// 先在全部已载入的事件里筛选，再分页。导出仍使用整个筛选结果。
function auditList(page,rows=filteredAudit()){
    const start=page*15;
    return `<div class="row"><b>匹配 ${rows.length} 条</b><div class="bar">${page?btn('audit-page','上一页',page-1):''}
        第 ${page+1} / ${Math.max(1,Math.ceil(rows.length/15))} 页 ${start+15<rows.length?btn('audit-page','下一页',page+1):''}</div></div>`+
        eventTable(rows.slice(start,start+15));
}
// 点击后刷新真实记录，人工质检和实验只在明确提交时写入。
async function consoleAction(a,k){
    switch(a){
    case 'find':return showSearch();
    case 'account':return accountDialog();
    case 'inspectionPrev':inspectionPage=Math.max(0,inspectionPage-1);return render();
    case 'inspectionNext':inspectionPage++;return render();
    case 'inspect':return inspectItem(k);
    case 'assignInspection':case 'askReview':case 'secondReview':{
        const [kind,source]=k.split('/');
        const action={assignInspection:'ASSIGN',askReview:'REQUEST',secondReview:'REVIEW'}[a];
        const body={kind,source,action,reason:val('reason')};
        if(!body.reason)throw Error('请填写操作说明');
        if(action==='ASSIGN')body.assignee=val('assignee');
        if(action==='REVIEW')Object.assign(body,{decision:val('verdict'),problem:val('problem')});
        await api('console/inspection-actions',body);
        $('modal').close();notify('已记录操作');return render();
    }
    case 'inspected':{
        if(!val('reason')||!val('verdict'))throw Error('请选择判定并填写依据');
        const [kind,source]=k.split('/');
        await api('console/inspections',{kind,source,problem:val('problem'),decision:val('verdict'),reason:val('reason')});
        $('modal').close();notify('已保存独立质检意见');return render();
    }
    case 'handoff':return openDialog('录入已结束的脱敏接管',field('alias','接管别名')+field('handoffQuestion','客户诉求','',3)+field('handoffAnswer','坐席答复','',4)+
        '<label class="check"><input type="checkbox" id="safe">已移除姓名、电话、订单号等身份信息</label>',primary('saveHandoff','加入待质检'));
    case 'saveHandoff':{
        const body={alias:val('alias'),question:val('handoffQuestion'),answer:val('handoffAnswer')};
        if(!$('safe').checked||Object.values(body).some(s=>!s))throw Error('请填写全部字段并确认脱敏');
        await api('console/handoffs',body);
        $('modal').close();notify('已加入待质检');return render();
    }
    case 'audit-page':$('auditRows').innerHTML=auditList(Number(k));return;
    case 'auditDownload':return download('audit-events',filteredAudit());
    case 'probe':{
        const p=await api('duels/targets/'+k+'/probe');
        return openDialog('签名验证通过 · '+p.target.port,dvManifest(p.manifest),btn('go','评测目标与版本','targets'));
    }
    case 'businessStop':
        if(!confirm('停止当前分流？后续授权账号将使用默认检索参数。'))return;
        await api('quality/policy',{...activeQuality,enabled:false});
        notify('已提交停止分流，请等待策略同步');return go('business');
    case 'ragPlan':return plan(latest.filter(c=>c.item.spec.criteria?.documents&&!['EXPIRED','DISABLED'].includes(c.state)).map(c=>c.item));
    }
}
// 版本与来源选择只改变查询范围，不改动已保存的抽样和分流设置。
document.addEventListener('change',({target:el})=>{
    if(el.id==='policyVersion')go('business/'+el.value);
    if(el.id==='chooseReport')go(route+'/'+el.value);
    if(['kind','reviewed'].includes(el.id)&&$('inspectTable')){
        inspectionPage=0;inspectionKind=val('kind');inspectionState=val('reviewed');
        render();
    }
});
document.addEventListener('input',({target:el})=>{
    if(el.id==='auditFilter'||el.id==='auditKind')$('auditRows').innerHTML=auditList(0);
});
// 分流涉及真实账号，提交前二次确认，过期版本由服务端拒绝。
document.addEventListener('submit',async event=>{
    const form=event.target;
    if(form.id!=='businessForm')return;
    event.preventDefault();
    const body=Object.fromEntries(new FormData(form));
    body.minimum=Number(body.minimum);body.days=Number(body.days);
    body.policy={...activeQuality,enabled:true,ratio:Number(body.ratio)};
    delete body.ratio;
    if(!confirm(`确认对授权账号启动 B 组 ${body.policy.ratio}% 的分流？到期自动停止分流。`))return;
    const button=form.querySelector('button');
    button.disabled=true;
    try{
        await api('console/experiments',body);
        if(form.isConnected){notify('实验已登记，等待策略同步');go('business')}
    }catch(e){notify(e.message)}
    finally{button.disabled=false}
});
