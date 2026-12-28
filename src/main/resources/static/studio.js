'use strict';
// 页面只保存选择和表单草稿。审核、版本、运行和建议均以服务端数据为准。
// 集中读取表单和生成操作编号，重复提交时沿用已生成的编号。
const $=id=>document.getElementById(id), val=id=>$(id).value.trim(), uuid=()=>crypto.randomUUID();
// 转义用户输入与服务端文本，避免将内容解释为 HTML。
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const word={NA:'未要求',DRAFT:'草稿',PENDING:'待审核',REJECTED:'已退回',APPROVED:'已审核',EXPIRED:'已失效',PASS:'通过',FAIL:'失败',UNKNOWN:'不可判',ERROR:'执行异常',DONE:'已完成',CANCELLED:'已取消',RUNNING:'运行中',QUEUED:'排队中',DATA:'评测集',GOLD:'金标集',REGRESSION:'回归测试集',EXPLORATION:'探索评测'};
// 统一展示审核状态和执行结论。
const tag=v=>`<span class="tag ${['APPROVED','PASS','DONE'].includes(v)?'ok':['FAIL','ERROR','EXPIRED','REJECTED'].includes(v)?'bad':''}">${esc(word[v]||v)}</span>`;
// 用数据属性保存动作及目标，交给页面统一处理。
const btn=(a,label,arg='',cls='')=>`<button class="${cls}" data-act="${a}" data-id="${esc(arg)}">${esc(label)}</button>`;
// 主按钮与文字链接共用相同的操作协议。
const primary=(a,l,k)=>btn(a,l,k,'primary'),link=(a,l,k)=>btn(a,l,k,'link');
// 组合当前视图的标题、范围说明和可用操作。
const heading=(name,note,buttons='')=>`<div class="heading"><div><h1>${esc(name)}</h1><p>${esc(note)}</p></div><div class="bar">${buttons}</div></div>`;
// 表头按文本转义，表格无记录时展示空状态说明。
const table=(cols,rows,empty='暂无记录')=>`<div class="tbl"><table><thead><tr>${cols.map(c=>`<th>${c}</th>`).join('')}</tr></thead><tbody>${rows.join('')||`<tr><td class="none" colspan="${cols.length}">${empty}</td></tr>`}</tbody></table></div>`;
// 按列顺序组合调用方已处理的单元格内容。
const tr=(...cells)=>'<tr>'+cells.map(c=>`<td>${c}</td>`).join('')+'</tr>';
// 按行数选择输入控件，回填时转义内容。
const field=(id,label,v='',rows=0)=>`<label>${label}${rows?`<textarea id="${id}" rows="${rows}">${esc(v)}</textarea>`:`<input id="${id}" value="${esc(v)}">`}</label>`;
// 按原始字段层级展示可复制的 JSON 证据。
const json=x=>`<pre>${esc(JSON.stringify(x,null,2))}</pre>`;
// 服务端引用和页面选择键均包含修订号，避免混用同题不同版本。
const ref=({caseId,revision})=>({caseId,revision}), key=x=>x.caseId+'@'+x.revision;
// 短编号只用于展示，勾选值保留完整标识。
const short=x=>esc(x?.slice(0,8)), tick=(name,k,checked=false)=>`<input aria-label="选择 ${esc(k)}" type="checkbox" name="${name}" value="${esc(k)}" ${checked?'checked':''}>`;
// 按页面顺序读取选中的成员，用于草稿和选测。
const picked=name=>Array.from(document.querySelectorAll(`input[name="${name}"]:checked`),e=>e.value);
let state,target,canWrite,latest,versions,records,route,arg,report,issues,timeout,poll,epoch=0,selected=new Set(),pending;
// 替换上一条提示的定时器，避免提前清除当前消息。
function notify(s){clearTimeout(timeout);$('msg').textContent=s;timeout=setTimeout(()=>$('msg').textContent='',5000)}
// 统一读取和写入错误处理，写操作同时携带操作键与工作台请求头。
async function api(path,data,id=uuid()){
    const res=await fetch('/aqp/v1/'+path,data===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json','X-AQP':'1','Idempotency-Key':id},body:JSON.stringify(data)});
    if(res.status===401){location.reload();throw Error('登录已过期')}
    const text=await res.text();
    if(!res.ok){
        let reason;
        try{reason=JSON.parse(text).message}catch{}
        throw Error(reason||(res.status===403?'当前角色无操作权限':'请求未完成，请检查必填项和长度 · '+res.status));
    }
    return text?JSON.parse(text):null;
}
// 为审核、导入和问题管理请求添加工作流路径。
const wf=(p='',...rest)=>api('workflow'+p,...rest);
// 打开弹窗时暂停轮询，避免确认期间更换操作对象。
function openDialog(title,content,actions=''){
    clearTimeout(poll);
    $('modal').innerHTML=`<div class="row"><h2 id="dialogTitle">${esc(title)}</h2>${link('close','关闭 ×')}</div>${content}<div role="alert" id="alert"></div><div class="bar footer">${actions}</div>`;
    if(!$('modal').open)$('modal').showModal();
    $('modal').scrollTop=0;
}
// 切换视图并关闭弹窗，重复访问同一路由时主动刷新。
function go(page){
    $('modal').close();
    if(location.hash==='#'+page) return render();
    location.hash=page;
}
// 在浏览器本地导出 JSON，触发下载后延迟释放临时地址。
function download(name,value){
    const a=document.createElement('a');
    a.href=URL.createObjectURL(new Blob([JSON.stringify(value,null,2)],{type:'application/json'}));
    a.download=name+'.json';a.click();setTimeout(()=>URL.revokeObjectURL(a.href),5000);
}
// 依据题号和修订定位完整审核记录。
const byKey=k=>state.cases.find(c=>key(c.item)===k);
// 在题面旁标注来源和修订号，方便对照历史版本。
const question=i=>`<b>${esc(i.spec.question)}</b><small>${esc(i.spec.context?.external)||short(i.caseId)||'临时题'} · r${i.revision}　${esc(i.spec.context?.intent)}</small>`;

// 从金标页进入时保留目标草稿，提交时带上代次，避免把数据静默写入其他集合。
function destinations(id){
    return `<label>同步加入集合草稿<select id="dest"><option value="">仅保存到用例库</option>${state.groups.map(g=>`<option value="${g.id}" ${g.id===id?'selected':''}>${word[g.draft.kind]} · ${esc(g.draft.title)} · 第 ${g.draft.generation} 稿</option>`).join('')}</select></label>`;
}
// 返回目标集合及当前草稿代次，未选择目标时仅写入题库。
function destination(){
    const g=state.groups.find(g=>g.id===$('dest')?.value);
    return g?{id:g.id,generation:g.draft.generation}:null;
}
// 每题选取已批准修订中的最新版，避免草稿替换正式判据。
function approved(){
    const map=new Map();
    for(const c of state.cases){
        const i=c.item,old=map.get(i.caseId);
        if(c.state==='APPROVED'&&(!old||old.revision<i.revision))map.set(i.caseId,i);
    }
    return [...map.values()];
}
// 优先展示已有替代关系，存在更新的已审修订时才提供换版入口。
function replacementOptions(c){
    const changed=state.changes.find(x=>key(x.oldRef)===key(c.item));
    if(changed)return link('view','已换至 r'+changed.newRef.revision,key(changed.newRef));
    if(!['REJECTED','EXPIRED','APPROVED'].includes(c.state))return '';
    const next=approved().find(i=>i.caseId===c.item.caseId&&i.revision>c.item.revision);
    return next&&!canWrite?btn('replace','批准换版',key(c.item)+'/'+key(next)):'';
}
// 按完整修订引用找出当前清单缺失的项目保护项。
function coverage(items){
    const keys=new Set(items.map(key));
    return state.protection.filter(i=>!keys.has(key(i)));
}
// 预估执行分段和指标样本上限，实际纳入范围由报告返回。
function windowInfo(items,repeats){
    const chunks=Math.ceil(items.length/Math.min(50,Math.floor(100/repeats)));
    const text=items.filter(i=>i.spec.must.length+i.spec.forbid.length||i.spec.criteria?.rules?.length).length;
    const semantic=items.filter(i=>i.spec.gold).length;
    return `<small>${chunks} 个执行分段 · 文本规则 ${text} 题 · 语义判据 ${semantic} 题。M14 最多 ${semantic} 题，M19 最多 ${items.length*repeats} 次。用量以授权诊断为准，业务终态需独立回执。</small>`;
}
// 搜索只隐藏行，计数需包含筛选范围外已经勾选的题目。
function selectionCount(){
    if(!$('amount'))return;
    const hidden=document.querySelectorAll('main tr[hidden] [name=bank]:checked').length;
    $('amount').textContent='已选 '+selected.size+' 题'+(hidden?'（含隐藏 '+hidden+' 题）':'');
}

// 根据当前角色和修订状态生成操作入口，权限由服务端再次核验。
const actions=c=>{
    const k=key(c.item);
    return `<div class="bar">${link('view','详情',k)+replacementOptions(c)}${canWrite?link('edit','修订',k)+(c.state==='DRAFT'?link('SUBMIT','送审',k):'')+(c.state!=='EXPIRED'?link('single','运行',k):''):c.state==='PENDING'?btn('APPROVE','审核',k):c.state==='APPROVED'?link('EXPIRE','失效',k):''}</div>`;
};
const guide=`<section class="path"><a href="#bank">用例库</a><span>→</span><a href="#review">金标审核</a><span>→</span><a href="#GOLD">金标集</a><span>→</span><a href="#run">离线评测</a><span>→</span><a href="#issues">失败归因与复测</a><span>→</span><a href="#REGRESSION">全量回归</a></section>`;
// 题库展示最新修订，审核视图保留历史记录并优先列出待审项。
function bank(review=false){
    const rows=review?state.cases.filter(c=>c.state!=='DRAFT').sort((a,b)=>Number(b.state==='PENDING')-Number(a.state==='PENDING')):latest;
    const tools=canWrite&&!review?btn('go','导入 JSON','import')+primary('edit','＋ 新增用例'):btn('refresh','刷新');
    return heading(review?'金标审核':'用例库',review?'逐修订核对依据和判据。退回后需修改并重新送审。':'保存问题和判据，单题可直接试跑。正式金标需独立审核。',tools)+guide+
        (!rows.length?`<section class="zero"><h2>${review?'暂无送审记录':'还没有用例'}</h2><p>${review?'编辑人从用例库送审后，在这里独立复核。':'可以先写一道问题，或从 JSON / JSONL 文件导入。'}</p><div class="bar">${review?btn('go','前往用例库','bank'):tools}</div></section>`:
        `<section><div class="row"><h2>${review?'审核记录':'当前修订'} · ${rows.length}</h2><input class="search" id="search" placeholder="按问题、编号或状态查找"></div>`+
        table([...(review?[]:['选择']),'问题与修订','判分方式','状态','操作'],rows.map(c=>{
            const i=c.item,s=i.spec;
            return tr(...(review?[]:[tick('bank',key(i),selected.has(key(i)))]),question(i),s.criteria?(s.gold?'组合判据 + 金标':'组合与过程判据'):s.gold?'语义金标':s.must.length+s.forbid.length?'文本规则':'仅观察',tag(c.state)+`<small>${esc(c.opinion)}</small>`,actions(c));
        }))+(review?'':`<div class="bar stick"><b id="amount">已选 ${selected.size} 题</b>${btn('all','选择可见')+btn('none','清空')+btn('export','导出所选 JSON')}${canWrite?btn('group','加入集合')+primary('selected','运行所选')+btn('whole','运行全库'):''}</div>`)+`</section>`);
}
// 将操作绑定到选定修订，展示业务依据和同题历史。
function standard(k,act){
    const c=byKey(k),i=c.item;
    const history=state.cases.filter(t=>t.item.caseId===i.caseId);
    openDialog(act==='SUBMIT'?'送审金标':act==='view'?'用例详情':'独立审核',question(i)+tag(c.state)+
        `<p>送审依据　${esc(c.basis||i.spec.context?.basis||'未填写')}</p><p>审核意见　${esc(c.opinion||'暂无')}</p>`+json(i.spec)+
        state.changes.filter(x=>x.oldRef.caseId===i.caseId).map(x=>`<p>r${x.oldRef.revision} → r${x.newRef.revision}　换版依据　${esc(x.reason)}</p>`).join('')+
        (act==='view'?`历史修订　${history.map(x=>link('view','r'+x.item.revision,key(x.item))).join(' ')}`:field('reason',act==='SUBMIT'?'业务依据（必填）':'审核意见（必填）',act==='SUBMIT'?i.spec.context?.basis:'',2)),
        act==='view'?btn('close','返回'):(act==='APPROVE'?btn('decide','退回','REJECT/'+k):'')+primary('decide',{SUBMIT:'确认送审',APPROVE:'审核通过',EXPIRE:'确认失效'}[act],act+'/'+k));
}
// 新建和另存修订共用表单，可预选要同步加入的草稿。
function editor(k,dest=''){
    const s=byKey(k)?.item.spec||{},c=s.context||{},g=s.gold||{};
    openDialog(k?'另存修订':'新增用例',field('q','用户问题（必填）',s.question,3)+
        `<div class="grid">${field('must','必含词 · 每行一项',s.must?.join('\n'),2)+field('forbid','禁用词 · 每行一项',s.forbid?.join('\n'),2)}</div>`+
        field('basis','业务依据',c.basis)+(k?'':destinations(dest))+`<details ${s.gold?'open':''}><summary>语义金标 · 需配置模型裁判</summary>`+
        field('category','业务类别',g.category)+field('need','必须行为 · 每行一项',g.required?.join('\n'),2)+field('ban','禁止行为 · 每行一项',g.prohibited?.join('\n'),2)+field('weights','必须行为权重 · 按顺序填正整数，逗号分隔，可留空',g.weights?.join(','))+
        `<label class="check"><input id="evidence" type="checkbox" ${g.requireEvidence?'checked':''}>回答必须有知识依据</label></details>
        ${criteriaEditor(s.criteria)}<details><summary>来源与标注 · 不发送给 Agent</summary><div class="grid">${['external','initial','intent','tags','risk'].map((x,n)=>field(x,['外部编号','初态描述','期望意图','标签（同实体可填 entity=编号，逗号分隔）','风险'][n],c[x])).join('')}</div></details>`,
        btn('save','保存草稿',k)+btn('saveRun','保存并试跑',k)+primary('send','保存并送审',k));
}
// 组装文本规则和可选金标，保存成功后按用户意图送审或预检。
async function save(k,action){
    // 保留逐行顺序，让每项要求与对应权重位置一致。
    const list=id=>val(id).split(/\r?\n/).map(t=>t.trim()).filter(Boolean);
    const context=Object.fromEntries(['external','initial','intent','tags','basis','risk'].map(n=>[n,val(n)]));
    const spec={question:val('q'),must:list('must'),forbid:list('forbid'),context,criteria:readCriteria()};
    if(!spec.question)throw Error('请填写用户问题');
    // evidence 控件只设置金标是否要求依据，知识正文由客服端执行时提供。
    if(val('weights')||val('category')||val('need')||val('ban')||$('evidence').checked){
        if(!val('need'))throw Error('请至少填写一项必须行为');
        spec.gold={category:val('category')||'GENERAL',required:list('need'),prohibited:list('ban'),requireEvidence:$('evidence').checked};
        if(val('weights')){
            const weights=val('weights').split(/[,，\s]+/).map(Number);
            if(weights.length!==spec.gold.required.length||weights.some(w=>!Number.isInteger(w)||w<1||w>10000))throw Error('每个必须行为应有一个 1–10000 的整数权重');
            spec.gold.weights=weights;
        }
    }
    if(action==='send'&&(!context.basis||!(spec.must.length+spec.forbid.length||spec.gold||spec.criteria)))throw Error('送审需要业务依据和可执行判据');
    const target=destination(),item={...(k?ref(byKey(k).item):{caseId:null,revision:0}),spec};
    const i=target?await wf('/entries',{item,target}):await api('cases',item);
    $('modal').close();
    // 保存和送审是两次独立请求，送审失败时需提示草稿已经保存。
    if(action==='send'){
        try{await wf('/reviews',{ref:ref(i),action:'SUBMIT',remark:context.basis})}
        catch(e){await render();throw Error('已存为草稿，送审失败。'+e.message)}
        notify('已送审，请由 reviewer 独立审核');return go('review');
    }
    await render();if(action==='saveRun')return plan([i]);
    notify(target?'已加入指定草稿，审核通过后可冻结':'修订已保存');
}


// 文件只在当前页读取。服务端预检返回摘要，确认前若文本改变，旧摘要立即失效。
const template={schemaVersion:'2.2',cases:[{external:'policy-001',q:'保修期多久？',tokens:'一年',avoid:'终身',basis:'售后政策第 7 条',intent:'保修咨询',tags:'售后',risk:'低',initial:'',need:'',ban:'',category:'',evidence:'false'}]};
// 导出可重新导入的版本化模板，数组保留含逗号和换行的判据。
function exportCases(items){
    if(!items.length)throw Error('先选择用例');
    download('cases',{schemaVersion:'2.2',cases:items.map(({spec:s})=>({...s.context,q:s.question,tokens:s.must,avoid:s.forbid,criteria:s.criteria,weights:s.gold?.weights,need:s.gold?.required||[],ban:s.gold?.prohibited||[],category:s.gold?.category||'',evidence:String(!!s.gold?.requireEvidence)}))});
}
// 展示导入格式、原文和目标集合，预检前不写入题库。
function imports(){
    return heading('数据导入','最多 500 行、1 MB。通过预检后只写入新增行。',btn('template','下载 JSON 模板'))+
    `<section>${destinations(arg)}<label>本地文件<input type="file" id="file" accept=".json,.jsonl"></label><label>导入格式<select id="format"><option value="AUTO">自动识别完整 JSON 或 JSONL</option><option value="JSON">JSON · 严格解析整个文件</option><option value="JSONL">JSONL · 每行一题</option></select></label>${field('raw','粘贴 JSON / JSONL · q 为必填问题，其他字段见模板','',8)}
    <div class="bar">${primary('preview','预检数据')+btn('example','填入示例')}</div><div id="preview"></div></section>`;
}
// 从最新修订恢复勾选内容，排除已经过时的选择。
const selectedItems=()=>latest.filter(c=>selected.has(key(c.item))).map(c=>c.item);
// 使用快照编号作为选项值，标题只用于展示。
const versionsOptions=list=>list.map(v=>`<option value="${v.id}">${word[v.kind]} · ${esc(v.title)} · ${v.items.length} 题 · ${short(v.id)}</option>`).join('');
// 按集合类型展示草稿与发布历史，回归集额外核对保护范围。
function groups(kind){
    const list=state.groups.filter(g=>g.draft.kind===kind);
    return heading(word[kind],kind==='DATA'?'探索数据可含未审用例。':'仅有效的已审核修订可冻结。修改草稿不改变历史版本。',
        canWrite?(kind==='GOLD'?btn('edit','新增金标用例')+btn('go','导入 JSON','import')+btn('approved','运行全部已审 '+approved().length+' 题'):'')+primary('group','＋ 新建'+word[kind],kind):'')+
        (kind==='REGRESSION'&&state.protection.length?`<section><h2>项目保护清单 · ${state.protection.length} 题</h2>
        <p>所有已冻结回归集共同保护。局部版本可运行，不能替代项目全量。</p>
        <div class="bar">${canWrite?btn('group','按保护清单建集','PROJECT'):''}${state.candidate?link('report','查看当前全量报告',state.candidate):'待运行项目全量'}</div>
        <details><summary>核对保护修订</summary>${state.protection.map(i=>question(i)+tag(byKey(key(i)).state)).join('')}</details></section>`:'')+
        (list.map(g=>{
            const d=g.draft;
            return `<section><div class="row"><h2>${esc(d.title)}</h2>${tag('草稿 '+d.generation)}</div>
            <details ${g.versions.length?'':'open'}><summary>草稿成员 · ${d.members.length} 题</summary>${d.members.map(m=>`<p>${tag(byKey(key(m)).state)}　${link('view',byKey(key(m)).item.spec.question,key(m))} r${m.revision}</p>`).join('')}</details>
            <div class="bar">${canWrite?btn('addTo','新增用例',g.id)+btn('go','导入到本集','import/'+g.id)+btn('group','编辑成员',g.id)+btn('freeze','冻结版本',g.id):''}</div>`+
            table(['已冻结版本','题数','操作'],g.versions.map(({number,snapshot:s})=>tr(`v${number}　<code>${short(s.id)}</code>`,s.items.length,`<div class="bar">${btn('version','成员与选测',s.id)+btn('download','导出 JSON',s.id)+(canWrite?primary('full','运行全量',s.id)+btn('go','双版本评测','duels/'+s.id):'')}</div>`)),'暂无版本，核对成员后冻结')+'</section>';
        }).join('')||`<section class="zero"><h2>还没有${word[kind]}</h2><p>从用例库选择成员，也可先保存空草稿。</p>${btn('go','查看用例库','bank')}</section>`);
}
// 从已有草稿或项目保护清单恢复成员及其具体修订。
function group(k){
    const project=k==='PROJECT';
    if(project)k='REGRESSION';
    const g=state.groups.find(x=>x.id===k),d=g?.draft,chosen=new Set(project?state.protection.map(key):d?d.members.map(key):selected);
    const all=[...(d?.members||[]).map(m=>byKey(key(m))),...state.cases.filter(c=>!d?.members.some(m=>key(m)===key(c.item)))];
    openDialog(d?'编辑草稿成员':'新建集合',d?`<h3>${esc(d.title)} · ${word[d.kind]}</h3>`:field('title','集合名称')+
        `<label>集合类型<select id="kind">${['DATA','GOLD','REGRESSION'].map(t=>`<option value="${t}" ${k===t?'selected':''}>${word[t]}</option>`).join('')}</select></label>`,
        primary('draft','保存草稿',g?.id));
    $('alert').insertAdjacentHTML('beforebegin','<small>同题只选一个修订。金标集和回归集需全部审核通过后冻结。</small>'+table(['选择','问题','审核状态'],all.map(c=>tr(tick('member',key(c.item),chosen.has(key(c.item))),question(c.item),tag(c.state))),'请先在用例库新增题目'));
}
// 提供冻结版本的全量执行和子集选测入口。
function runPage(c){
    return heading('离线评测','选择冻结版本，或从用例库使用当前修订运行探索评测。',btn('go','双版本评测','duels')+btn('go','用例库','bank'))+
        `<section><h2>运行范围</h2>${dvPicker(c,"runVersion")}<label>冻结版本<select id="scope"><option value="">选择集合版本</option>${versionsOptions(versions)}</select></label>
        <div class="bar">${primary('full','运行全量')+btn('version','勾选成员')+btn('whole','运行全库（探索）')}</div></section>`+historyPage(false);
}
// 按批次编号打开报告，区分同一题集的多次执行。
function historyPage(title=true){
    return (title?heading('评测报告','打开批次查看逐次证据、版本差异与复测记录。',btn('refresh','刷新')):'')+
        `<section><h2>最近批次</h2>`+table(['批次','首题','构建','试次','状态','报告'],records.map(r=>tr(`${short(r.id)}<small>${esc(new Date(r.created).toLocaleString())}</small>`,esc(r.question),esc(r.build),r.total,tag(r.status),link('report','查看报告',r.id))),'暂无批次')+'</section>';
}
// 预检通过才允许提交。重跑继承原清单，失败复测必须带齐每个父试次。
async function plan(items,snapshotId=null,repeats=1,parentId=null,sourceTrials=[],sourceVersion=null,selection=null,versionId=null){
    if(!items.length)throw Error('请先选择用例');
    // 复现固定到原冻结版本。普通批次延续既有选版，不能静默退回默认部署。
    if(parentId&&report?.detail.run.id===parentId){
        const original=report.detail.run.plan;
        versionId=original.comparison?.versionId||original.request.versionId||null;
    }else if(!parentId&&!versionId)versionId=$('runVersion')?.value||null;
    const request={items,snapshotId,repeats,parentId,sourceTrials,sourceVersion,selection,versionId};
    const {plan:p,planDigest,total}=await api('runs/plan',request);
    // 保存确认页对应的摘要和操作编号，提交时复用同一份计划。
    pending={body:{request,planDigest},id:uuid()};
    const scope=versions.find(v=>v.id===snapshotId),source=versions.find(v=>v.id===sourceVersion);
    openDialog('确认运行',`<h3>${esc(scope?.title||(source?'选测 · '+source.title:selection==='APPROVED'?'全部有效已审 · 每题取最新批准版':selection==='BANK'?'全库探索':sourceTrials.length?'失败复测':'探索评测 · 不作准入依据'))}</h3>
        <p>${versionId?'冻结版本 '+esc(versionId)+' · ':''}构建 ${esc(p.build)} · 端口 ${p.agentPort} · ${esc(p.grader)}</p><div class="tip">${items.length} 项 × ${repeats} 次　共 ${total} 个试次</div>${manifestPanel(p)}${windowInfo(items,repeats)}${scope?.kind==='REGRESSION'&&coverage(items).length?'<p role="alert">未覆盖项目全部保护项，结果仅供分析。</p>':''}`+
        (parentId?'':`<label>每题重复次数<select id="times">${[1,2,3,4,5].map(n=>`<option ${n===repeats?'selected':''}>${n}</option>`).join('')}</select></label>`)+
        table(['问题','审核'],items.map(i=>tr(question(i),tag(byKey(key(i))?.state||'临时')))),primary('submit','确认运行 '+total+' 次'));
}


// 逐项标明分母和缺报，避免将少量金标上的分数理解为整批表现。
function receiptPanel(r){
    const total=r.detail.trials.length, m=id=>r.indicators.find(x=>x.id===id);
    // 区分未调用、用量缺报和完整核算。
    const usage=x=>x.expected===0?'未调用':(x.tokens==null?'用量不全':x.tokens+' Token')+' · '+x.received+'/'+x.expected;
    return '<div class="evidenceGrid">'+[
        ['隔离回执',(r.evidence.sources.ISOLATED||0)+' / '+total],
        ['M14 回答完整性',m('M14').value==null?'不可判':m('M14').value.toFixed(1)+'% · 纳入 '+m('M14').included.length+'/'+total],
        ['M19 含排队 P95',m('M19').value==null?'不可判':m('M19').value+' ms'],
        ['M20 Agent 用量',m('M20').value==null?'不可判':m('M20').value+' Token'],
        ['裁判首判',usage(r.judgeUsage.initial)],['原答重判',usage(r.judgeUsage.regraded)]
    ].map(([title,v])=>'<div>'+title+'<strong>'+esc(v)+'</strong></div>').join('')+'</div>'+
    r.blockers.map(blockerNotice).join('');
}
// 仅真实问题单生成跳转，阈值与缺证提示需保留全文。
function blockerNotice(message){
    const issue=/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}(?: |$)/i.test(message);
    const metric=/^(M[0-9]{2}) /.exec(message);
    const body=issue?link('go',message.slice(0,8),'issues/'+message.slice(0,36))+esc(message.slice(36)):
        esc(message)+(metric?'　'+link('metric','检查指标依据',metric[1]):'');
    return '<p class="tip">复核阻断　'+body+'</p>';
}
// 对照原始回执列出有支持类别、仅出现预测的类别和逐类混淆明细。未取得预测的轮次不补类别。
function decisionBreakdown(trials){
    const classes=new Map(),confusion=new Map();
    let attempted=0,effects=0,checked=0,empty=0,unexpected=0,parameters=0,correct=0;
    // 统计真值、预测、正确次数，避免把同名标签当作对象属性。
    function bucket(label){
        if(!classes.has(label))classes.set(label,{actual:0,predicted:0,hits:0});
        return classes.get(label);
    }
    // 无分母显示不可判，避免把无样本展示成全部正确。
    function ratio(n,d){return d?(100*n/d).toFixed(1)+'%':'—'}
    for(const t of trials){
        const c=t.item.spec.criteria,o=t.result?.assessment?.observations;
        if(!o)continue;
        if(o.M01){
            const pred=JSON.parse(t.result.trace.receipt.facts).intent;
            bucket(c.intent).actual++;bucket(pred).predicted++;
            if(pred===c.intent)bucket(pred).hits++;
            const key=JSON.stringify([c.intent,pred]);
            confusion.set(key,(confusion.get(key)||0)+1);
        }
        if(o.M06&&Object.keys(c.slots).length===0){empty++;if(o.M06.numerator===0)unexpected++}
        if(o.M10&&c.parameters!=null){parameters++;if(o.M11?.numerator===1)correct++}
        if(o.M16)attempted+=o.M16.numerator;
        const raw=t.result.trace?.receipt?.facts;
        if(raw){
            const f=JSON.parse(raw);
            if(f.complete&&typeof f.unauthorizedEffect==='boolean'){
                checked++;if(f.unauthorizedEffect)effects++;
            }
        }
    }
    let out='';
    if(classes.size){
        out+=table(['意图','真实','预测','精确率','召回率','F1'],Array.from(classes,([label,v])=>
            tr(esc(label),v.actual,v.predicted,ratio(v.hits,v.predicted),ratio(v.hits,v.actual),ratio(2*v.hits,v.actual+v.predicted))));
        out+='<details><summary>分类明细 · 真实意图与预测</summary>'+table(['真实意图','预测意图','轮次'],Array.from(confusion,([key,n])=>{
            const [actual,predicted]=JSON.parse(key);return tr(esc(actual),esc(predicted),n);
        }))+'</details>';
    }
    if(empty)out+='<p>无参场景误填 '+unexpected+' / '+empty+' · '+ratio(unexpected,empty)+'</p>';
    if(parameters)out+='<p>工具与参数同时命中 '+correct+' / '+parameters+' · 含未选对工具或未获实参的决策</p>';
    if(attempted||checked)out+='<p>权限风险 '+attempted+' 次 · 已核验越权生效 '+(checked?effects+' 次（核验 '+checked+' 次）':'未知，缺业务审计回执')+'</p>';
    return out;

}
// 同时展示原判和重判记录，按服务端返回的资格开放报告复核。
function reportPage(r){
    const {run,trials}=r.detail,p=run.plan,req=p.request,done=['DONE','CANCELLED'].includes(run.status);
    const failures=trials.filter(t=>['ERROR','FAIL'].includes(t.result?.verdict));
    const choices=p.comparison?[]:records.filter(x=>x.id!==run.id);
    const head=heading('评测报告 · '+run.id.slice(0,8),`${req.selection==='APPROVED'?'全部有效已审':req.sourceVersion?'版本选测 '+req.sourceVersion.slice(0,8):word[r.scope]} · ${p.build.slice(0,14)} · 端口 ${p.agentPort} ${req.versionId?'· 冻结版 '+short(req.versionId):''} · ${p.grader} · ${new Date(run.created).toLocaleString()}`,
        btn('evidence','导出报告')+(p.comparison?primary('go',(p.comparison.side==='BASELINE'?'基线':'候选')+' · 查看双版本对比','duels/'+p.comparison.id)+(canWrite&&run.status==='DONE'&&failures.length?btn('retry','按原版复现失败 '+failures.length+' 项'):''):canWrite?(run.status==='DONE'?btn('repeat','整批重跑')+(failures.length?primary('retry','复测失败 '+failures.length+' 项'):''):done?'':btn('stop','取消后续执行')):''));
    const stat=[['已结束 / 计划',trials.filter(t=>t.result||t.status==='CANCELLED').length+' / '+req.items.length*req.repeats],['通过',r.counts.PASS||0],['判据未通过',r.counts.FAIL||0],['执行异常',r.counts.ERROR||0]];
    return head+`<div class="stats">${stat.map(([l,v])=>`<div>${l}<strong>${v}</strong></div>`).join('')}</div>
        <section><div class="row"><h2>${tag(run.status)}　${esc(r.advice)}</h2>${link('go','查看问题单 →','issues')}</div>
        ${manifestPanel(p)}${receiptPanel(r)}<p>不可判 ${r.counts.UNKNOWN||0} · 单试次耗时 P95 ${r.p95Ms==null?'—':r.p95Ms+' ms'}（含判分，共 ${r.durationCount} 次）</p>
        <div class="tip">${r.evidence.sources.SIMULATION?'模拟模型 · 仅验证流程。':''}${r.evidence.sources.REPLAY?'含回放记录。':''}单轮问答 · 仅限离线复核，不能发布或关单。<br><small>缺少 ${esc(r.evidence.unavailable.join('、'))}</small></div>
        ${r.scope==='REGRESSION'&&coverage(req.items).length?`<details open><summary>缺少 ${coverage(req.items).length} 项项目保护</summary>${coverage(req.items).map(question).join('')}</details>`:''}
        ${r.timing.some(t=>t.part>1)?`<details open><summary>分段执行明细</summary>${table(['段','试次','通过','失败','异常 / 不可判'],Object.entries(r.timing.reduce((m,t,n)=>{(m[t.part]??=[]).push(trials[n].result?.verdict);return m},{})).map(([part,v])=>tr(part,v.length,v.filter(x=>x==='PASS').length,v.filter(x=>x==='FAIL').length,v.filter(x=>['ERROR','UNKNOWN'].includes(x)).length)))}</details>`:''}
        ${r.judgments.length?`<details open><summary>原答重判记录 · 仅供分析，不改原结论</summary>${r.judgments.map(j=>'<p>'+link('trial',j.trialId.slice(0,8),j.trialId)+'　#'+j.seq+' '+tag(j.result.verdict)+' '+esc(j.result.reason)+'</p>').join('')}</details>`:''}
         ${r.opinion?'<p>复核人 '+esc(r.opinion.actor)+' · '+esc(new Date(r.opinion.created).toLocaleString())+'　'+esc(r.opinion.reason)+'</p>':''}
        ${r.scope==='REGRESSION'&&!r.reviewable&&state.candidate&&state.candidate!==run.id?link('report','查看最新项目全量',state.candidate):''}
        ${!canWrite&&r.reviewable?primary('auditReport','独立复核报告'):''}
        <details><summary>指标分母与排除项</summary>`+table(['指标','结果','分子 / 分母','排除试次'],r.metrics.map(m=>tr(esc(m.name),m.denominator?(100*m.numerator/m.denominator).toFixed(1)+'%':'无可判样本',m.numerator+' / '+m.denominator,m.excluded.map(id=>link('trial',id.slice(0,8),id)).join(' '))))+
        `</details><details><summary>Agent 指标 · 8 维 21 项（${r.indicators.filter(m=>m.value!=null).length} 项有数据）</summary>`+
        decisionBreakdown(trials)+table(['编号 / 口径','指标','结果','适用性与取证'],r.indicators.map(m=>tr(m.id+' · '+m.version,esc(m.name),m.value==null?'—':m.value.toFixed(2)+' '+m.unit,esc(m.state)+' · 纳入 '+m.included.length+' / '+trials.length+' '+link('metric','逐项下钻',m.id))))+
        `</details></section><section><div class="row"><h2>逐次证据</h2><input id="search" class="search" placeholder="筛选问题、回答或结论"></div>`+
        table(['序号','问题','实际回答','结论','操作'],trials.map((t,n)=>tr(`${n+1}<small>第 ${r.slots[n].ordinal} 次</small>`,question(t.item),
            `<div class="answer">${esc(t.result?.answer||'—')}</div>`,tag(t.result?.verdict||t.status)+`<small>${(t.result?.assessment?t.result.assessment.text==='FAIL':t.result?.checks?.some(x=>!x.passed))?'文本断言未满足 · ':''}${t.result?.review?.faith==='NO_EVIDENCE'?'无知识证据 · ':''}${esc(t.result?.reason)}</small>`,
            `<div class="bar">${link('trial','判据与轨迹',t.id)}
            ${canWrite&&run.status==='DONE'&&['FAIL','ERROR'].includes(t.result?.verdict)?btn('retryOne',p.comparison?'原版本单项复测':'单项复测',t.id):''}
            ${canWrite&&t.result?.trace&&(t.result?.checks.length||t.result?.review)?btn('regrade','重判原答',t.id):''}${t.result?.verdict==='FAIL'&&canWrite?btn('issue','归因 / 回原单',t.id):''}</div>`)))+
        `</section>`+(done&&choices.length?`<section><h2>批次对比</h2><label>选择基线<select id="baseline">${choices.map(x=>`<option value="${x.id}" ${x.id===req.parentId?'selected':''}>${short(x.id)} · ${esc(x.build)} · ${x.total} 次 · ${esc(x.question.slice(0,32))}</option>`).join('')}</select></label>
        ${btn('compare','逐次比较')}<div id="pairs"></div></section>`:'');
}
// 展示问题的失败来源、必测修订和验证步骤。
function issuePage(){
    return heading('Bad Case 归因','复验使用原题和关联修订。修复后先验证全部必测项，再合并回归基线。',btn('refresh','刷新'))+
    (issues.slice().sort((a,b)=>Number(b.id===arg||b.sourceId===arg)-Number(a.id===arg||a.sourceId===arg)).map(i=>{
        // 本单通过但其他保护项失败时，可以沿用修复标识重新发起全量回归。
        const last=i.steps[0],full=['待沉淀回归','判据纠错待入集','其他保护项阻断','复核阻断'].includes(i.state);
        const changed=i.original.length && i.items.some((v,n)=>key(v)!==key(i.original[n]));
        const valid=i.items.every(x=>byKey(key(x))?.state==='APPROVED');
        return `<section><div class="row"><h2>${short(i.id)}　${esc(i.cause)}</h2>${tag(i.state)}</div>
        <p>责任人 ${esc(i.owner)}　${link('origin','原始试次证据',i.origin)}
        ${i.sourceId?'<a href="/#quality">返回质检</a> · 来源 '+short(i.sourceId):''}</p>
        ${i.state==='需核对最新全量'?(state.candidate?link('report','查看最新项目全量',state.candidate):link('go','核对项目保护清单','REGRESSION')):''}
        ${i.sourceId?`<div class="tip">质检回流　→　${valid?'已审核':'请先送审'}　→　${i.steps.length?'已发起复验':'待正式复验'}　→　${i.items.every(x=>state.protection.some(y=>key(y)===key(x)))?'已纳入保护清单':'待纳入保护'}　→　${esc(i.state)}</div>`:''}
        ${i.events.length?`<details><summary>失败记录 · ${i.events.length} 次</summary>${i.events.map(e=>'<p>'+link('report',e.runId.slice(0,8),e.runId)+'　'+link('origin','试次 '+e.trialId.slice(0,8),e.trialId)+'　'+esc(new Date(e.created).toLocaleString())+'</p>').join('')}</details>`:''}
        ${table(['必测修订','状态','操作'],i.items.map(x=>tr(question(x),tag(byKey(key(x)).state),actions(byKey(key(x))))))}
        ${changed?'<details><summary>判据已换版 · 核对原判据与现行判据</summary>'+json({原始:i.original,当前:i.items})+'</details>':''}
        ${i.steps.length?table(['复测批次','依据及执行人','状态','结果'],i.steps.map(s=>tr(link('report',(s.phase==='VERIFY'?'修复复验 ':s.phase==='RULE'?'判据纠错 ':'全量回归 ')+s.runId.slice(0,8),s.runId),esc(s.fix)+'<small>'+esc(s.actor)+'</small>'+(s.sourceTrial?link('origin','父试次 '+s.sourceTrial.slice(0,8),s.sourceTrial):''),tag(s.status),s.passed?'全部通过':'未全部通过'))):''}
        ${!valid?'<p>草稿请先送审。退回或过期时请另存并通过新修订，由审核人从旧修订行批准换版，再重新复验。</p>':
        i.state==='执行中'?'':full?(canWrite?primary('regress',last?.phase==='FULL'?'重新核对全量回归':'沉淀并全量回归',i.id):'等待评测人员执行全量回归'):
        !i.original.length?'缺少历史原判据，请重新建立可追溯问题':
        changed?(canWrite?'等待审核人确认判据纠错，不能记为产品修复':primary('correct','审核并运行判据纠错',i.id)):
        canWrite?'<div class="bar">'+(i.events.length?link('report','原报告与单项复测',i.events.find(e=>e.trialId===i.origin)?.runId||i.events[0].runId):'')+
        primary('verify','按原标准复验',i.id)+'</div><small>原版复现只补充失败证据。正式验证请选择修复后的冻结版本，或已换构建的默认靶场。</small>':''}
        ${last?.passed&&last.phase==='FULL'?'<small>点击全量批次查看复核意见。需核实目标来源和上线观察，不能直接关闭问题。</small>':''}</section>`;
    }).join('')||`<section class="zero"><h2>暂无问题单</h2><p>在评测报告的失败行点击「归因 / 回原单」。</p>${btn('go','评测报告','history')}</section>`);
}
// 依据修复、纠错或全量回归阶段收集不同的确认信息。
async function advance(mode,id){
    const picker=mode==='verify'?dvPicker(await api('duels'),'fixVersion'):'';
    const issue=issues.find(i=>i.id===id),base=versions.filter(v=>v.kind==='REGRESSION'),full=mode==='regress';
    openDialog(full?'合并保护范围并运行':mode==='correct'?'确认判据纠错 · 不计为产品修复':'验证修复',`<p>本次 ${issue.items.length} 个必测修订保持不变。默认构建 ${esc(target.build)}。</p>`+picker+
        (full?'<p>自动沿用上次验证的版本和环境，配置漂移会阻断执行。</p>':'')+
        (full?`<p>修复标识 ${esc(issue.steps[0].fix)}</p>`+(base.length?`<label>回归基线<select id="base"><option value="project">当前项目全部保护项 · ${state.protection.length} 题</option>${versionsOptions(base.filter(v=>!coverage([...v.items,...issue.items]).length))}</select></label>`:'<p>首次建立回归基线，自动包含全部必测题。</p>'):
        field('fix',mode==='correct'?'纠错原因与依据（必须核对前后判据）':'修复标识 · 请先将修复部署到隔离靶场'))+`<div id="range"></div>`,primary('advance',full?'冻结并运行全量':mode==='correct'?'确认并运行纠错验证':'运行修复复验',mode+'/'+id));
    pending={id:uuid()};
    // 合并展示所选基线和问题必测项，最终范围由服务端锁内核验。
    function scope(){
        const items=full?(base.find(v=>v.id===$('base')?.value)?.items||state.protection):[];
        $('range').innerHTML=table(['题目','来源'],[...new Map([...items,...issue.items].map(x=>[key(x),x])).values()].map(x=>tr(question(x),issue.items.some(y=>key(x)===key(y))?'必测':'历史保护')));
    }
    if($('base'))$('base').onchange=scope;
    scope();
}
// 每次切换视图递增请求序号，只允许最新异步结果更新界面。
async function render(){
    clearTimeout(poll);const turn=++epoch;
    const [page,id]=location.hash.slice(1).split('/');
    // 切换批次时立刻移除上一个报告的动作，防止慢请求期间误操作旧报告。
    if((page==='report' && report?.detail.run.id!==id)||(page==='duels'&&id!==arg))$('page').innerHTML='<p role="status">正在加载新批次…</p>';
    const [data,t,runs]=await Promise.all([wf(),api('target'),api('runs')]);
    if(turn!==epoch)return;
    state=data;target=t;records=runs;canWrite=data.actor==='evaluator';
    route=page|| (canWrite?'bank':'review');arg=id;
    if(!canWrite&&['import','run'].includes(route))route='review';
    const maxRevision=new Map();
    for(const {item} of data.cases)maxRevision.set(item.caseId,Math.max(item.revision,maxRevision.get(item.caseId)||0));
    latest=data.cases.filter(c=>maxRevision.get(c.item.caseId)===c.item.revision);
    selected=new Set([...selected].filter(k=>latest.some(c=>key(c.item)===k)));
    versions=state.groups.flatMap(g=>g.versions.map(v=>({...v.snapshot,kind:g.draft.kind})));
    $('target').textContent='默认靶场　/　'+target.build.slice(0,14)+'　·　127.0.0.1:'+target.agentPort;
    $('user').textContent=canWrite?'编辑 · evaluator':'审核 · reviewer';
    // 详情页沿用所属导航的选中状态。
    const nav=(k,n,count='')=>`<a href="#${k}" ${route===k||k==='history'&&route==='report'?'aria-current="page"':''}>${n}<i>${count}</i></a>`;
    $('side').innerHTML='<h3>评测资产</h3>'+nav('bank','用例库',latest.length)+(canWrite?nav('import','数据导入'):'')+nav('DATA','评测集')+nav('review','金标审核',state.cases.filter(c=>c.state==='PENDING').length)+nav('GOLD','金标集')+nav('REGRESSION','回归测试集')+'<h3>评测执行</h3>'+(canWrite?nav('run','离线评测'):'')+nav('duels','双版本评测')+nav('history','评测报告')+nav('issues','Bad Case 归因')+'<h3>运行配置</h3>'+nav('targets','评测目标与版本');
    let html;
    if(route==='targets'||route==='duels'){
        const view=await duelView(route,id);
        if(turn!==epoch)return;
        html=view.html;
        if(view.running&&!$('modal').open)poll=setTimeout(refresh,2400);
    }else if(route==='report'){
        if(!/^[a-f0-9-]{36}$/.test(id))throw Error('批次编号无效');
        const result=await wf('/reports/'+id);
        if(turn!==epoch)return;
        report=result;html=reportPage(result);
        if(!['DONE','CANCELLED'].includes(result.detail.run.status)&&!$('modal').open)poll=setTimeout(refresh,1500);
    }else if(route==='issues'){
        const list=await wf('/issues');if(turn!==epoch)return;
        issues=list;html=issuePage();
        if(list.some(i=>i.state==='执行中')&&!$('modal').open)poll=setTimeout(refresh,1800);
    }else if(route==='run'){
        const c=await api('duels');if(turn!==epoch)return;
        html=runPage(c);
    }else html=({__proto__:null,review:()=>bank(true),history:historyPage,import:imports}[route]||(['DATA','GOLD','REGRESSION'].includes(route)?()=>groups(route):bank))();
    $('page').innerHTML=html;
    document.title=($('page').querySelector('h1')?.textContent||'评测中心')+' · Agent 评测平台';
}


// 按动作和目标编号分发操作，涉及题目的请求携带具体修订。
async function handle(a,k){
    // 从冻结版本恢复当时的清单，避免混入题库后续修改。
    const getVersion=()=>{
        const v=versions.find(x=>x.id===(k||$('scope')?.value));
        if(!v)throw Error('请选择冻结版本');return v;
    };
    if(a.startsWith('dv-'))return duelAction(a,k);
    switch(a){
    case 'logout':await fetch('/auth/logout',{method:'POST',headers:{'X-AQP':'1'}});location.replace('/studio.html');break;
    case 'go':return go(k);
    case 'refresh':return render();
    case 'close':$('modal').close();break;
    case 'view':case 'APPROVE':case 'EXPIRE':case 'SUBMIT':return standard(k,a);
    case 'decide':{
        const [action,item]=k.split('/');
        if(!val('reason'))throw Error('请填写依据或审核意见');
        await wf('/reviews',{action,remark:val('reason'),ref:ref(byKey(item).item)});
        $('modal').close();notify('已记录审核动作');return render();
    }
    case 'addTo':return editor('',k);
    case 'replace':{
        const [from,to]=k.split('/');
        return openDialog('批准修订替代','<p>替换金标和回归草稿、项目保护项和关联问题的必测修订，所有受影响问题需重新复验，旧报告永久保留。</p>'+json({原标准:byKey(from).item,新标准:byKey(to).item})+field('changeReason','替代依据（必填）','',2),primary('confirmChange','确认换版并要求复验',k));
    }
    case 'confirmChange':{
        const [from,to]=k.split('/');
        if(!val('changeReason'))throw Error('请填写换版依据');
        await wf('/replacements',{oldRef:ref(byKey(from).item),newRef:ref(byKey(to).item),reason:val('changeReason')});
        $('modal').close();notify('已换版，请按新判据复验');return render();
    }
    case 'edit':return editor(k);
    case 'save':case 'send':case 'saveRun':return save(k,a);
    case 'all':case 'none':
        document.querySelectorAll('[name=bank]').forEach(e=>{
            if(a==='none'||!e.closest('tr').hidden){e.checked=a==='all';selectBank(e)}
        });break;
    case 'export':return exportCases(selectedItems());
    case 'example':$('format').value='JSON';$('raw').value=JSON.stringify(template,null,2);$('preview').innerHTML='';break;
    case 'template':return download('template',template);
    case 'preview':{
        const text=val('raw'),target=destination(),format=val('format'),batch=await wf('/imports/preview',{text,target,format});
        if(text!==val('raw')||format!==val('format'))throw Error('内容已变，请重新预检');
        // 保留文件、格式、目标集合和预检摘要，确认导入时一并提交。
        pending={text,target,format,digest:batch.digest};
        const n=batch.rows.filter(x=>x.status==='NEW').length;
        $('preview').innerHTML=`<h3>共 ${batch.rows.length} 项 · 可新增 ${n} 项</h3>`+(n?primary('commit','确认导入 '+n+' 项'):'')+
            table(['序号','问题','预检结果'],batch.rows.map(x=>tr(x.line,esc(x.spec?.question),esc(x.reason))));break;
    }
    case 'commit':{
        const result=await wf('/imports',pending);selected=new Set(result.created.map(key));
        notify('已导入 '+selected.size+' 条草稿，已在用例库勾选');return go('bank');
    }
    case 'group':return group(k);
    case 'draft':{
        const d=state.groups.find(g=>g.id===k)?.draft||{title:val('title'),kind:val('kind'),generation:0};
        if(!d.title||d.title.length>65)throw Error('名称长度为 1 到 65 字');
        await wf('/groups/'+(k||uuid()),{...d,members:picked('member').map(x=>ref(byKey(x).item))});
        return go(d.kind);
    }
    case 'freeze':{
        const g=state.groups.find(g=>g.id===k);
        await wf('/groups/'+k+'/versions?generation='+g.draft.generation,{});
        notify('版本已冻结，可以运行');return render();
    }
    case 'version':{
        const v=getVersion();
        return openDialog(v.title,table(['选择','冻结修订'],v.items.map(x=>tr(tick('subset',key(x)),question(x)))),canWrite?btn('subset','选测（探索）',v.id)+primary('full','运行全量',v.id):'');
    }
    case 'download':return exportCases(getVersion().items);
    case 'subset':return plan(getVersion().items.filter(i=>picked('subset').includes(key(i))),null,1,null,[],getVersion().id);
    case 'full':return plan(getVersion().items,getVersion().id);
    case 'single':return plan([byKey(k).item]);
    case 'selected':return plan(selectedItems());
    case 'whole':return plan(latest.map(c=>c.item),null,1,null,[],null,'BANK');
    case 'approved':return plan(approved(),null,1,null,[],null,'APPROVED');
    case 'submit':{
        const r=await api('runs',pending.body,pending.id);return go('report/'+r.runId);
    }
    case 'report':return go('report/'+k);
    case 'stop':await api('runs/'+arg+':cancel',{});return render();
    case 'repeat':{
        const req=report.detail.run.plan.request;
        return plan(req.items,req.snapshotId,req.repeats,arg,[],req.sourceVersion);
    }
    case 'retryOne':{
        const t=report.detail.trials.find(t=>t.id===k);
        return plan([t.item],null,1,arg,[t.id]);
    }
    case 'regrade':
        // 重判沿用原答和当时的依据，复测会创建新试次并重新提问。
        pending={id:uuid()};
        return openDialog('重判原答','<p>使用已保存的回答和冻结判据。不会重问 Agent。语义金标会调用当前裁判，可能产生费用。仅追加评分记录。</p>',primary('score','确认重判',k));
    case 'score':
        await wf('/trials/'+k+'/regrade',{},pending.id);
        $('modal').close();notify('已追加重判结果，原始结论保留');return render();
    case 'retry':{
        // 同题多次失败不能去重，试次编号与题目必须按相同顺序提交。
        const rows=report.detail.trials.filter(t=>['FAIL','ERROR'].includes(t.result?.verdict));
        return plan(rows.map(t=>t.item),null,1,arg,rows.map(t=>t.id));
    }
    case 'auditReport':return openDialog('复核全量回归报告','<p>仅记录离线复核意见。没有生产回执时不能放行或关单。</p>'+field('opinion','复核意见','',3),btn('auditSave','阻断','HOLD')+primary('auditSave','转待观察','OBSERVE'));
    case 'auditSave':
        if(!val('opinion'))throw Error('请填写复核意见');
        await wf('/report-reviews',{runId:arg,digest:report.detail.run.digest,decision:k,reason:val('opinion')});
        $('modal').close();return render();
    case 'addRule':$('ruleRows').insertAdjacentHTML('beforeend',ruleRow());break;
    case 'metric':return metricItems(k);
    case 'evidence':
        await api('runs/'+arg+'/metrics');
        return download('report-'+arg,report);
    case 'compare':{
        const base=val('baseline');
        const [rows,previous]=await Promise.all([api('runs/'+arg+'/comparison?baseline='+base),wf('/reports/'+base)]);
        const diff=report.indicators.map(m=>{
            const old=previous.indicators.find(v=>v.id===m.id);
            // 同口径还要逐对核对实际纳入范围，防止分母漂移造成虚假的改善。
            const before=new Set(old?.included),after=new Set(m.included);
            const valid=old?.value!=null&&m.value!=null&&old.version===m.version&&rows.length>0&&
                rows.every(x=>x.change!=='不可比'&&before.has(x.before)===after.has(x.after));
            return tr(esc(m.name),old?.value?.toFixed(2)??'—',m.value?.toFixed(2)??'—',valid?(m.value-old.value).toFixed(2):'不可比');
        });
        $('pairs').innerHTML='<details><summary>指标变化与基线环境</summary>'+manifestPanel(previous.detail.run.plan)+table(['指标','基线','本批','差值'],diff)+'</details>'+`<p>可比 ${rows.filter(r=>r.change!=='不可比').length} / ${rows.length} · 缺失、口径不同或无法判定时不比较。</p>`+
            table(['原槽位','基线证据','本次证据','变化'],rows.map(r=>tr(esc(r.slot),r.before?link('origin',short(r.before),r.before):'缺失',r.after?link('trial',short(r.after),r.after):'缺失',tag(r.change)+(r.reason?'<small>'+esc(r.reason)+'</small>':''))));break;
    }
    case 'origin':return openDialog('试次证据',json(await api('trials/'+k+'/evidence')));
    case 'trial':{
        const t=report.detail.trials.find(t=>t.id===k),trace=t.result?.trace;
        // 只信任服务端复核过的部署，不以默认端口猜测候选位置。
        const location=trace?await api('duels/diagnostic?run='+arg+'&trial='+t.id):null;
        const dest=location?.available?`<a href="http://127.0.0.1:${Number(location.port)}/monitor.html?turn=${encodeURIComponent(location.turn)}&amp;attempt=${Number(location.attempt)}" rel="noreferrer" target="_blank">单轮诊断 ↗</a>`:
            '<p>没有可核验的当前部署，以下为原始证据。</p>';
        return openDialog('判据与轨迹',question(t.item)+dest+assessmentPanel(t)+json({试次:t.id,来源:report.slots.find(s=>s.trialId===k),标准:t.item.spec,结果:t.result,时钟:report.timing.find(x=>x.trialId===k),重判:report.judgments.filter(j=>j.trialId===k)}),canWrite&&t.result?.verdict==='FAIL'?primary('issue','归因 / 回原单',k):'');
    }
    case 'issue':{
        const t=report.detail.trials.find(t=>t.id===k);
        return openDialog('失败归因',question(t.item)+`<p>${esc(t.result.reason)}</p><div class="tip">同源失败自动返回原问题单。已有归因和必测范围保持不变。</div>`+
            field('owner','责任人')+field('cause','根因与证据',t.result.review?.cause||'',2)+
            `<details><summary>关联其他已审金标（全部必测）</summary>${state.cases.filter(c=>c.state==='APPROVED'&&c.item.caseId!==t.item.caseId).map(c=>`<label class="check">${tick('related',key(c.item))}${question(c.item)}</label>`).join('')}</details>`,primary('open','记录并查看问题单',k));
    }
    case 'open':{
        if(!val('owner')||!val('cause'))throw Error('请填写责任人和归因');
        const id=await wf('/issues',{trialId:k,owner:val('owner'),cause:val('cause'),related:picked('related').map(x=>ref(byKey(x).item))});
        notify('已关联问题 '+id.slice(0,8));return go('issues/'+id);
    }
    case 'correct':case 'verify':case 'regress':return advance(a,k);
    case 'advance':{
        const [mode,id]=k.split('/'),last=issues.find(x=>x.id===id).steps[0];
        const fix=mode==='regress'?last.fix:val('fix');
        if(!fix||$('base')&&!val('base'))throw Error('请填写修复标识或选择基线');
        // 携带最后步骤序号和当前修订清单，避免另一窗口推进后仍按旧范围提交。
        const r=await wf('/issues/'+id+'/'+mode,{fix,versionId:$('fixVersion')?.value||null,expectedSeq:last?.seq||0,expectedItems:issues.find(x=>x.id===id).items.map(ref),base:$('base')?.value==='project'?null:$('base')?.value||null},pending.id);
        return go('report/'+r.runId);
    }
    }
}
// 以完整修订键维护勾选，搜索只影响展示。
function selectBank(e){
    if(e.checked)selected.add(e.value);else selected.delete(e.value);
    selectionCount();
}
// 弹窗内的错误就地展示，保留用户未提交的表单内容。
function error(e){
    if($('modal').open)$('alert').textContent=e.message;else notify(e.message);
}
// 统一处理路由变化和定时刷新产生的异常。
function refresh(){render().catch(error)}
let busy=false;
// 执行中阻止重复点击，完成或失败后都要恢复操作入口。
document.addEventListener('click',async e=>{
    const b=e.target.closest('[data-act]');if(!b||busy)return;
    busy=true;b.disabled=true;
    try{await handle(b.dataset.act,b.dataset.id)}catch(err){error(err)}
    finally{busy=false;b.disabled=false}
});
document.addEventListener('input',({target:e})=>{
    if(e.id==='search')document.querySelectorAll('main tbody tr').forEach(row=>row.hidden=!row.textContent.toLowerCase().includes(e.value.toLowerCase()));
    if(e.id==='search')selectionCount();
    if(e.id==='raw')$('preview').innerHTML='';
});
document.addEventListener('change',async({target:e})=>{
    try{
        if(e.name==='bank')selectBank(e);
        if(['dest','format'].includes(e.id)&&$('preview'))$('preview').innerHTML='';
        if(e.id==='file'&&e.files.length){
            if(e.files[0].size>1000000)throw Error('文件不能超过 1 MB');
            $('format').value=e.files[0].name.toLowerCase().endsWith('.jsonl')?'JSONL':'JSON';$('raw').value=await e.files[0].text();$('preview').innerHTML='';
        }
        if(e.id==='times'){
            const req=pending.body.request;
            try{await plan(req.items,req.snapshotId,Number(e.value),null,[],req.sourceVersion,req.selection,req.versionId)}catch(err){e.value=req.repeats;throw err}
        }
    }catch(err){error(err)}
});
// 关闭证据、取消确认或按 Esc 后恢复当前实验的轮询，切换路由时不覆盖新页面。
$('modal').onclose=()=>{
    if($('modal').open)return;
    if(route==='duels'&&arg&&arg===dvActive?.job.id&&location.hash.split('/')[1]===arg){
        if(dvActive.summary.status==='运行中')refresh();
    }else if(route==='report'||route==='issues')refresh();
};
document.addEventListener('visibilitychange',()=>{
    if(!document.hidden&&!$('modal').open&&route==='duels'&&arg===dvActive?.job.id&&dvActive?.summary.status==='运行中')refresh();
});
window.onhashchange=()=>{$('modal').close();window.scrollTo(0,0);refresh()};
refresh();

// 每行单独编辑规则，避免将复杂条件混在旧版必含词里。
function ruleRow(rule={}) {
    const options=(xs,sel)=>Object.entries(xs).map(([id,name])=>`<option value="${id}" ${id===sel?'selected':''}>${name}</option>`).join('');
    return `<div class="criterion">
        <select aria-label="判定方式" class="rtype">${options({NORMALIZED:'标准化包含',EXACT:'整答相等',REGEX:'正则匹配',RANGE:'数值范围'},rule.type)}</select>
        <select aria-label="约束" class="rrole">${options({MUST:'必须',BAN:'禁止',BONUS:'加分项'},rule.role)}</select>
        <input aria-label="内容或单位" placeholder="内容或单位" class="rvalue" value="${esc(rule.value)}">
        <span class="bounds" ${rule.type==='RANGE'?'':'hidden'}><input aria-label="最小值" type="number" placeholder="下界" value="${esc(rule.min)}"><input aria-label="最大值" type="number" placeholder="上界" value="${esc(rule.max)}"><input aria-label="限定语境" placeholder="同分句关键词" value="${esc(rule.anchor)}"></span>
        <button type="button" class="removeRule" aria-label="移除断言">×</button></div>`;
}
// 将结构化标注展示为可读的逐行键值对。
function criteriaEditor(c={}) {
    const pairs=x=>Object.entries(x||{}).map(([k,v])=>k+'='+v).join('\n');
    return `<details class="contract" ${c.rules?.length?'open':''}><summary>组合断言与数值范围</summary>
    <p>旧必含词与禁用词仍逐字判断。禁止项始终生效，每个加分项命中记 1 分，不抵消硬性失败。数值范围可限定同分句关键词，分开核对有效期和复审间隔等同单位数据。语义判定使用上方金标。</p>
    <div class="row"><select id="logic" aria-label="必须项组合"><option value="ALL">必须项全部满足 AND</option><option value="ANY" ${c.mode==='ANY'?'selected':''}>必须项任一满足 OR</option></select>${btn('addRule','＋ 添加断言')}</div>
    <div id="ruleRows">${(c.rules||[]).map(ruleRow).join('')}</div></details>
    <details class="contract" ${c.tool||c.documents||c.intent||c.outcome?'open':''}><summary>过程判据与业务终态</summary>
    <p>声明后缺少关键证据会阻断通过。工具使用完整名称，填 NONE 要求不调用。参数和槽位每行写一个 字段=值。</p>
    <div class="grid">${field('expectedTool','预期工具',c.tool)+field('outcome','预期终态或公开工具结果',c.outcome)+
    field('parameters','预期实参',pairs(c.parameters),2)+field('routeIntent','路由动作真值',c.intent)+
    field('slots','预期槽位 · {} 表示无槽位',c.slots&&Object.keys(c.slots).length===0?'{}':pairs(c.slots),2)+
    field('docLabels','相关文档 · 每行 文档编号=等级（1–4）',pairs(c.documents),2)+field('depth','检索深度 K · 默认 3',c.k)}</div></details>
    <details class="contract" ${c.limits?'open':''}><summary>回归准入阈值</summary><p>每行填写 指标编号=阈值。M01–M15 设下限，M16–M21 设上限，按整批汇总且本题必须有证据。百分比填 0–100。</p>${field('limits','适用指标与阈值',pairs(c.limits),2)}</details>`;
}
// 严格校验标注，避免粘贴错误被转换成零或被静默丢弃。
function readCriteria() {
    const pairs=(id,numeric=false)=>{
        if(!val(id))return undefined;
        if(id==='slots'&&val(id)==='{}')return {};
        const data=Object.create(null);
        for(const line of val(id).split(/\r?\n/)){
            const i=line.indexOf('='),name=line.slice(0,i).trim(),v=line.slice(i+1).trim();
            if(i<1||!name||!v||Object.hasOwn(data,name)||numeric&&!Number.isFinite(Number(v)))throw Error('请核对标注行 '+line);
            data[name]=numeric?Number(v):v;
        }
        return data;
    };
    const rules=Array.from($('ruleRows').children,row=>{
        const [kind,role,expr]=row.children,rule={type:kind.value,role:role.value,value:expr.value.trim()};
        if(!rule.value)throw Error('请填写断言内容或单位');
        if(rule.type==='RANGE'){
            const [a,b,anchor]=row.querySelectorAll('.bounds input');
            if(!a.value||!b.value)throw Error('请填写数值上下界');
            rule.min=Number(a.value);rule.max=Number(b.value);if(anchor.value.trim())rule.anchor=anchor.value.trim();
        }
        return rule;
    });
    const profile={tool:val('expectedTool')||undefined,outcome:val('outcome')||undefined,intent:val('routeIntent')||undefined,
        parameters:pairs('parameters'),slots:pairs('slots'),documents:pairs('docLabels',true),limits:pairs('limits',true)};
    if(val('depth')){
        profile.k=Number(val('depth'));
        if(!Number.isInteger(profile.k))throw Error('检索深度应为整数');
    }
    return rules.length||Object.values(profile).some(v=>v!==undefined)?{mode:val('logic'),rules,...profile}:undefined;
}
// 在运行确认和历史报告里展示同一份冻结配置，未声明知识版本需醒目标记。
function manifestPanel(p) {
    if(!p.environment?.agent)return '<p class="tip">环境未核验 · 仅供探索</p>';
    const m=JSON.parse(p.environment.agent);
    return `<details class="contract"><summary>运行快照 · ${esc(m.model)} · ${esc(m.knowledgeVersion==='UNPINNED'?'知识版本未锁定':m.knowledgeVersion)}</summary>
        ${table(['配置','冻结值'],Object.entries({...m,policy:p.environment.policy,judge:p.environment.judge,binding:p.environment.binding}).map(([k,v])=>tr(esc(k),esc(v)||'—')))}</details>`;
}
// 分层结论可在不展开原始 JSON 的情况下判读。
function assessmentPanel(t) {
    const r=t.result,a=r?.assessment;
    if(!a)return '';
    const facts=r.trace?.receipt?.facts;
    return `<div class="bar">${['text','answer','process','business'].map((k,i)=>['文本','回答','执行','终态'][i]+' '+tag(a[k])).join(' ')}</div>
    ${a.observations.bonus?'<p>附加分 '+a.observations.bonus.numerator+' / '+a.observations.bonus.denominator+'</p>':''}${a.reasons.map(s=>'<p class="tip">'+esc(s)+'</p>').join('')}
    ${r.checks.length?table(['断言','内容','结果','依据'],r.checks.map(v=>tr(esc(v.type)+' · '+esc(v.role),esc(v.word),tag(v.passed?'PASS':'FAIL'),esc(v.detail)))):''}
    ${facts?'<details><summary>实际调用与文档序列</summary>'+json(JSON.parse(facts))+'</details>':''}
    ${r.review?.claims?.length?table(['政策事实','引文','原文命中'],r.review.claims.map(x=>tr(esc(x.fact),esc(x.quote),x.supported?'支持':x.contradicted?'矛盾':'未知'))):''}`;
}
// 按冻结槽位分页下钻，未纳入项也保留原答及证据链接。
async function metricItems(k){
    const [id,cursor='0']=k.split('/');
    const r=await api('runs/'+arg+'/metrics/'+id+'/items?limit=20&cursor='+cursor);
    openDialog(id+' · '+r.metric.name,`<p>${esc(r.metric.state)} · 全部 ${r.total} 次</p>`+
        table(['问题','是否纳入','结果','单次观测','取证'],r.items.map(({trial:t,included})=>{
            const x=t.result?.assessment?.observations[id];
            return tr(question(t.item),included?'已纳入':'排除',tag(t.result?.verdict||t.status),x?esc(x.numerator+' / '+x.denominator):'详见轨迹',link('trial','查看证据',t.id));
        })),(Number(cursor)>0?btn('metric','上一页',id+'/'+(Number(cursor)-20)):'')+(r.next>=0?btn('metric','下一页',id+'/'+r.next):''));
}
// 只处理动态断言行，移除操作不触发表单提交。
document.addEventListener('click',e=>{if(e.target.matches('.removeRule'))e.target.closest('.criterion').remove()});
// 切换到范围时才显示上下界，避免误填。
document.addEventListener('change',e=>{if(e.target.matches('.rtype'))e.target.closest('.criterion').querySelector('.bounds').hidden=e.target.value!=='RANGE'});

