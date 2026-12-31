'use strict';
// 选项均来自当前工作台或已加载的业务数据。保留停用的原值供编辑者识别并更换。
function bizSelect(id,label,items,selected=''){
    const values=[...new Set([...(selected?[selected]:[]),...items])];
    return `<label>${label}<select id="${id}">${values.map(v=>`<option value="${esc(v)}" ${v===selected?'selected':''}>${esc(word[v]||v||'全部')}</option>`).join('')}</select></label>`;
}
// 业务分类按路径维护，不覆盖历史版本。日期按操作者本地时间输入。
function bizFields(p={}){
    const d=p.expiresAt?new Date(p.expiresAt):null;
    const local=d?new Date(+d-d.getTimezoneOffset()*60000).toISOString().slice(0,19):'';
    return `<div class="grid">${field('bizTitle','用例标题 · 留空取问题前 80 字',p.title)+
        bizSelect('bizCategory','分类',['未分类',...state.catalog.categories.filter(c=>Number(c.enabled)).map(c=>c.name)],p.category||'未分类')+
        field('bizType','测试类型',p.type||'功能')+bizSelect('bizPriority','优先级',['P0','P1','P2','P3'],p.priority||'P2')+
        bizSelect('bizOwner','负责人',state.catalog.owners,p.owner||state.member.name)}
        <label>失效时间 · 可留空<input type="datetime-local" step="1" id="bizExpire" value="${local}"></label></div>`;
}
// 元数据随修订一起冻结，避免后续转交改变既有报告。
function bizProfile(){
    return {title:val('bizTitle')||val('q').slice(0,80),category:val('bizCategory')==='未分类'?'':val('bizCategory'),
        type:val('bizType'),priority:val('bizPriority'),owner:val('bizOwner'),expiresAt:val('bizExpire')?Date.parse(val('bizExpire')):null};
}
// 展示首版编号和来源。历史数据不臆造业务负责人。
function bizLabel(i){
    const n=state.catalog.numbers.find(x=>x.case_id===i.caseId),p=i.spec.profile||{};
    return `<small>CASE-${esc(String(n?.id||'').padStart(6,'0'))}${n?.created_by?' · 创建人 '+esc(n.created_by):''}　${esc(p.title)}</small>
        <small>${esc([p.category||'未分类',p.type,p.priority,p.owner].filter(Boolean).join(' · '))} ${p.expiresAt?(p.expiresAt>Date.now()&&p.expiresAt-Date.now()<=604800000?'⚠ 7 天内到期 ':'到期 ')+new Date(p.expiresAt).toLocaleString():''}</small>`;
}
// 从当前页列出的修订生成筛选项，保留历史分类供检索。
function bizFilters(rows){
    return '<div class="bar" id="bizFilters">'+['category','type','priority','owner','state'].map((k,n)=>
        bizSelect('filter'+k,['分类','类型','优先级','负责人','状态'][n],['',...rows.map(c=>bizValue(c,k)).filter(Boolean)])).join('')+'</div>';
}
// 状态使用服务端有效值，避免客户端自行推算过期。
function bizValue(c,k){
    return k==='state'?c.state:c.item.spec.profile?.[k]||(k==='category'?'未分类':'');
}
// 搜索与多项条件同时生效，选择可见行时沿用原有勾选机制。
function bizFilter(){
    document.querySelectorAll('main [data-revision]').forEach(e=>{
        const c=byKey(e.dataset.revision),row=e.closest('tr');
        row.hidden=!row.textContent.toLowerCase().includes(val('search').toLowerCase())||
            ['category','type','priority','owner','state'].some(k=>val('filter'+k)&&val('filter'+k)!==bizValue(c,k));
    });
    $('bankEmpty').hidden=!!document.querySelector('main tr:not([hidden]) [data-revision]');
    selectionCount();
}
// 审核时先看修订差异与冻结影响，原始文本仍可查阅。
async function bizImpact(i){
    const info=await wf('/cases/'+i.caseId+'/'+i.revision);
    const before=byKey(i.caseId+'@'+(i.revision-1))?.item.spec;
    const labels={question:'用户问题',must:'必含词',forbid:'禁用词',gold:'标准答案',context:'业务依据与标注',criteria:'过程与评分规则',profile:'维护信息'};
    const changes=before?Object.keys(labels).filter(k=>JSON.stringify(before[k])!==JSON.stringify(i.spec[k])):[];
    const last=info.runs[0];
    return (last?'<p>最近一次执行　'+tag(last.verdict||last.status)+' '+link('origin','看实际回答',last.trial_id)+'</p>':'<p>此版本尚未测试</p>')+bizLabel(i)+(before?'<details><summary>与上一版对比</summary>'+table(['修订变化','上一版','本版'],changes.map(k=>tr(labels[k],json(before[k]??null),json(i.spec[k]??null))),'与上一版相同')+'</details>':'')+
        '<p>关联固定版本 · '+(info.frozen.map(x=>esc(x.title)+' '+short(x.snapshot_id)).join('、')||'无')+'</p>'+
        '<p>关联问题 · '+(info.issues.map(x=>link('go',x.cause,'issues/'+x.issue_id)).join('、')||'无')+'</p>'+
        '<details><summary>审核记录（'+info.decisions.length+'）</summary>'+table(['操作时间','操作人','状态','说明'],info.decisions.map(x=>tr(esc(x.created_at),esc(x.actor),tag(x.state),esc(x.remark))))+
        '</details><details><summary>最近执行 · '+info.runs.length+' 次（最多 100 次）</summary>'+
        table(['批次','单次执行','结论'],info.runs.map(x=>tr(link('report',x.run_id.slice(0,8),x.run_id),link('origin',x.trial_id.slice(0,8),x.trial_id),tag(x.verdict||x.status))))+'</details>';
}
// 逐行描述调用顺序。未填写参数表示只判断名称和状态。
function bizCalls(){
    if(!val('bizCalls'))return undefined;
    return val('bizCalls').split('\n').filter(x=>x.trim()).map(line=>{
        const [name,status,...args]=line.trim().split(/\s+/),parameters=Object.create(null);
        if(!status)throw Error('请按顺序填写工具名和预期状态');
        for(const arg of args){
            const i=arg.indexOf('='),key=arg.slice(0,i);
            if(i<1||key in parameters)throw Error('工具参数请填写不重复的 字段=值');
            parameters[key]=arg.slice(i+1);
        }
        return {name,status,parameters:args.length?parameters:undefined};
    });
}
// 人工标注与模型意见按同一份回答比较，不把没有标注的样本计为命中。
async function bizScoring(){
    const data=await api('scoring'),p=data.policy;
    const ratio=(n,d)=>Number(d)?n+' / '+d+'（'+(100*n/d).toFixed(1)+'%）':'无样本';
    return `<section><div class="row"><h2>${esc(p.name)} · v${p.version} · ${data.ready?'可用':'未启用或模型不可用'}</h2>
        ${state.member.role==='admin'?btn('biz-policy','配置裁判'):''}</div>
        <p>${esc(p.model)} · 通过 ≥ ${p.pass} 分 · 预警 ≥ ${p.warn} 分 · 超时 ${p.timeout} 秒</p>
        <details><summary>版本与提示词 · ${data.history.length} 版</summary>${data.history.map(h=>'<details><summary>v'+h.version+' · '+esc(h.actor)+' · '+esc(h.created_at)+'</summary>'+json(JSON.parse(h.config))+'</details>').join('')}</details>
        <h3>评分校准</h3><p>每份回答取本版最近一次有效判定，与人工结论对照。重复判定须全部相同才计为一致。跨版比较使用同一回答的上一可比版本。</p>
        ${table(['版本 / 模型','回答数','人工通过判对','人工失败判对','重复一致','换版后改变'],data.comparison.map(r=>tr((r.ver==='0'?'历史':'v'+r.ver)+' · '+esc(r.model_name)+'<small>'+esc(r.scoring_policy)+'</small>',r.answers,ratio(r.positive_hit,r.positive),ratio(r.negative_hit,r.negative),ratio(r.stable_count,r.repeated),ratio(r.changed_count,r.compared))))}</section>`;
}
// 问题单保留原始归因，后续修改追加进展和经办人。
function bizIssueFields(h={},owner=state.member.name){
    return '<div class="grid">'+field('issueTitle','问题标题',h.title)+field('issueCategory','问题类别',h.category||'其他')+
        bizSelect('severity','严重程度',['P0','P1','P2','P3'],h.severity||'P2')+bizSelect('owner','责任人',state.catalog.owners,owner)+'</div>';
}
const bizSteps={EDIT:'编辑与转交',CONFIRM:'确认问题',START:'开始修复',READY:'提交复验',CLOSE:'观察通过并关闭',OPEN:'创建问题',VERIFY:'发起复验',RELAPSE:'再次失败'};
// 只读展示经办记录。旧质检反馈在首次处理前可能没有操作记录。
function bizIssue(i){
    if(!i.history.length)return '<small>暂无处理记录，首次确认后会记录经办人和依据。</small>';
    return `<details><summary>处理记录 · ${i.history.length}</summary>
        ${table(['时间','经办人','操作','责任人','说明与修复版本'],i.history.map(x=>tr(esc(x.created_at),esc(x.actor),esc(bizSteps[x.action]||x.action),esc(x.owner_name),esc(x.note)+' '+esc(x.fix_version)+'<small>'+esc([x.title,x.category,x.severity].join(' · '))+'</small>')))}</details>`;
}
// 单次执行展示回执中的真实调用，补查走独立只读接口，不会重发业务操作。
function bizFacts(t,facts){
    const calls=facts?JSON.parse(facts).calls:null;
    return (t.result.review?'<p>裁判版本 '+esc(t.result.review.policyVersion||'历史')+'</p>':'')+
        (Array.isArray(calls)?'<p>工具执行 · '+(calls.map(c=>esc(c.name)+' '+esc(c.status)).join(' → ')||'无调用')+'</p>':'')+
        (facts?btn('biz-ledger','业务结果与补查',t.id):'');
}
// 提交精确修订或版本，冲突时沿用工作台错误提示，保留表单内容。
async function bizAction(a,k){
    if(a==='biz-copy')return editor(k,'',true);
    if(a==='biz-categories')return openDialog('业务分类',field('newCategory','分类路径')+btn('biz-create','新增分类')+
        table(['分类','操作'],state.catalog.categories.map(x=>tr(esc(x.name),btn('biz-toggle',Number(x.enabled)?'停用':'启用',x.name)))));
    if(a==='biz-create'||a==='biz-toggle'){
        const name=k||val('newCategory');
        if(!name||name==='未分类'||(!k&&state.catalog.categories.some(x=>x.name===name)))throw Error('请填写新的分类路径');
        await wf('/categories',{name,enabled:!k||!Number(state.catalog.categories.find(x=>x.name===k).enabled)});
    }
    if(a==='biz-batch'){
        const items=selectedItems();
        if(!items.length)throw Error('请先选择用例');
        return openDialog('批量维护 · '+items.length+' 题',items.map(question).join('<br>')+
            (k==='ADD'?destinations(''):'')+field('batchReason',k==='SUBMIT'?'业务依据 · 送审必填':'操作说明','',2)+(k==='SUBMIT'?basisHelp:''),primary('biz-apply','确认'+({ADD:'入集',SUBMIT:'送审',DISABLE:'停用',ENABLE:'启用'})[k],k));
    }
    if(a==='biz-apply'){
        if(k==='SUBMIT')checkSubmission(selectedItems(),'batchReason');
        if(!val('batchReason')||k==='ADD'&&!val('dest'))throw Error('请填写依据并核对目标集合');
        await wf('/batch',{items:selectedItems().map(ref),action:k,reason:val('batchReason'),target:k==='ADD'?destination():null});
        selected.clear();
    }
    if(a==='biz-ledger'||a==='biz-check'){
        const history=await wf('/trials/'+k+'/business',a==='biz-check'?{}:undefined);
        return openDialog('补查业务结果','<p>只读取原目标的权威账本。工具成功不能证明业务已生效，补查保留原报告结论。</p>'+
            table(['时间','操作人','核验','依据'],history.map(x=>tr(esc(x.created_at),esc(x.actor),x.result==='UNKNOWN'?'未核验':tag(x.result),esc(x.reason)+'<details><summary>签名回执</summary>'+json(JSON.parse(x.evidence))+'</details>'))),
            canWrite?primary('biz-check','立即补查',k):'');
    }
    if(a==='biz-step'||a==='biz-update'){
        const [action,id]=k.split('/'),i=issues.find(x=>x.id===id),h=i.history[0]||{title:issueName(i).slice(0,120)};
        const guide={EDIT:'核对标题和责任人，填写转交依据。保存后保留当前处理状态。',CONFIRM:'确认原始记录和预期不符，填写判断依据。保存后进入待修复。',START:'确认责任人并说明修复计划。保存后由研发在被测 Agent 中实施修复。',READY:'先完成部署，再填写实际版本及修复说明。保存后进入修复复验，不会自动执行。',CLOSE:'核实上线和观察证据，写明关闭依据。确认后归档到问题库。'};
        if(a==='biz-step')return openDialog(bizSteps[action],'<p>'+guide[action]+'</p>'+(action==='CLOSE'?esc(h.title):bizIssueFields(h,i.owner))+
            (action==='READY'?field('issueFix','修复版本'):'')+field('issueNote','处理说明与依据','',3),primary('biz-update','确认',k));
        await wf('/issues/'+id+'/actions',{expected:h.id||0,action,owner:action==='CLOSE'?i.owner:val('owner'),title:action==='CLOSE'?h.title:val('issueTitle'),
            category:action==='CLOSE'?h.category||'其他':val('issueCategory'),severity:action==='CLOSE'?h.severity||'P2':val('severity'),
            note:val('issueNote'),fixVersion:action==='READY'?val('issueFix'):null});
        // 只有服务端确认更新后才切换工作阶段，避免把未保存的修复显示成待复验。
        notify('已保存处理记录');
        return go((action==='READY'?'verification':action==='CLOSE'?'issues':route)+'/'+id);
    }
    if(a==='biz-policy'){
        const data=await api('scoring'),p=data.policy;
        return openDialog('发布裁判配置 · 当前 v'+p.version,field('judgeName','名称',p.name)+
            bizSelect('judgeModel','已部署模型',[data.availableModel],data.availableModel)+
            `<label class="check"><input type="checkbox" id="judgeEnabled" ${p.enabled?'checked':''}>启用</label>`+
            '<div class="bar">'+['relevance','grounded','compliant','overall'].map((v,n)=>'<label class="check">'+tick('judgeDimension',v,p.dimensions.includes(v))+['相关性','有依据','合规','总体'][n]+'</label>').join('')+'</div>'+
            '<div class="grid">'+field('judgePass','通过分',p.pass)+field('judgeWarn','预警分',p.warn)+field('judgeTimeout','超时秒数',p.timeout)+'</div>'+
            field('judgePrompt','系统提示词 · 请保留输出字段',p.prompt,10),primary('biz-publish','发布新版本',p.version));
    }
    if(a==='biz-publish')await api('management/scoring',{version:Number(k),name:val('judgeName'),model:val('judgeModel'),enabled:$('judgeEnabled').checked,
        dimensions:picked('judgeDimension'),pass:Number(val('judgePass')),warn:Number(val('judgeWarn')),timeout:Number(val('judgeTimeout')),prompt:val('judgePrompt')});
    $('modal').close();
    await render();
    notify('已保存');
}
