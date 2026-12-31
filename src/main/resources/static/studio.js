'use strict';
// 页面只保存选择和表单草稿。审核、版本、运行和建议均以服务端数据为准。
// 集中读取表单和生成操作编号，重复提交时沿用已生成的编号。
const $=id=>document.getElementById(id), val=id=>$(id).value.trim(), uuid=()=>crypto.randomUUID();
// 转义用户输入与服务端文本，避免将内容解释为 HTML。
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const word={CANCELLING:'正在取消',DISABLED:'已停用',ENABLED:'已启用',NA:'未要求',DRAFT:'草稿',PENDING:'待审核',REJECTED:'已退回',APPROVED:'已审核',EXPIRED:'已失效',PASS:'通过',FAIL:'失败',UNKNOWN:'暂时无法判断',ERROR:'执行异常',DONE:'已完成',CANCELLED:'已取消',RUNNING:'运行中',QUEUED:'排队中',...collectionNames,EXPLORATION:'探索评测'};
// 统一展示审核状态和执行结论。
const tag=v=>`<span class="tag ${['APPROVED','PASS','DONE'].includes(v)?'ok':['FAIL','ERROR','EXPIRED','REJECTED'].includes(v)?'bad':''}">${esc(word[v]||v)}</span>`;
// 用数据属性保存动作及目标，交给页面统一处理。
const btn=(a,label,arg='',cls='')=>`<button class="${cls}" data-act="${a}" data-id="${esc(arg)}">${esc(label)}</button>`;
// 主按钮与文字链接共用相同的操作协议。
const primary=(a,l,k)=>btn(a,l,k,'primary'),link=(a,l,k)=>btn(a,l,k,'link');
// 组合当前视图的标题、范围说明和可用操作。
const heading=(name,note,buttons='')=>`<div class="heading"><div><h1>${esc(name)}</h1><p>${esc(note)}</p></div><div class="bar">${buttons}</div></div>`;
// 表头按文本转义，表格无记录时展示空状态说明。
const table=(cols,rows,empty='暂无记录')=>`<div class="tbl"><table class="responsive-data"><thead><tr>${cols.map(c=>`<th>${c}</th>`).join('')}</tr></thead><tbody>${rows.join('')||`<tr><td class="none" colspan="${cols.length}">${empty}</td></tr>`}</tbody></table></div>`;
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
const question=i=>`<b>${esc(i.spec.question)}</b><small>${esc(i.spec.context?.external||'')} 第 ${i.revision} 版　${esc(i.spec.context?.intent)}</small>`;

// 从标准答案页进入时保留目标草稿，提交时带上代次，避免把数据静默写入其他集合。
function destinations(id){
    return `<label>同时加入题集<select id="dest"><option value="">仅保存到用例库</option>${state.groups.map(g=>`<option value="${g.id}" ${g.id===id?'selected':''}>${word[g.draft.kind]} · ${collectionTitle(g)}</option>`).join('')}</select></label>`;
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
    return next&&canReview()?btn('replace','批准换版',key(c.item)+'/'+key(next)):'';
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
    return `<small>${chunks} 个执行分段 · 关键词检查 ${text} 题 · 语义判据 ${semantic} 题。M14 最多 ${semantic} 题，M19 最多 ${items.length*repeats} 次。用量以授权诊断为准，业务终态需独立回执。</small>`;
}
// 搜索只隐藏行，计数需包含筛选范围外已经勾选的题目。
function selectionCount(){
    if(!$('amount'))return;
    const hidden=document.querySelectorAll('main tr[hidden] [name=bank]:checked').length;
    $('bankActions').classList.toggle('has-selection',selected.size>0);
    $('amount').textContent='已选 '+selected.size+' 题'+(hidden?'（含隐藏 '+hidden+' 题）':'');
}

// 根据当前角色和修订状态生成操作入口，权限由服务端再次核验。
const actions=c=>{
    const k=key(c.item);
    return `<div class="bar">${link('view','详情',k)+replacementOptions(c)}${canWrite?link('edit','修订',k)+link('biz-copy','复制',k)+(c.state==='DRAFT'?link('SUBMIT','送审',k):'')+(!['DISABLED','EXPIRED'].includes(c.state)?link('single','运行',k):''):!canReview()?'':c.state==='PENDING'?btn('APPROVE','审核',k):c.state==='APPROVED'?link('EXPIRE','失效',k):''}</div>`;
};
// 题库展示最新修订，审核视图保留历史记录并优先列出待审项。
function bank(review=false){
    const rows=review?state.cases.filter(c=>c.state!=='DRAFT').sort((a,b)=>Number(b.state==='PENDING')-Number(a.state==='PENDING')):latest;
    const tools=canWrite&&!review?btn('biz-categories','管理分类')+btn('go','导入 JSON','import')+primary('edit','＋ 新增用例'):btn('refresh','刷新');
    return heading(review?'标准答案审核':'用例库',review?'待审核的题排在最前。点详情查看业务依据。':'点问题看详情。勾选后可批量操作。',tools)+
        (review?nextAction('审核通过后，把有效修订加入金标集或回归测试集。',btn('go','金标集','GOLD')+btn('go','回归测试集','REGRESSION')):
        nextAction(canWrite?'填好业务依据和判分条件，保存并送审，再由另一位审核员核准。':'对照题目和判据后，前往标准答案审核查看进度。',btn('go','标准答案审核','review')))+
        (!rows.length?`<section class="zero"><h2>${review?'暂无送审记录':'还没有用例'}</h2><p>${review?'编辑人从用例库送审后，在这里独立复核。':'可以先写一道问题，或从 JSON / JSONL 文件导入。'}</p><div class="bar">${review?btn('go','前往用例库','bank'):tools}</div></section>`:
        `<section class="bank-page"><div class="row"><h2>${review?'待审核 '+rows.filter(c=>c.state==='PENDING').length+' / 共 '+rows.length:'当前修订 · '+rows.length}</h2>${review&&rows.some(c=>c.state==='PENDING')?btn('pending-only','只看待审核'):''}<input class="search" id="search" placeholder="查找问题、答案或编号"></div>`+bizFilters(rows)+'<p id="bankEmpty" hidden>没有匹配的用例，请调整搜索条件。</p>'+
        table([...(review?[]:['选择']),'客户问题','预期结果与判分方式','状态','操作'],rows.map(c=>{
            const i=c.item,s=i.spec;
            return tr(...(review?[]:[tick('bank',key(i),selected.has(key(i)))]),`<div data-revision="${key(i)}">${link('view',s.question,key(i))}<small>第 ${i.revision} 版</small>${bizLabel(i)}</div>`,expectation(s)+'<small>'+esc(scoreMethods(s))+'</small>',tag(c.state)+`<small>${esc(c.opinion)}</small>`,actions(c));
        }))+(review?'':`<div class="bar stick" id="bankActions"><b id="amount">已选 ${selected.size} 题</b>${btn('all','选择可见')+btn('none','清空')+(canWrite?btn('export','导出所选 JSON'):'')}${canWrite?btn('group','新建题集')+btn('biz-batch','加入已有题集','ADD')+btn('biz-batch','批量送审','SUBMIT')+btn('biz-batch','停用','DISABLE')+btn('biz-batch','启用','ENABLE')+primary('selected','运行所选')+btn('whole','运行全库'):''}</div>`)+`</section>`);
}
// 与 CaseSpec.executable 和 Criteria.executable 对齐。阈值与加分项不能独立判断通过或失败。
function hasScoringRule(spec){
    const c=spec.criteria;
    const a=spec.aics;
    return !!(a?.expectedInputGuard||a?.expectedOutputGuard||a?.expectedAnswerTypes?.length||
        Array.isArray(a?.expectedRouteActions)||spec.must?.length||spec.forbid?.length||spec.gold||c?.rules?.some(r=>r.role!=='BONUS')||
        c?.tool||c?.calls?.length||c?.documents||c?.outcome||c?.slots||c?.intent);
}
// 送审时展示同一报价例子，区分给审核员看的说明与系统实际检查的条件。
const basisHelp='<small id="basisHelp">让审核员知道为什么这样判。可写业务规定、文档出处或计算方法，例如“安装总价等于主件费加配件费，238 + 46 = 284 元”。</small>';
const ruleHelp='<div class="tip"><b>系统怎么判断对错？</b> 送审至少设一项检查。例如预期回答含 284，就在「必含词」填 284。也可以只设禁用词、AI 必须行为、必须或禁止规则、工具调用等。仅设加分项或回归阈值不够。</div>';
// 提交前指出所有缺项。编辑器能就地改规则，已保存的修订需先另存新版再送审。
function checkSubmission(items,basisId,editable=false){
    const missing=items.filter(i=>!hasScoringRule(i.spec)),errors=[];
    if(!val(basisId))errors.push('请填写业务依据，说明预期答案的来源或计算方法。');
    if(missing.length)errors.push(editable?'请设置至少一项判分规则，例如在「必含词」中填 284。':
        '有 '+missing.length+' 道题缺少判分规则，请在用例库点「修订」补充后再送审。首题为“'+missing[0].spec.question.slice(0,36)+'”。');
    if(errors.length){
        const input=$(editable&&val(basisId)?'must':basisId);
        // 长表单把提示放在待补字段上方，键盘焦点和解释保持在同一屏。
        const block=input.closest('.grid')||input.closest('label');
        block.before($('alert'));
        input.focus({preventScroll:true});
        throw Error(errors.join(' '));
    }
}
// 将操作绑定到选定修订，展示业务依据和同题历史。
async function standard(k,act){
    const c=byKey(k),i=c.item;
    const history=state.cases.filter(t=>t.item.caseId===i.caseId);
    openDialog(act==='SUBMIT'?'送审标准答案':act==='view'?'用例详情':'独立审核',question(i)+tag(c.state)+specOverview(i)+
        `<p>送审依据　${esc(c.basis||i.spec.context?.basis||'未填写')}</p><p>审核意见　${esc(c.opinion||'暂无')}</p>`+await bizImpact(i)+'<details><summary>技术详情 · 原始数据</summary>'+json(i.spec)+'</details>'+
        state.changes.filter(x=>x.oldRef.caseId===i.caseId).map(x=>`<p>r${x.oldRef.revision} → r${x.newRef.revision}　换版依据　${esc(x.reason)}</p>`).join('')+
        (act==='view'?`历史修订　${history.map(x=>link('view','r'+x.item.revision,key(x.item))).join(' ')}`:field('reason',act==='SUBMIT'?'业务依据（必填）':'审核意见（必填）',act==='SUBMIT'?i.spec.context?.basis:'',2)+(act==='SUBMIT'?basisHelp:'')),
        act==='view'?btn('close','返回'):(act==='APPROVE'?btn('decide','退回','REJECT/'+k):'')+primary('decide',{SUBMIT:'确认送审',APPROVE:'审核通过',EXPIRE:'确认失效'}[act],act+'/'+k));
}
// 新建和另存修订共用表单，可预选要同步加入的草稿。
function editor(k,dest='',copy=false){
    const s=byKey(k)?.item.spec||{},c=s.context||{},g=s.gold||{};
    if(copy)k='';
    openDialog(k?'另存修订':'新增用例',(k&&collectionNames[route]?'<p class="tip">保存后会生成新修订。回到题集点「切换修订」选择新版，旧版仍保留。</p>':'')+bizFields(s.profile)+field('q','用户问题（必填）',s.question,3)+ruleHelp+
        `<div class="grid">${field('must','必含词 · 每行一项',s.must?.join('\n'),2)+field('forbid','禁用词 · 每行一项',s.forbid?.join('\n'),2)}</div>`+
        field('basis','业务依据 · 送审必填',c.basis,2)+basisHelp+(k?'':destinations(dest))+`<details ${s.gold?'open':''}><summary>标准答案与评分要求 · 需配置AI 评分</summary>`+
        field('category','业务类别',g.category)+field('need','必须行为 · 每行一项',g.required?.join('\n'),2)+field('ban','禁止行为 · 每行一项',g.prohibited?.join('\n'),2)+field('weights','必须行为权重 · 按顺序填正整数，逗号分隔，可留空',g.weights?.join(','))+
        `<label class="check"><input id="evidence" type="checkbox" ${g.requireEvidence?'checked':''}>回答必须有知识依据</label></details>
        ${criteriaEditor(s.criteria)}<details ${s.aics?'open':''}><summary>客服平台 · 单轮断言</summary>
        <p>仅 AICS-EVAL/1 使用。空白项不校验。普通文本题默认接受 NORMAL 和 CLARIFY。</p>
        <div class="grid">${field('aicsInput','输入守卫 · PASS / SANITIZE / BLOCK',s.aics?.expectedInputGuard)}
        ${field('aicsOutput','输出守卫 · 可填 NOT_RUN',s.aics?.expectedOutputGuard)}
        ${field('aicsTypes','允许的回答类别 · 逗号分隔',s.aics?.expectedAnswerTypes?.join(','))}
        ${field('aicsActions','动作 · 例如 ASK，无动作填 []',s.aics?.expectedRouteActions?.join(',') || (s.aics?.expectedRouteActions ? '[]' : ''))}</div></details><details><summary>来源与标注 · 不发送给 Agent</summary><div class="grid">${['external','initial','intent','tags','risk'].map((x,n)=>field(x,['外部编号','初态描述','期望意图','标签（同实体可填 entity=编号，逗号分隔）','风险'][n],c[x])).join('')}</div></details>`,
        btn('save','保存草稿',k)+btn('saveRun','保存并试跑',k)+primary('send','保存并送审',k));
}
// 组装关键词检查和可选标准答案，保存成功后按用户意图送审或运行前检查。
async function save(k,action){
    // 保留逐行顺序，让每项要求与对应权重位置一致。
    const list=id=>val(id).split(/\r?\n/).map(t=>t.trim()).filter(Boolean);
    const context=Object.fromEntries(['external','initial','intent','tags','basis','risk'].map(n=>[n,val(n)]));
    const spec={question:val('q'),must:list('must'),forbid:list('forbid'),context,profile:bizProfile(),criteria:readCriteria()};
    if(!spec.question)throw Error('请填写用户问题');
    // 只在显式配置客服断言的修订上保存扩展，避免改变历史计划摘要。
    if (['aicsInput','aicsOutput','aicsTypes','aicsActions'].some(id=>val(id))) {
        const values=id=>val(id)?val(id).toUpperCase().split(/[,，\s]+/).filter(Boolean):undefined;
        spec.aics={expectedInputGuard:val('aicsInput').toUpperCase()||undefined,
            expectedOutputGuard:val('aicsOutput').toUpperCase()||undefined,
            expectedAnswerTypes:values('aicsTypes'),expectedRouteActions:val('aicsActions')==='[]'?[]:values('aicsActions')};
    }
    // evidence 控件只设置标准答案是否要求依据，知识正文由客服端执行时提供。
    if(val('weights')||val('category')||val('need')||val('ban')||$('evidence').checked){
        if(!val('need'))throw Error('使用 AI 评分时，请在「标准答案与评分要求」填写至少一项「必须行为」，例如明确告知合计金额为 284 元。');
        spec.gold={category:val('category')||'GENERAL',required:list('need'),prohibited:list('ban'),requireEvidence:$('evidence').checked};
        if(val('weights')){
            const weights=val('weights').split(/[,，\s]+/).map(Number);
            if(weights.length!==spec.gold.required.length||weights.some(w=>!Number.isInteger(w)||w<1||w>10000))throw Error('每个必须行为应有一个 1–10000 的整数权重');
            spec.gold.weights=weights;
        }
    }
    if(action==='send')checkSubmission([{spec}],'basis',true);
    const target=destination(),item={...(k?ref(byKey(k).item):{caseId:null,revision:0}),spec};
    const i=target?await wf('/entries',{item,target}):await api('cases',item);
    $('modal').close();
    // 保存和送审是两次独立请求，送审失败时需提示草稿已经保存。
    if(action==='send'){
        try{await wf('/reviews',{ref:ref(i),action:'SUBMIT',remark:context.basis})}
        catch(e){await render();throw Error('已存为草稿，送审失败。'+e.message)}
        notify('已送审，请由审核员独立审核');return go('review');
    }
    await render();if(action==='saveRun')return plan([i]);
    notify(target?'已加入指定草稿，审核通过后可保存固定版本':'修订已保存');
}


// 文件只在当前页读取。服务端运行前检查返回摘要，确认前若文本改变，旧摘要立即失效。
const template={schemaVersion:'2.2',cases:[{external:'policy-001',q:'保修期多久？',tokens:'一年',avoid:'终身',basis:'售后政策第 7 条',intent:'保修咨询',tags:'售后',risk:'低',initial:'',need:'',ban:'',category:'',evidence:'false'}]};
// 导出可重新导入的版本化模板，数组保留含逗号和换行的判据。
function exportCases(items){
    if(!items.length)throw Error('先选择用例');
    download('cases',{schemaVersion:'2.2',cases:items.map(({spec:s})=>({...s.context,q:s.question,profile:s.profile,tokens:s.must,avoid:s.forbid,aics:s.aics,criteria:s.criteria,weights:s.gold?.weights,need:s.gold?.required||[],ban:s.gold?.prohibited||[],category:s.gold?.category||'',evidence:String(!!s.gold?.requireEvidence)}))});
}
// 展示导入格式、原文和目标集合，完成检查前不写入题库。
function imports(){
    return heading('数据导入','最多 500 行、1 MB。通过检查后只写入新增行。',btn('template','下载 JSON 模板'))+
    `<section><h2>1　选择导入位置</h2>${destinations(arg)}<h2>2　上传文件或粘贴内容</h2><label>本地文件<input type="file" id="file" accept=".json,.jsonl"></label><label>导入格式<select id="format"><option value="AUTO">自动识别完整 JSON 或 JSONL</option><option value="JSON">JSON · 严格解析整个文件</option><option value="JSONL">JSONL · 每行一题</option></select></label>${field('raw','粘贴 JSON / JSONL · q 为必填问题，其他字段见模板','',8)}
    <h2>3　检查重复项和错误，确认后才会写入</h2><div class="bar">${primary('preview','检查导入数据')+btn('example','填入示例')}</div><div id="preview"></div></section>`;
}
// 从最新修订恢复勾选内容，排除已经过时的选择。
const selectedItems=()=>latest.filter(c=>selected.has(key(c.item))).map(c=>c.item);
// 使用快照编号作为选项值，标题只用于展示。
const versionsOptions=list=>list.map(v=>`<option value="${v.id}">${word[v.kind]} · ${esc(v.title)} · ${v.items.length} 题${list.some(x=>x!==v&&x.title===v.title&&x.kind===v.kind)?' · '+short(v.id):''}</option>`).join('');
// 从已有草稿或项目保护清单恢复成员及其具体修订。
function group(k){
    const project=k==='PROJECT';
    if(project)k='REGRESSION';
    const g=state.groups.find(x=>x.id===k),d=g?.draft,chosen=new Set(project?state.protection.map(key):d?d.members.map(key):k?[]:selected);
    const all=[...(d?.members||[]).map(m=>byKey(key(m))),...state.cases.filter(c=>!d?.members.some(m=>key(m)===key(c.item)))];
    openDialog(d?'从用例库选择':'新建题集',d?`<h3>${esc(d.title)} · ${word[d.kind]}</h3>`:field('title','题集名称')+
        `<label>题集类型<select id="kind">${Object.keys(collectionNames).map(t=>`<option value="${t}" ${k===t?'selected':''}>${word[t]}</option>`).join('')}</select></label>`,
        primary('draft','保存草稿',g?.id));
    $('alert').insertAdjacentHTML('beforebegin',`<div><input type="search" data-filter-table placeholder="查找问题或预期结果"><small>同题只选一个修订。${word.GOLD}和${word.REGRESSION}需全部审核通过后再保存固定版本。</small>`+table(['选择','问题','预期结果','审核状态'],all.map(c=>tr(tick('member',key(c.item),chosen.has(key(c.item))),question(c.item),expectation(c.item.spec),tag(c.state))),'请先在用例库新增题目')+'</div>');
}
// 提供固定版本的全量执行和子集选测入口。
function runPage(c){
    return heading('批量评测','先选由谁回答，再选题集。确认题数和预计问答次数后才会执行。',(unsupportedForCustomer('duels')?'':btn('go','版本对比','duels'))+btn('go','用例库','bank'))+
        `<section><h2>1　选择被测 Agent</h2>${dvPicker(c,"runVersion")}<small><a href="#targets">查看或管理版本 →</a></small><h2>2　选择要测的题</h2><label>固定版本<select id="scope"><option value="">请选择题集和版本</option>${versionsOptions(versions)}</select></label>
        <small><a href="#DATA">去评测集保存版本 →</a></small>
        <div id="scopePreview"></div><small>下一步 · 点「运行全量」核对本版题目和费用。确认提交后自动打开报告。</small><div class="bar">${primary('full','运行全量')+btn('version','选择部分用例')}</div>
        <details><summary>其他范围 · 探索评测</summary>${btn('whole','运行全库（探索）')}</details></section>`+historyPage(false);
}
// 按批次编号打开报告，区分同一题集的多次执行。
function historyPage(title=true){
    return (title?heading('评测报告','打开批次查看逐次证据、版本差异与复测记录。',btn('refresh','刷新')):'')+
        `<section><div class="row"><h2>最近 5 个批次</h2><a href="#records">全部运行记录 →</a></div>`+table(['批次','首题','构建','单次执行','状态','报告'],records.slice(0,5).map(r=>tr(`${short(r.id)}<small>${esc(new Date(r.created).toLocaleString())}</small>`,esc(r.question),short(r.build),r.total,tag(r.status),link('report','查看报告',r.id))),'暂无批次')+'</section>';
}
// 运行前检查通过才允许提交。重跑继承原清单，失败复测必须带齐每个原始执行。
async function plan(items,snapshotId=null,repeats=1,parentId=null,sourceTrials=[],sourceVersion=null,selection=null,versionId=null){
    if(!items.length)throw Error('请先选择用例');
    // 复现固定到原固定版本。普通批次延续既有选版，不能静默退回默认部署。
    if(parentId&&report?.detail.run.id===parentId){
        const original=report.detail.run.plan;
        versionId=original.comparison?.versionId||original.request.versionId||null;
    }else if(!parentId&&!versionId)versionId=$('runVersion')?.value||null;
    const request={items,snapshotId,repeats,parentId,sourceTrials,sourceVersion,selection,versionId};
    const {plan:p,planDigest,total}=await api('runs/plan',request);
    // 保存确认页对应的摘要和操作编号，提交时复用同一份计划。
    pending={body:{request,planDigest},id:uuid()};
    const scope=versions.find(v=>v.id===snapshotId),source=versions.find(v=>v.id===sourceVersion);
    const regression=regressionLabels[selection];
    openDialog('确认运行',`<h3>${regression?regression+(scope?' · '+esc(scope.title)+' · '+short(scope.id):''):esc(scope?.title||(source?'选测 · '+source.title:selection==='APPROVED'?'全部有效已审 · 每题取最新批准版':selection==='BANK'?'全库探索':sourceTrials.length?'失败复测':'探索评测 · 不作准入依据'))}</h3>
        <p>下一步 · 核对以下明细，确认运行将实际调用 Agent 并打开报告。${regression&&selection!=='FULL_REGRESSION'?'本次分类回归仅供分析。':''}</p>
        <p>${versionId?'固定版本 '+esc(versionId)+' · ':''}构建 ${esc(p.build)} · 端口 ${p.agentPort} · ${esc(p.grader)}</p><div class="tip">${items.length} 项 × ${repeats} 次　预计问答 ${total} 次，裁判最多 ${items.filter(i=>i.spec.gold).length*repeats} 次，实际费用未知</div>${manifestPanel(p)}${windowInfo(items,repeats)}${scope?.kind==='REGRESSION'&&coverage(items).length?'<p role="alert">未覆盖项目全部保护项，结果仅供分析。</p>':''}`+
        (parentId?'':`<label>每题重复次数<select id="times">${[1,2,3,4,5].map(n=>`<option ${n===repeats?'selected':''}>${n}</option>`).join('')}</select></label>`)+
        table(['问题','预期结果','审核'],items.map(i=>tr(question(i),expectation(i.spec),tag(byKey(key(i))?.state||'临时')))),primary('submit','确认运行 '+total+' 次'));
}


// 逐项标明分母和缺报，避免将少量标准答案上的分数理解为整批表现。
function receiptPanel(r){
    const total=r.detail.trials.length, m=id=>r.indicators.find(x=>x.id===id);
    // 区分未调用、用量缺报和完整核算。
    const usage=x=>x.expected===0?'未调用':(x.tokens==null?'用量不全':x.tokens+' Token')+' · '+x.received+'/'+x.expected;
    return '<div class="evidenceGrid">'+[
        ['隔离回执',(r.evidence.sources.ISOLATED||0)+' / '+total],
        ['M14 回答完整性',m('M14').value==null?'暂时无法判断':m('M14').value.toFixed(1)+'% · 纳入 '+m('M14').included.length+'/'+total],
        ['M19 含排队 P95',m('M19').value==null?'暂时无法判断':m('M19').value+' ms'],
        ['M20 Agent 用量',m('M20').value==null?'暂时无法判断':m('M20').value+' Token'],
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
    let empty=0,unexpected=0,parameters=0,correct=0;
    // 统计真值、预测、正确次数，避免把同名标签当作对象属性。
    function bucket(label){
        if(!classes.has(label))classes.set(label,{actual:0,predicted:0,hits:0});
        return classes.get(label);
    }
    // 无分母显示暂时无法判断，避免把无样本展示成全部正确。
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
    return out;

}
// 同时展示原判和重判记录，按服务端返回的资格开放报告复核。
function reportPage(r,attempts=[],tickets=[]){
    const {run,trials}=r.detail,p=run.plan,req=p.request,done=['DONE','CANCELLED'].includes(run.status);
    const failures=trials.filter(t=>['ERROR','FAIL'].includes(t.result?.verdict));
    const choices=p.comparison?[]:records.filter(x=>x.id!==run.id);
    const head=heading('评测报告 · '+run.id.slice(0,8),`${regressionLabels[req.selection]|| (req.selection==='APPROVED'?'全部有效已审':req.sourceVersion?'版本选测 '+req.sourceVersion.slice(0,8):word[r.scope])} · ${p.build.slice(0,14)} · 端口 ${p.agentPort} ${req.versionId?'· 固定版本 '+short(req.versionId):''} · ${p.grader} · ${new Date(run.created).toLocaleString()}`,
        (canWrite?btn('evidence','导出报告'):'')+(p.comparison?primary('go',(p.comparison.side==='BASELINE'?'基线':'候选')+' · 查看双版本对比','duels/'+p.comparison.id)+(canWrite&&run.status==='DONE'&&failures.length?btn('retry','按原版复现失败 '+failures.length+' 项'):''):canWrite?(run.status==='DONE'?btn('repeat','整批重跑')+(failures.length?primary('retry','复测失败 '+failures.length+' 项'):''):done?'':btn('stop','取消后续执行')):''));
    const queue=r.queue, reason={PAUSED:'目标暂停',WAITING_TARGET:'等待健康实例',VERSION_DRIFT:'等待匹配的版本或裁判',DAILY_BUDGET:'等待每日额度恢复'};
    const status=queue ? '<section><b>客服交付</b> · 收到终帧 '+esc(queue.delivered)+' 次 · 未收到终帧 '+esc(queue.missing)+' 次'+
        (queue.reason?' · '+esc(reason[queue.reason]||queue.reason)+(queue.remaining==null?'':' · '+(queue.reason==='DAILY_BUDGET'?'重置':'等待上限')+'剩余 '+esc(queue.remaining)+' 秒'):'')+'</section>':'';
    return head+status+reportNext(r,tickets)+reportSummary(r)+`<section><div class="row"><h2>执行详情与判定依据</h2>${link('go','查看问题单 →','issues')}</div>
        <p>已执行 ${trials.filter(t=>t.status==='DONE').length} · 在途 ${trials.filter(t=>t.status==='RUNNING').length} · 等待 ${trials.filter(t=>t.status==='QUEUED').length} · 已取消 ${trials.filter(t=>t.status==='CANCELLED').length}</p>
        ${attempts.length?'<details><summary>执行与重判记录 · '+attempts.length+'</summary>'+attemptTable(attempts)+'</details>':''}
        ${manifestPanel(p)}${receiptPanel(r)}
        <div class="tip">${r.evidence.sources.SIMULATION?'模拟模型 · 仅验证流程。':''}${r.evidence.sources.REPLAY?'含回放记录。':''}单轮问答 · 仅限离线复核，不能发布或关单。<br><small>缺少 ${esc(r.evidence.unavailable.join('、'))}</small></div>
        ${!queue&&r.scope==='REGRESSION'&&coverage(req.items).length?`<details open><summary>缺少 ${coverage(req.items).length} 项项目保护</summary>${coverage(req.items).map(question).join('')}</details>`:''}
        ${r.timing.some(t=>t.part>1)?`<details open><summary>分段执行明细</summary>${table(['段','单次执行','通过','失败','异常 / 暂时无法判断'],Object.entries(r.timing.reduce((m,t,n)=>{(m[t.part]??=[]).push(trials[n].result?.verdict);return m},{})).map(([part,v])=>tr(part,v.length,v.filter(x=>x==='PASS').length,v.filter(x=>x==='FAIL').length,v.filter(x=>['ERROR','UNKNOWN'].includes(x)).length)))}</details>`:''}
        ${r.judgments.length?`<details open><summary>原答重判记录 · 仅供分析，不改原结论</summary>${r.judgments.map(j=>'<p>'+link('trial',j.trialId.slice(0,8),j.trialId)+'　#'+j.seq+' '+tag(j.result.verdict)+' '+esc(j.result.reason)+'</p>').join('')}</details>`:''}
         ${r.opinion?'<p>复核人 '+esc(r.opinion.actor)+' · '+esc(new Date(r.opinion.created).toLocaleString())+'　'+esc(r.opinion.reason)+'</p>':''}
        ${!queue&&r.scope==='REGRESSION'&&!r.reviewable&&state.candidate&&state.candidate!==run.id?link('report','查看最新项目全量',state.candidate):''}
        ${canReview()&&r.reviewable?primary('auditReport','独立复核报告'):''}
        <details><summary>指标分母与排除项</summary>`+table(['指标','结果','分子 / 分母','排除单次执行'],r.metrics.map(m=>tr(esc(m.name),m.denominator?(100*m.numerator/m.denominator).toFixed(1)+'%':'无可判样本',m.numerator+' / '+m.denominator,m.excluded.map(id=>link('trial',id.slice(0,8),id)).join(' '))))+
        `</details><details><summary>Agent 指标 · 8 维 21 项（${r.indicators.filter(m=>m.value!=null).length} 项有数据）</summary>`+
        decisionBreakdown(trials)+table(['编号 / 口径','指标','结果','适用性与取证'],r.indicators.map(m=>tr(m.id+' · '+m.version,esc(m.name),m.value==null?'—':m.value.toFixed(2)+' '+m.unit,esc(m.state)+' · 纳入 '+m.included.length+' / '+trials.length+' '+link('metric','查看执行明细',m.id))))+
        `</details></section><section id="trialDetails"><div class="row"><h2>执行明细<span id="trialCount"></span></h2>${link("result-filter","清除筛选")}<input id="search" class="search" placeholder="筛选问题、回答或结论"></div>`+
        table(['序号','问题','实际回答','结论','操作'],trials.map((t,n)=>tr(`<span data-verdict="${esc(t.result?.verdict||t.status)}">${n+1}</span><small>第 ${r.slots[n].ordinal} 次</small>`,question(t.item),
            `<div class="answer">${esc(t.result?.answer||'—')}</div>`,tag(t.result?.verdict||t.status)+`<small>${(t.result?.assessment?t.result.assessment.text==='FAIL':t.result?.checks?.some(x=>!x.passed))?'关键词检查未满足 · ':''}${t.result?.review?.faith==='NO_EVIDENCE'?'无知识证据 · ':''}${esc(t.result?.reason)}</small>`,
            `<div class="bar">${link('trial','判定依据与执行详情',t.id)}
            ${canWrite&&run.status==='DONE'&&['FAIL','ERROR'].includes(t.result?.verdict)?btn('retryOne',p.comparison?'原版本单项复测':'单项复测',t.id):''}
            ${canWrite&&t.result?.trace&&(t.result?.checks.length||t.result?.review||attempts.some(a=>a.trial_id===t.id&&a.kind==='RUN'&&['JUDGE_LIMIT','JUDGE_UNKNOWN','SCORING'].includes(a.problem)))?btn('regrade','重判原答',t.id):''}${t.result?.verdict==='FAIL'&&canWrite?btn('issue','登记或查看问题',t.id):''}</div>`)))+
        `</section>`+(done&&choices.length?`<section><h2>批次对比</h2><label>选择基线<select id="baseline">${choices.map(x=>`<option value="${x.id}" ${x.id===req.parentId?'selected':''}>${short(x.id)} · ${esc(x.build)} · ${x.total} 次 · ${esc(x.question.slice(0,32))}</option>`).join('')}</select></label>
        ${field('baselineId','或粘贴其他历史报告的完整批次编号')+btn('compare','逐次比较')}<div id="pairs"></div></section>`:'');
}
// 依据修复、纠错或全量回归阶段收集不同的确认信息。
async function advance(mode,id){
    const picker=mode==='verify'?dvPicker(await dvCurrentCatalog(),'fixVersion'):'';
    const issue=issues.find(i=>i.id===id),base=versions.filter(v=>v.kind==='REGRESSION'),full=mode==='regress';
    openDialog(full?'合并保护范围并运行':mode==='correct'?'确认判据纠错 · 不计为产品修复':'验证修复',`<p>确认后将发起真实调用并打开报告。请先核对以下 ${issue.items.length} 个必测修订。默认构建 ${esc(target.build)}。</p>`+picker+
        (full?'<p>提交后将把下列必测题纳入项目长期保护范围，后续全量回归都要运行。沿用上次验证的版本和环境，配置变化会阻止提交。</p>':'')+
        (full?`<p>修复标识 ${esc(issue.steps[0].fix)}</p>`+(base.length?`<label>回归基线<select id="base"><option value="project">当前项目全部保护项 · ${state.protection.length} 题</option>${versionsOptions(base.filter(v=>!coverage([...v.items,...issue.items]).length))}</select></label>`:'<p>首次建立回归基线，自动包含全部必测题。</p>'):
        field('fix',mode==='correct'?'纠错原因与依据（必须核对前后判据）':'修复标识 · 请先将修复部署到被测 Agent',mode==='verify'?issue.history.find(x=>x.action==='READY')?.fix_version:''))+`<div id="range"></div>`,primary('advance',full?`保存${word.REGRESSION}版本并运行全量`:mode==='correct'?'确认并运行纠错验证':'运行修复复验',mode+'/'+id));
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
// 旧协议保留全部入口。客服版在导航、搜索和直接书签处使用同一组限制。
function unsupportedForCustomer(id){
    return target?.protocol==='AICS-EVAL/1' && ['test','quality','human','experiment','baseline','business','duels','verification','release'].includes(id);
}
async function render(){
    clearTimeout(poll);const turn=++epoch;
    const [page,id]=location.hash.slice(1).split('/');
    // 切换批次时立刻移除上一个报告的动作，防止慢请求期间误操作旧报告。
    if((page==='report' && report?.detail.run.id!==id)||(page==='duels'&&id!==arg))$('page').innerHTML='<p role="status">正在加载新批次…</p>';
    const [data,t,runs]=await Promise.all([wf(),api('target'),api('runs')]);
    if(turn!==epoch)return;
    state=data;target=t;records=runs;canWrite=['admin','evaluator'].includes(data.member.role);
    // 从题集进入批量评测时携带快照编号，保留 #run/批次号 旧书签的单批复盘语义。
    route=page==='run-set'?'run':page||'home';arg=page==='run-set'?undefined:id;
    if(unsupportedForCustomer(route))route='home';
    if(route==='management'&&state.member.role!=='admin')route='home';
    if(!canWrite&&['import','run','test','records'].includes(route))route=canReview()?'review':'history';
    const maxRevision=new Map();
    for(const {item} of data.cases)maxRevision.set(item.caseId,Math.max(item.revision,maxRevision.get(item.caseId)||0));
    latest=data.cases.filter(c=>maxRevision.get(c.item.caseId)===c.item.revision);
    selected=new Set([...selected].filter(k=>latest.some(c=>key(c.item)===k)));
    versions=state.groups.flatMap(g=>g.versions.map(v=>({...v.snapshot,kind:g.draft.kind})));
    drawShell();
    const quick=['test','quality','experiment','baseline'].includes(route)||(route==='run'&&arg);
    $('page').hidden=!!quick;$('quick').hidden=!quick;
    if(quick){
        const mod=await import('./workbench.js');
        if(turn!==epoch)return;
        quickModule=mod;
        return mod.activate(canWrite,state.member.role);
    }
    let html;
    if(['history','records','trends'].includes(route)){
        html=await batchPage();
        if(turn!==epoch)return;
    }else if(route==='management'){
        const [settings,execution]=await Promise.all([api('management/settings'),api('execution')]);
        if(turn!==epoch)return;
        html=managementPage(settings,execution);
    }else if(consolePages.has(route)){
        html=await consolePage(route,id);
        if(turn!==epoch)return;
    }else if(route==='targets'||route==='duels'){
        const view=await duelView(route,id);
        if(turn!==epoch)return;
        html=view.html;
        if(view.running&&!$('modal').open)poll=setTimeout(refresh,2400);
    }else if(route==='report'){
        if(!/^[a-f0-9-]{36}$/.test(id))throw Error('批次编号无效');
        const [result,attempts,tickets]=await Promise.all([wf('/reports/'+id),api('execution/'+id),wf('/issues')]);
        if(turn!==epoch)return;
        if(result.detail.run.plan.environment?.policy==='aics-criteria-v1/aics-metrics-v1'){
            result.queue=await api('runs/'+id+'/queue');
            if(turn!==epoch)return;
        }
        report=result;html=reportPage(result,attempts,tickets);
        if(!['DONE','CANCELLED'].includes(result.detail.run.status)&&!$('modal').open)poll=setTimeout(refresh,1500);
    }else if(Object.hasOwn(regressionModes,route)){
        const [list,catalog]=await Promise.all([wf('/issues'),canWrite?dvCurrentCatalog():null]);
        if(turn!==epoch)return;
        issues=list;html=regressionPage(route,list,catalog);
    }else if(Object.hasOwn(issueViews,route)){
        const list=await wf('/issues');if(turn!==epoch)return;
        issues=list;html=issuePage();
        if(list.some(i=>i.state==='执行中')&&!$('modal').open)poll=setTimeout(refresh,1800);
    }else if(route==='run'){
        const c=await dvCurrentCatalog();if(turn!==epoch)return;
        html=runPage(c);
    }else html=({__proto__:null,review:()=>bank(true),history:historyPage,import:imports}[route]||(['DATA','GOLD','REGRESSION'].includes(route)?()=>groups(route):bank))();
    $('page').innerHTML=html;
    if($('issueQuery'))restoreIssueFilters();
    if(route==='run'&&page==='run-set'){
        $('scope').value=id;
        if(!$('scope').value)notify('未找到指定题集版本，请重新选择');
    }
    if(route==='duels'||route==='run')previewScope();
    if(route==='bank')selectionCount();
    if(route==='home'&&records.some(r=>['QUEUED','RUNNING','CANCELLING'].includes(r.status))&&!$('modal').open)
        poll=setTimeout(refresh,5000);
    document.title=($('page').querySelector('h1')?.textContent||'评测中心')+' · Agent 评测平台';
}


// 按动作和目标编号分发操作，涉及题目的请求携带具体修订。
async function handle(a,k){
    // 从固定版本恢复当时的清单，避免混入题库后续修改。
    const getVersion=()=>{
        const v=versions.find(x=>x.id===(k||$('scope')?.value));
        if(!v)throw Error('请选择固定版本');return v;
    };
    if(a.startsWith('set-'))return setAction(a,k);
    if(a.startsWith('mg-'))return manageAction(a,k);
    if(a.startsWith('list-'))return changeBatchList(a,k);
    if(a==='result-filter'){
        $('search').value='';
        return filterTrials(k);
    }
    if(a.startsWith('biz-'))return bizAction(a,k);
    if(consoleActions.has(a))return consoleAction(a,k);
    if(a.startsWith('dv-'))return duelAction(a,k);
    switch(a){
    case 'logout':await fetch('/auth/logout',{method:'POST',headers:{'X-AQP':'1'}});location.replace('/');break;
    case 'go':return go(k);
    case 'reg-plan':return previewRegression(k);
    case 'issue-reset':
        issueFilterIds.forEach(id=>$(id).value='');
        return filterIssues();
    case 'refresh':return render();
    case 'close':$('modal').close();break;
    case 'view':case 'APPROVE':case 'EXPIRE':case 'SUBMIT':return standard(k,a);
    case 'decide':{
        const [action,item]=k.split('/');
        if(action==='SUBMIT')checkSubmission([byKey(item).item],'reason');
        if(!val('reason'))throw Error('请填写审核意见');
        await wf('/reviews',{action,remark:val('reason'),ref:ref(byKey(item).item)});
        $('modal').close();notify('已记录审核动作');return render();
    }
    case 'addTo':return editor('',k);
    case 'replace':{
        const [from,to]=k.split('/');
        return openDialog('批准修订替代',`<p>将替换${word.GOLD}和${word.REGRESSION}草稿、项目保护项及关联问题中的必测修订。所有受影响问题需重新复验，旧报告永久保留。</p>`+json({原标准:byKey(from).item,新标准:byKey(to).item})+field('changeReason','替代依据（必填）','',2),primary('confirmChange','确认换版并要求复验',k));
    }
    case 'confirmChange':{
        const [from,to]=k.split('/');
        if(!val('changeReason'))throw Error('请填写换版依据');
        await wf('/replacements',{oldRef:ref(byKey(from).item),newRef:ref(byKey(to).item),reason:val('changeReason')});
        $('modal').close();notify('已换版，请按新判据复验');return render();
    }
    case 'pending-only':$('filterstate').value='PENDING';return bizFilter();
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
        if(text!==val('raw')||format!==val('format'))throw Error('内容已变，请重新运行前检查');
        // 保留文件、格式、目标集合和运行前检查摘要，确认导入时一并提交。
        pending={text,target,format,digest:batch.digest};
        const n=batch.rows.filter(x=>x.status==='NEW').length;
        $('preview').innerHTML=`<h3>共 ${batch.rows.length} 项 · 可新增 ${n} 项</h3>`+(n?primary('commit','确认导入 '+n+' 项'):'')+
            table(['序号','问题','运行前检查结果'],batch.rows.map(x=>tr(x.line,esc(x.spec?.question),esc(x.reason))));break;
    }
    case 'commit':{
        const result=await wf('/imports',pending);selected=new Set(result.created.map(key));
        notify('已导入 '+selected.size+' 条草稿，已在用例库勾选');return go('bank');
    }
    case 'group':return group(k);
    case 'draft':{
        const d=state.groups.find(g=>g.id===k)?.draft||{title:val('title'),kind:val('kind'),generation:0};
        if(!d.title||d.title.length>65)throw Error('名称长度为 1 到 65 字');
        const id=k||uuid();
        await wf('/groups/'+id,{...d,members:picked('member').map(x=>ref(byKey(x).item))});
        return go(d.kind+'/'+id);
    }
    case 'freeze':{
        const g=state.groups.find(g=>g.id===k);
        await wf('/groups/'+k+'/versions?generation='+g.draft.generation,{});
        $('modal').close();notify('已保存版本，可在版本历史中查看');return render();
    }
    case 'version':{
        const v=getVersion();
        return openDialog(v.title,table(['选择','客户问题','预期结果'],v.items.map(x=>tr(tick('subset',key(x)),question(x),expectation(x.spec)))),canWrite?btn('subset','选测（探索）',v.id)+primary('full','运行全量',v.id):'');
    }
    case 'download':return exportCases(getVersion().items);
    case 'subset':return plan(getVersion().items.filter(i=>picked('subset').includes(key(i))),null,1,null,[],getVersion().id);
    case 'full':return plan(getVersion().items,getVersion().id);
    case 'single':return plan([byKey(k).item]);
    case 'selected':return plan(selectedItems());
    case 'whole':return plan(latest.filter(c=>!['DISABLED','EXPIRED'].includes(c.state)).map(c=>c.item),null,1,null,[],null,'BANK');
    case 'approved':return plan(approved(),null,1,null,[],null,'APPROVED');
    case 'submit':{
        const r=await api('runs',pending.body,pending.id);return go('report/'+r.runId);
    }
    case 'report':return go('report/'+k);
    case 'stop':if(!confirm('停止后续执行？已经发出的请求仍可能返回并计费。'))return;await api('runs/'+arg+':cancel',{});return render();
    case 'repeat':{
        const req=report.detail.run.plan.request;
        return plan(req.items,req.snapshotId,req.repeats,arg,[],req.sourceVersion);
    }
    case 'retryOne':{
        const t=report.detail.trials.find(t=>t.id===k);
        return plan([t.item],null,1,arg,[t.id]);
    }
    case 'regrade':
        // 重判沿用原答和当时的依据，复测会创建新单次执行并重新提问。
        pending={id:uuid()};
        return openDialog('重判原答','<p>使用已保存的回答和冻结判据。不会重问 Agent。标准答案与评分要求会调用当前裁判，可能产生费用。仅追加评分记录。</p>',primary('score','确认重判',k));
    case 'score':
        await wf('/trials/'+k+'/regrade',{},pending.id);
        $('modal').close();notify('重判请求已受理，原始结论保留');return render();
    case 'retry':{
        // 同题多次失败不能去重，单次执行编号与题目必须按相同顺序提交。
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
        if(!canWrite)throw Error('当前账号无导出权限');
        return download('report-'+arg,report);
    case 'compare':{
        const base=val('baselineId')||val('baseline');
        if(!/^[a-f0-9-]{36}$/.test(base)||base===arg)throw Error('请填写另一份报告的完整批次编号');
        const [rows,previous]=await Promise.all([api('runs/'+arg+'/comparison?baseline='+base),wf('/reports/'+base)]);
        const diff=report.indicators.map(m=>{
            const old=previous.indicators.find(v=>v.id===m.id);
            // 同口径还要逐对核对实际纳入范围，防止分母漂移造成虚假的改善。
            const before=new Set(old?.included),after=new Set(m.included);
            const valid=old?.value!=null&&m.value!=null&&old.version===m.version&&rows.length>0&&
                rows.every(x=>x.change!=='不可比'&&before.has(x.before)===after.has(x.after));
            return tr(esc(m.name),old?.value?.toFixed(2)??'—',m.value?.toFixed(2)??'—',valid?(m.value-old.value).toFixed(2):'不可比');
        });
        $('pairs').innerHTML='<p>新增失败 '+rows.filter(x=>x.change==='新增失败').length+' 次 · 恢复通过 '+rows.filter(x=>x.change==='恢复').length+' 次</p><details><summary>指标变化与基线环境</summary>'+manifestPanel(previous.detail.run.plan)+table(['指标','基线','本批','差值'],diff)+'</details>'+`<p>可比 ${rows.filter(r=>r.change!=='不可比').length} / ${rows.length} · 缺失、口径不同或无法判定时不比较。</p>`+
            table(['原槽位','基线证据','本次证据','变化'],rows.map(r=>tr(esc(r.slot),r.before?link('origin',short(r.before),r.before):'缺失',r.after?link('trial',short(r.after),r.after):'缺失',tag(r.change)+(r.reason?'<small>'+esc(r.reason)+'</small>':''))));break;
    }
    case 'origin':return originalExecution(k);
    case 'trial':{
        const t=report.detail.trials.find(t=>t.id===k),trace=t.result?.trace;
        // 只信任服务端复核过的部署，不以默认端口猜测候选位置。
        if (trace?.source==='AICS') {
            // 敏感内容不从汇总缓存读取，每次展开都由服务端复查授权。
            const current=await api('trials/'+t.id+'/evidence');
            return openDialog('客服单轮 · 证据核对',question(current.item)+
                '<p>轮次 '+esc(trace.turnId)+' · '+esc(current.result?.reason)+'</p>'+
                '<div class="answer">'+esc(current.result?.answer||'内容已隐藏或不在授权范围内')+'</div>'+
                json({试次:t.id,断言:current.result?.checks,判分:current.result?.review}),
                canWrite&&current.result?.verdict==='FAIL'?primary('issue','登记或查看问题',k):'');
        }
        const location=trace?await api('duels/diagnostic?run='+arg+'&trial='+t.id):null;
        const dest=location?.available?`<a href="http://127.0.0.1:${Number(location.port)}/monitor.html?turn=${encodeURIComponent(location.turn)}&amp;attempt=${Number(location.attempt)}" rel="noreferrer" target="_blank">单轮诊断 ↗</a>`:
            '<p>没有可核验的当前部署，以下为原始证据。</p>';
        return openDialog('判定依据与执行详情',question(t.item)+dest+assessmentPanel(t)+json({单次执行:t.id,来源:report.slots.find(s=>s.trialId===k),标准:t.item.spec,结果:t.result,时钟:report.timing.find(x=>x.trialId===k),重判:report.judgments.filter(j=>j.trialId===k)}),canWrite&&t.result?.verdict==='FAIL'?primary('issue','登记或查看问题',k):'');
    }
    case 'issue':{
        const t=report.detail.trials.find(t=>t.id===k);
        return openDialog('失败归因',question(t.item)+`<p>${esc(t.result.reason)}</p><div class="tip">填写根因和责任人后，进入问题库跟进修复。同源失败自动返回原单，保留已有归因和必测范围。</div>`+
            bizIssueFields({title:t.item.spec.question.slice(0,120)})+field('cause','根因与证据',t.result.review?.cause||'',2)+
            `<details><summary>关联其他已审标准答案（全部必测）</summary>${state.cases.filter(c=>c.state==='APPROVED'&&c.item.caseId!==t.item.caseId).map(c=>`<label class="check">${tick('related',key(c.item))}${question(c.item)}</label>`).join('')}</details>`,primary('open','记录并查看问题单',k));
    }
    case 'open':{
        if(!val('owner')||!val('cause'))throw Error('请填写责任人和归因');
        const id=await wf('/issues',{trialId:k,title:val('issueTitle'),category:val('issueCategory'),severity:val('severity'),owner:val('owner'),cause:val('cause'),related:picked('related').map(x=>ref(byKey(x).item))});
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
    if($('modal').open){
        $('alert').textContent=e.message;
        $('alert').scrollIntoView({block:'center'});
    }else notify(e.message);
}
// 统一处理路由变化和定时刷新产生的异常。
function refresh(){
    const task=render(), stamp=epoch;
    task.catch(e=>{
        if(stamp!==epoch)return;
        $('quick').hidden=true;$('page').hidden=false;
        $('page').innerHTML='<section class="zero"><h2>页面加载失败</h2><p>'+esc(e.message)+'</p>'+btn('refresh','重试')+'</section>';
    });
}
let busy=false;
// 执行中阻止重复点击，完成或失败后都要恢复操作入口。
document.addEventListener('click',async e=>{
    const b=e.target.closest('[data-act]');if(!b||busy)return;
    busy=true;b.disabled=true;
    try{await handle(b.dataset.act,b.dataset.id)}catch(err){error(err)}
    finally{busy=false;b.disabled=false}
});
document.addEventListener('input',({target:e})=>{
    if(e.closest('#modal')&&$('basisHelp'))$('alert').textContent='';
    if(e.id==='search'&&$('trialDetails'))return filterTrials();
    if($('bizFilters')&&(e.id==='search'||e.closest('#bizFilters')))return bizFilter();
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
    $('modal').querySelectorAll('input[type=password]').forEach(input=>input.value='');
    if(route==='duels'&&arg&&arg===dvActive?.job.id&&location.hash.split('/')[1]===arg){
        if(dvActive.summary.status==='运行中')refresh();
    }else if(route==='report'||Object.hasOwn(issueViews,route))refresh();
};
document.addEventListener('visibilitychange',()=>{
    if(!document.hidden&&!$('modal').open&&route==='duels'&&arg===dvActive?.job.id&&dvActive?.summary.status==='运行中')refresh();
});
window.onhashchange=()=>{$('guideIndex').close();quickModule?.deactivate();toggleMenu(false);$('page').innerHTML='<p role="status">正在加载…</p>';$('quick').hidden=true;$('page').hidden=false;$('modal').close();window.scrollTo(0,0);refresh()};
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
    return `<details class="contract" ${c.rules?.length?'open':''}><summary>组合规则与数值范围</summary>
    <p>旧必含词与禁用词仍逐字判断。禁止项始终生效，每个加分项命中记 1 分，不抵消硬性失败。数值范围可限定同分句关键词，分开核对有效期和复审间隔等同单位数据。语义判定使用上方标准答案。</p>
    <div class="row"><select id="logic" aria-label="必须项组合"><option value="ALL">必须项全部满足 AND</option><option value="ANY" ${c.mode==='ANY'?'selected':''}>必须项任一满足 OR</option></select>${btn('addRule','＋ 添加规则')}</div>
    <div id="ruleRows">${(c.rules||[]).map(ruleRow).join('')}</div></details>
    <details class="contract" ${c.tool||c.calls||c.documents||c.intent||c.outcome?'open':''}><summary>过程判据与业务终态</summary>
    <p>声明后缺少关键证据会阻断通过。工具使用完整名称，填 NONE 要求不调用。参数和槽位每行写一个 字段=值。</p>
    ${field('bizCalls','多次调用按顺序每行填写「工具名 状态 参数名=值」 · 与单工具规则二选一。状态可填 SUCCESS、DENIED、TIMEOUT、FAILED 等',(c.calls||[]).map(x=>[x.name,x.status,...Object.entries(x.parameters||{}).map(([k,v])=>k+'='+v)].join(' ')).join('\n'),2)}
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
    const profile={calls:bizCalls(),tool:val('expectedTool')||undefined,outcome:val('outcome')||undefined,intent:val('routeIntent')||undefined,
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
    if (m.protocol==='AICS-EVAL/1') return `<details class="contract"><summary>客服单轮评测 · ${esc(m.targetKey)} · ${esc(m.environment)}</summary>
        <p>支持文本、守卫及路由动作。知识版本未锁定，不用于发布审批。</p>
        ${table(['配置','冻结值'],Object.entries(m).map(([k,v])=>tr(esc(k),esc(typeof v==='object'?JSON.stringify(v):v))))}</details>`;
    return `<details class="contract"><summary>运行快照 · ${esc(m.model)} · ${esc(m.knowledgeVersion==='UNPINNED'?'知识版本未锁定':m.knowledgeVersion)}</summary>
        ${table(['配置','冻结值'],Object.entries({...m,policy:p.environment.policy,judge:p.environment.judge,binding:p.environment.binding}).map(([k,v])=>tr(esc(k),esc(v)||'—')))}</details>`;
}
// 分层结论可在不展开原始 JSON 的情况下判读。
function assessmentPanel(t) {
    const r=t.result,a=r?.assessment;
    if(!a)return '';
    const facts=r.trace?.receipt?.facts;
    return `<div class="bar">${['text','answer','process','business'].map((k,i)=>['文本','回答','执行','业务结果'][i]+' '+(i===3&&['NA','UNKNOWN'].includes(a[k])?'未核验':tag(a[k]))).join(' ')}</div>
    ${bizFacts(t,facts)}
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
            const raw=t.result?.trace?.receipt?.facts;
            const x=id==='M16'?(included&&raw?{numerator:Number(JSON.parse(raw).deniedAttempt),denominator:1}:null):t.result?.assessment?.observations[id];
            return tr(question(t.item),included?'已纳入':'排除',tag(t.result?.verdict||t.status),x?esc(x.numerator+' / '+x.denominator):'详见轨迹',link('trial','查看证据',t.id));
        })),(Number(cursor)>0?btn('metric','上一页',id+'/'+(Number(cursor)-20)):'')+(r.next>=0?btn('metric','下一页',id+'/'+r.next):''));
}
// 只处理动态断言行，移除操作不触发表单提交。
document.addEventListener('click',e=>{if(e.target.matches('.removeRule'))e.target.closest('.criterion').remove()});
// 切换到范围时才显示上下界，避免误填。
document.addEventListener('change',e=>{if(e.target.matches('.rtype'))e.target.closest('.criterion').querySelector('.bounds').hidden=e.target.value!=='RANGE'});

