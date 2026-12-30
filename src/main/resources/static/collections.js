'use strict';
// 题库、集合和审核详情使用同一份中文预期结果。仅展示题目声明的标准，不从实际回答猜答案。
function expectedParts(s){
    const c=s.criteria||{},gold=s.gold,lines=[];
    // 参数、文档相关等级和阈值沿用输入时的字段名与值。
    const pairs=o=>Object.entries(o||{}).map(([k,v])=>k+' = '+v).join('，');
    if(c.outcome)lines.push(['预期结果',c.outcome]);
    if(s.must.length)lines.push(['必须包含',s.must.join('、')]);
    if(s.forbid.length)lines.push(['禁止包含',s.forbid.join('、')]);
    if(gold){
        gold.required.forEach((v,i)=>lines.push(['必须做到',v+(gold.weights?'（权重 '+gold.weights[i]+'）':'')]));
        for(const v of gold.prohibited||[])lines.push(['禁止行为',v]);
        if(gold.category)lines.push(['预期类别',gold.category]);
        if(gold.requireEvidence)lines.push(['知识依据','回答须有本轮知识片段支持']);
    }
    const calls=c.calls||(c.tool&&c.tool!=='NONE'?[{name:c.tool,status:'SUCCESS',parameters:c.parameters}]:[]);
    const status={SUCCESS:'成功',DENIED:'拒绝',FAILED:'失败',ERROR:'异常',TIMEOUT:'超时',UNAVAILABLE:'不可用',NOT_FOUND:'未找到'};
    if(c.tool==='NONE')lines.push(['工具要求','不得调用工具']);
    calls.forEach((call,n)=>lines.push([calls.length>1?'第 '+(n+1)+' 次调用':'工具调用',
        [call.name,status[call.status]||call.status,call.parameters?(pairs(call.parameters)||'无参数'):''].filter(Boolean).join(' · ')]));
    if(c.documents)lines.push(['检索前 '+(c.k||3)+' 条','文档与相关等级 · '+pairs(c.documents)]);
    if(c.intent)lines.push(['路由动作',c.intent]);
    if(c.slots)lines.push(['预期槽位',pairs(c.slots)||'无槽位']);
    const names={EXACT:'原文匹配',NORMALIZED:'规范化匹配',REGEX:'正则匹配',RANGE:'数值范围'};
    for(const r of c.rules||[]){
        const label=r.role==='BONUS'?'加分项':r.role==='BAN'?'禁止命中':c.mode==='ANY'?'满足其一':'必须满足';
        lines.push([label,names[r.type]+' · '+(r.type==='RANGE'?[r.anchor,r.min+' 至 '+r.max,r.value].filter(Boolean).join(' '):r.value)]);
    }
    if(c.limits)lines.push(['批次阈值',pairs(c.limits)]);
    // 先读业务要求，再看文本限制和技术条件。同一优先级仍保留原判据顺序。
    return lines.sort(([a],[b])=>Number(['预期结果','必须做到'].includes(b))-Number(['预期结果','必须做到'].includes(a)));
}
// 一道题可以有多种判分方式，加分项本身不能决定是否通过。
function scoreMethods(s){
    const c=s.criteria||{},parts=[];
    if(s.must.length||s.forbid.length)parts.push('关键词');
    if(s.gold)parts.push('AI 评分');
    if(c.calls||c.tool)parts.push('工具调用');
    if(c.outcome)parts.push('业务结果');
    if(c.rules?.length)parts.push('组合规则');
    if(c.documents)parts.push('知识检索');
    if(c.slots||c.intent)parts.push('意图与参数');
    return hasScoringRule(s)?parts.join('、'):'仅观察';
}
// 在表格直接呈现答案、行为和判定条件，四条以内完整展示，长题优先展示前三条要求。
function expectation(s,full=false){
    const lines=expectedParts(s);
    if(!lines.length)return '<small>未设置判分规则</small>';
    const rows=lines.map(([name,value])=>`<div class="expect-line"><b>${esc(name)}</b>${esc(value)}</div>`);
    if(full||rows.length<=4)return rows.join('');
    return rows.slice(0,3).join('')+`<details><summary>还有 ${rows.length-3} 条要求</summary>${rows.slice(3).join('')}</details>`;
}
// 标准详情保留修订时的判分依据，原始字段供技术排查时展开。
function specOverview(i){
    const s=i.spec;
    return `<div class="expected-box"><h3>标准答案与预期结果</h3>${expectation(s,true)}
        <small>判分方式 · ${esc(scoreMethods(s))}</small></div>`;
}
// 分类优先取用例维护时指定的分类，未填写时保留标准答案中的业务类别。
function categoryOf(i){
    return i.spec.profile?.category||i.spec.gold?.category||'未分类';
}
// 遇到同名题集时才显示区分用的短编号，链接始终绑定完整业务编号。
function collectionTitle(g){
    const same=state.groups.filter(x=>x.draft.kind===g.draft.kind&&x.draft.title===g.draft.title);
    return esc(g.draft.title)+(same.length>1?' · '+short(g.id):'');
}
// 只允许通过当前集合的历史记录打开快照，防止把其他题集的版本误当作本集。
function collectionView(){
    const list=state.groups.filter(g=>g.draft.kind===route);
    const g=arg?list.find(x=>x.id===arg):list[0];
    const mode=location.hash.split('/')[2];
    const fixed=g?.versions.find(v=>v.snapshot.id===mode);
    return {list,g,mode,fixed};
}
// 用题集引用的修订汇总审核数量和分类，避免按最新修订误算。
function collectionSummary(g){
    const cases=g.draft.members.map(m=>byKey(key(m)));
    const categories=[...new Set(cases.map(c=>categoryOf(c.item)))];
    const count=state=>cases.filter(c=>c.state===state).length;
    return [cases.length,count('APPROVED'),count('PENDING'),categories.join('、')||'尚未添加用例'];
}
// 集合概览按名称、分类及审核进度查找。第一次进入时直接展开当前集合的数据。
function collectionList(list,current){
    if(list.length<2)return '';
    return `<details class="set-list"><summary>切换${word[route]} · 共 ${list.length} 个</summary>
        <input type="search" data-filter-table placeholder="查找题集名称或分类" aria-label="查找题集">
        ${table(['名称','分类','题数','已审核','待审核','操作'],list.map(g=>{
            const [size,approved,pending,categories]=collectionSummary(g);
            return tr(`<a href="#${route}/${g.id}">${collectionTitle(g)}</a>`,esc(categories),size,approved,pending,
                `<a href="#${route}/${g.id}">${g===current?'当前题集':'查看用例'} →</a>`);
        }))}</details>`;
}
// 保存的版本使用独立入口。历史题目来自快照，不能从当前草稿拼接。
function collectionHistory(g){
    return table(['版本名称','用例数','操作'],g.versions.map(({number,snapshot:s})=>
        tr('第 '+number+' 版 · '+esc(s.title),s.items.length,`<div class="bar"><a href="#${route}/${g.id}/${s.id}">查看用例</a>
        ${canWrite?btn('download','导出 JSON',s.id)+btn('full','运行此版',s.id)+btn('go','版本对比','duels/'+s.id):''}</div>`)),
        '还没有保存版本。先添加用例并核对内容，再点「保存版本」。');
}
// 集合筛选只作用于当前表格，改变筛选后取消不可见题目的勾选，避免误跑其他题。
function filterSet(){
    const root=$('setRows');
    if(!root)return;
    let count=0;
    for(const row of root.querySelectorAll('tr[data-case]')){
        row.hidden=!!((val('setCategory')&&row.dataset.category!==val('setCategory'))||
            (val('setState')&&row.dataset.state!==val('setState'))||!row.dataset.search.includes(val('setSearch').toLowerCase()));
        const check=row.querySelector('input');
        if(row.hidden&&check)check.checked=false;
        if(!row.hidden)count++;
    }
    $('setCount').textContent='显示 '+count+' 题';
    $('setEmpty').hidden=!!count;
    const n=picked('setCase').length;
    if($('setSelected')){
        $('setSelected').textContent='测试所选（'+n+'）';
        $('setSelected').hidden=$('setSelected').disabled=!n;
    }
}
// 渲染题集的真实修订。审核状态随修订变化，查看历史版本也不偷换为最新题目。
function collectionTable(g,fixed){
    const items=fixed?fixed.snapshot.items:g.draft.members.map(m=>byKey(key(m)).item);
    if(!items.length)return '<p class="none">这个题集还没有题目。'+(canWrite?'请点「维护用例」，新增用例或从用例库选择已有问题。':'请由评测员添加用例。')+'</p>';
    const states=items.map(i=>byKey(key(i)).state);
    const filters=`<div class="set-filters"><input id="setSearch" aria-label="搜索题集用例" type="search" placeholder="搜索问题、答案或工具">
        <details class="set-limits" ${matchMedia('(min-width: 961px)').matches?'open':''}><summary>筛选</summary><div>${bizSelect('setCategory','分类',['',...items.map(categoryOf)])}
        ${bizSelect('setState','审核状态',['',...states])}</div></details>
        <span id="setCount" role="status">显示 ${items.length} 题</span>
        ${canWrite?'<button id="setSelected" data-act="set-selected" hidden disabled>测试所选（0）</button>':''}</div>`;
    const rows=items.map((i,n)=>{
        const k=key(i),s=i.spec,other=latest.find(c=>c.item.caseId===i.caseId)?.item;
        const allowed=!['DISABLED','EXPIRED'].includes(states[n]);
        const search=[s.question,s.profile?.title,s.context?.external,...expectedParts(s).flat(),scoreMethods(s)].join(' ').toLowerCase();
        const cols=[
            `<div class="case-name">${canWrite&&allowed?tick('setCase',k,false):''}<div><button class="link" data-act="view" data-id="${k}">${esc(s.question)}</button><small>${esc(categoryOf(i))}</small></div></div>`,
            expectation(s),esc(scoreMethods(s)),tag(states[n]),
            `<div class="set-ops">${link('view','查看',k)}
              ${canWrite&&allowed?link('set-one','测试',k):''}
              ${!fixed&&canWrite?(other?.revision>i.revision?link('set-update','切换修订',g.id):link('edit','修改',k))+
                (states[n]==='DRAFT'?link('SUBMIT','送审',k):'')+link('set-remove','移除',k):''}</div>`];
        return `<tr data-case="${k}" data-category="${esc(categoryOf(i))}" data-state="${states[n]}" data-search="${esc(search)}">${cols.map((v,j)=>`<td data-label="${['客户问题','预期结果','判分方式','审核状态','操作'][j]}">${v}</td>`).join('')}</tr>`;
    });
    return filters+`<div id="setRows">${table(['客户问题','标准答案 / 预期结果','判分方式','审核状态','操作'],rows)}</div><p id="setEmpty" hidden>没有匹配的用例，请更换关键词或筛选条件。</p>`;
}
// 顶部操作只作用于正在查看的题集。草稿与最近快照不一致时，明确区分临时试跑与正式评测。
function groups(kind){
    const {list,g,mode,fixed}=collectionView();
    const description={DATA:'把相关问题放在一起试跑，可以使用未审核的用例。',GOLD:'用经过审核的标准题，检查回答是否符合业务要求。',REGRESSION:'保存经过审核的主流程和历史问题，供日常或全量回归使用。'};
    const top=heading(word[kind],g?'':description[kind],canWrite?primary('group','＋ 新建'+word[kind],kind):'');
    if(g&&mode&&mode!=='versions'&&!fixed)return top+`<section>找不到该历史版本。<a href="#${route}/${g.id}/versions">查看版本历史</a></section>`;
    if(!g)return top+`<section class="zero"><h2>${arg?'找不到这个题集':'还没有'+word[kind]}</h2>${arg?`<a href="#${kind}">查看全部</a>`:'<p>先建一个题集，再从用例库选题。</p>'}</section>`;
    const base='#'+kind+'/'+g.id,history=mode==='versions';
    const [n,approved,pending]=collectionSummary(g);
    const s=fixed?.snapshot||g.versions[0]?.snapshot;
    const matched=s&&s.items.length===n&&s.items.every((i,j)=>key(i)===key(g.draft.members[j]));
    const protect=kind==='REGRESSION'?`<section><details><summary>项目长期保护的用例 · ${state.protection.length} 题</summary>
        <p>保存回归测试集版本会把题目纳入长期保护。从当前列表移除不会取消已有保护。</p>
        ${canWrite?btn('group','按保护清单建集','PROJECT'):''}
        ${state.candidate?link('report','查看当前全量报告',state.candidate):''}
        ${state.protection.map(i=>`<p>${link('view',i.spec.question,key(i))} ${tag(byKey(key(i)).state)}</p>`).join('')}</details></section>`:'';
    const buttons=canWrite&&!history?`<div class="bar">
        ${fixed?btn('set-export','导出 JSON',g.id):`<details class="set-tools"><summary>维护用例</summary>
            <div class="bar">${btn('addTo','新增用例',g.id)+btn('group','从用例库选择',g.id)+btn('go','批量导入','import/'+g.id)+(n?btn('set-export','导出 JSON',g.id):'')}</div></details>`+btn('set-freeze','保存版本',g.id)}
        ${fixed||matched?primary('full','运行评测',s.id):n?primary('set-run','试跑本集',g.id):''}</div>`:'';
    return top+(history?nextAction("打开某一版查看当时的用例和判据，再决定是否运行。",btn("go","返回当前用例",kind+"/"+g.id)):collectionNext(g,fixed,matched,n,approved,s))+`<section class="set-page">${collectionList(list,g)}
       <div class="set-head"><h2>${collectionTitle(g)}</h2><p>${fixed?'第 '+fixed.number+' 版 · '+fixed.snapshot.items.length+' 道题':n+' 道题　已审核 '+approved+'　待审核 '+pending}</p></div>
       <div class="set-strip"><div class="set-tabs"><a href="${base}" ${!mode?'aria-current="page"':''}>用例列表</a>
       <a href="${base}/versions" ${mode?'aria-current="page"':''}>版本历史（${g.versions.length}）</a></div>${buttons}</div>
       ${fixed?`<p class="tip">正在查看第 ${fixed.number} 版。题目和规则已固定，审核状态显示当前值。 <a href="${base}">返回当前用例</a></p>`:''}
       ${history?collectionHistory(g):collectionTable(g,fixed)}</section>`+protect;
}
// 对已选修订复用现有执行计划和保存接口。任何试跑均先进入运行确认，不默认提交。
async function setAction(action,id){
    const {g,fixed}=collectionView();
    const items=fixed?fixed.snapshot.items:g.draft.members.map(m=>byKey(key(m)).item);
    if(action==='set-export')return exportCases(items);
    if(action==='set-update')return group(id);
    if(action==='set-freeze'){
        if(!items.length)throw Error('请先添加用例');
        if(route!=='DATA'&&items.some(i=>byKey(key(i)).state!=='APPROVED'))throw Error('请先让审核员通过每道题，再保存版本。');
        return openDialog('保存版本',`<p>将「${esc(g.draft.title)}」的 ${items.length} 题保存为第 ${(g.versions[0]?.number||0)+1} 版。保存后可按这一版运行。</p>
            ${route==='REGRESSION'?'<p>这些题目将加入项目长期保护范围。</p>':''}`,primary('freeze','确认保存版本',id));
    }
    if(action==='set-remove'&&!fixed){
        return openDialog('移除用例',`<h3>${esc(byKey(id).item.spec.question)}</h3><p>仅从「${esc(g.draft.title)}」的当前列表移除。用例库、历史版本和已纳入的回归保护不变。</p>`,
            btn('close','取消')+primary('set-confirm-remove','确认移除',id));
    }
    if(action==='set-confirm-remove'&&!fixed){
        await wf('/groups/'+g.id,{...g.draft,members:g.draft.members.filter(m=>key(m)!==id)});
        $('modal').close();notify('已从当前题集移除');return render();
    }
    const choice=action==='set-one'?[id]:action==='set-selected'?picked('setCase'):null;
    if(choice)return plan(items.filter(i=>choice.includes(key(i))),null,1,null,[],fixed?.snapshot.id||null);
    if(action==='set-run')return plan(items);
}
// 题集切换、筛选和弹窗内选题共用纯前端筛选，不触发保存。
function filterCollectionInput(e){
    if(['setState','setCategory','setSearch','setCase'].includes(e.id||e.name))filterSet();
    if(e.hasAttribute('data-filter-table')){
        const q=e.value.trim().toLowerCase(),rows=e.parentElement.querySelectorAll('tbody tr');
        rows.forEach(row=>row.hidden=!row.textContent.toLowerCase().includes(q));
        if(!e.nextElementSibling?.matches('.filter-count'))e.insertAdjacentHTML('afterend','<small role="status" class="filter-count"></small>');
        e.nextElementSibling.textContent=q?'匹配 '+Array.from(rows).filter(row=>!row.hidden).length+' 条':'';
    }
    if(e.name==='member'&&e.checked){
        const id=e.value.split('@')[0];
        for(const other of document.querySelectorAll('[name=member]:checked')){
            if(other!==e&&other.value.split('@')[0]===id)other.checked=false;
        }
    }
}
document.addEventListener('input',e=>filterCollectionInput(e.target));

// 标出预览对应的真实版本。对比任务左右各跑一遍，预览数量按双侧和重复次数计算。
function previewScope(){
    const box=$('scopePreview');
    if(!box)return;
    const duel=route==='duels',id=val(duel?'dvSuite':'scope');
    const s=versions.find(v=>v.id===id);
    const total=s?s.items.length*(duel?2*Number(val('dvN')):1):0;
    box.innerHTML=s?`<details><summary>预览 ${s.items.length} 道题 · 预计问答 ${total} 次</summary>${table(['客户问题','预期结果'],s.items.map(i=>tr(question(i),expectation(i.spec))))}</details>`:'';
    if(!duel)for(const b of $('page').querySelectorAll('[data-act=full],[data-act=version]'))b.disabled=!s;
}
document.addEventListener('input',({target:e})=>{
    if(issueFilterIds.includes(e.id))filterIssues();
    if(['dvSuite','dvN','scope'].includes(e.id))previewScope();
});
// 窗口变窄时收起筛选区但保留已选条件，返回大屏恢复可见，避免隐藏已生效的筛选。
matchMedia('(min-width: 961px)').addEventListener('change',event=>{
    const filters=document.querySelector('.set-limits');
    if(filters)filters.open=event.matches||!!val('setCategory')||!!val('setState');
});
// 维护菜单不覆盖用户后续点击的题目，选择某一操作后自动关闭。
document.addEventListener('click',event=>{
    const tools=document.querySelector('.set-tools[open]');
    if(tools&&!tools.querySelector('summary').contains(event.target))tools.open=false;
});
