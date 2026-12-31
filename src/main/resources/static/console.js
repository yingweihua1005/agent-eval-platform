'use strict';
// 所有主导航共用一个路由，批次与题库的既有书签仍可直达。
let quickModule, inspectionRows=[], auditRows=[], activeQuality;
const consolePages=new Set(['home','human','business','retrieval','judge','release','ops','audit']);
const consoleActions=new Set(['find','account','inspect','inspected','inspectionPrev','inspectionNext','assignInspection','askReview','secondReview','handoff','saveHandoff','audit-page','auditDownload','probe','ragPlan','businessStop']);
// 菜单、集合表单和报告共用集合名称，路由和接口继续使用原有类型编号。
const collectionNames=Object.freeze({DATA:'评测集',GOLD:'金标集',REGRESSION:'回归测试集'});
// 一级入口按用户任务分组，二级页仅在侧栏列出，沿用原地址，以便外部书签和历史报告继续打开。
const navigation=[
    ['工作台','M3 3h7v9H3z M14 3h7v5h-7z M14 12h7v9h-7z M3 16h7v5H3z',[['home','质量概览']]],
    ['用例管理','M2 7l10-5 10 5-10 5z M2 12l10 5 10-5 M2 17l10 5 10-5',
        [['bank','用例库'],['review','标准答案审核'],...Object.entries(collectionNames),['import','数据导入']]],
    ['评测运行','M3 5h18v14H3z M10 9l5 3-5 3z',[['test','快速测试'],['run','批量评测'],['duels','版本对比'],['records','运行记录']]],
    ['回归测试','M4 11a8 8 0 1 1 2 7M4 4v7h7 M9 12l2 2 4-5',Object.entries(regressionModes).map(([id,[,label]])=>[id,label])],
    ['线上质检','M2 12h5l3-9 4 18 3-9h5',[['quality','质检记录'],['human','人工质检']]],
    ['实验管理','M9 3h6 M10 3v7L4 19q-1 2 2 2h12q3 0 2-2l-6-9V3 M8 15h8',
        [['business','业务实验'],['experiment','A/B 配置'],['baseline','检索参数']]],
    ['分析报告','M3 20h18 M5 15V8 M12 15V3 M19 15v-5',
        [['history','评测报告'],['trends','质量趋势'],['retrieval','检索评测'],['release','发布决策']]],
    ['问题管理','M12 2l8 3v7q0 6-8 10-8-4-8-10V5z M9 12l2 2 4-5',[['issues','问题库（Bad Case）'],['repairs','问题修复'],['verification','修复复验']]],
    ['系统管理','M3 5h18M3 12h18M3 19h18M8 2v6M16 9v6M10 16v6',
        [['management','成员与项目'],['targets','被测 Agent'],['judge','评分配置与复核'],['ops','运行监控'],['audit','操作记录']]]
];
// 无写入权限时，评测运行默认进入可查阅的版本对比，账号管理只提供给管理员。
function visibleTabs(tabs){
    return tabs.filter(([id])=>id==='management'?state.member.role==='admin':canWrite||!['test','run','import','records'].includes(id));
}
// 报告详情和单批复盘分别随报告与快速测试高亮，保持一级导航位置不变。
function drawShell(){
    const view=route==='report'?'history':route==='run'&&arg?'test':route;
    const active=navigation.find(([, ,tabs])=>tabs.some(([id])=>id===view))||navigation[1];
    const pendingCount=state.cases.filter(c=>c.state==='PENDING').length;
    const title=active[0];
    $('where').textContent=title;
    $('chat').href='http://127.0.0.1:'+target.agentPort+'/';
    $('user').textContent=roleNames[state.member.role][0];
    $('user').dataset.actor=state.member.name;
    $('user').title=state.member.name+' · '+roleNames[state.member.role]+' · '+state.member.title;
    $('target').textContent='本机 · '+target.agentPort;
    $('side').innerHTML=navigation.map((group,index)=>{
        const [name,path,tabs]=group;
        const allowed=visibleTabs(tabs);
        // 角色无权打开整组时跳过该组，避免一组空菜单阻断整个工作台。
        if(!allowed.length)return '';
        const first=allowed[0][0],expanded=group===active;
        // 展开其他分组时留在原页面，用户选中具体功能后才跳转。各分组按当前角色过滤可见页面。
        const branch=allowed.length<2?'':`<button class="branch-toggle" aria-label="展开或收起${name}" aria-controls="nav${index}" aria-expanded="${expanded}">⌄</button>
            <div class="branch-items" id="nav${index}" ${expanded?'':'hidden'}>${allowed.map(([id,label])=>`<button data-act="go" data-id="${id}" ${id===view?'aria-current="page"':''}>${label}${id==='review'&&pendingCount?' · '+pendingCount+' 条待审':''}</button>`).join('')}</div>`;
        return `<div class="nav-group"><a href="#${first}" ${group===active?'aria-current="page"':''}><svg aria-hidden="true" viewBox="0 0 24 24"><path d="${path}"/></svg>${name}${name==='用例管理'&&pendingCount?`<i title="待审核">${pendingCount}</i>`:''}</a>${branch}</div>`;
    }).join('');
    onboarding.show(view);
    document.title=title+' · 评测工作台';
}
// 抽屉开关只用于窄屏，保留键盘退出路径。
function toggleMenu(open){
    document.body.classList.toggle('menuOpen',open);
    $('menu').setAttribute('aria-expanded',String(open));
}
document.getElementById('menu').onclick=()=>toggleMenu(!document.body.classList.contains('menuOpen'));
document.getElementById('shade').onclick=()=>toggleMenu(false);
// 仅在用户点选页面时收起窄屏抽屉，允许连续展开多个菜单找功能。
document.getElementById('side').onclick=event=>{
    const button=event.target.closest('.branch-toggle');
    if(!button)return toggleMenu(false);
    const items=$(button.getAttribute('aria-controls'));
    items.hidden=!items.hidden;
    button.setAttribute('aria-expanded',String(!items.hidden));
};
document.addEventListener('keydown',e=>{
    if(e.key==='Escape')toggleMenu(false);
    if((e.metaKey||e.ctrlKey)&&e.key.toLowerCase()==='k'&&state&&!$('modal').open&&!$('guideIndex').open){
        e.preventDefault();showSearch();
    }
});
// 跨批次和题目检索限于经鉴权加载的资产，保留修订与完整跳转标识。
function showSearch(){
    openDialog('查找菜单、题集、用例和批次','<input id="lookup" type="search" placeholder="输入菜单名、题集、问题、编号或预期答案" aria-label="查找批次与题目"><div id="found"></div>');
    const input=$('lookup');
    input.oninput=async()=>{
        const q=input.value.toLowerCase().trim();
        const matches=(id,title)=>[id,title].join(' ').toLowerCase().includes(q);
        // 页面和题集来自已授权的数据，搜索时即使报告查询较慢，也能立即进入对应菜单。
        const menu=navigation.flatMap(([name,,tabs])=>visibleTabs(tabs).filter(([id,label])=>matches(name,label)||id==='issues'&&'badcase'.includes(q.replaceAll(' ',''))||id==='basecase'&&'basecase'.includes(q.replaceAll(' ',''))));
        const groups=state.groups.filter(g=>matches(collectionNames[g.draft.kind],g.draft.title)).slice(0,6);
        const local=(menu.length?'<h3>菜单</h3><div class="bar">'+menu.map(([id,label])=>btn('go',label,id)).join('')+'</div>':'')+
            (q&&groups.length?'<h3>题集</h3>'+groups.map(g=>`<p><a href="#${g.draft.kind}/${g.id}" data-act="go" data-id="${g.draft.kind}/${g.id}">${collectionTitle(g)}</a></p>`).join(''):'');
        $('found').innerHTML=local;
        let batches;
        try { batches=await api('console/history?limit=6&q='+encodeURIComponent(q.slice(0,160))); }
        catch(e){if(input===$('lookup'))$('found').textContent=e.message;return}
        if(input!==$('lookup')||q!==input.value.toLowerCase().trim())return;
        $('found').innerHTML=local+'<h3>批次 · '+batches.total+' 条</h3>'+batches.items.map(r=>`<p>${link('go',r.id.slice(0,8)+'　'+r.question.slice(0,50),'report/'+r.id)}</p>`).join('')+
            '<h3>用例库</h3>'+latest.filter(c=>matches(c.item.caseId,[c.item.spec.question,bizLabel(c.item).replace(/<[^>]+>/g,' '),...expectedParts(c.item.spec).flat()].join(' '))).slice(0,6).map(c=>`<p>${link('view',c.item.spec.question.slice(0,55),key(c.item))}</p>`).join('');
        if(!$('found').querySelector('button,a'))$('found').textContent='没有匹配的菜单、题集、用例或批次';
    };
    input.oninput();input.focus();
}
// 时间统一按本机显示。缺失值与真实零分分开展示。
function stamp(time){return time?esc(new Date(time).toLocaleString('zh-CN',{hour12:false})):'—'}
function rate(n){return n==null?'—':Number(n).toFixed(1)+'%'}
function ratio(n,d){return d?rate(100*n/d):'—'}
// 每一列是独立完成的双版本任务，缺失值不插值，只有一批时仅画实际观测点。
function trendChart(list){
    if(!list.length)return '<div class="void">完成首次版本对比后，这里将展示可比单次执行的通过率。'+link('go','查看版本对比','duels')+'</div>';
    const ticks=[100,75,50,25,0];
    const x=i=>list.length===1?358:60+i*590/(list.length-1);
    const y=v=>18+(100-v)*1.66;
    const grid=ticks.map(n=>`<path d="M50 ${y(n)}H671"/><text x="40" y="${y(n)+4}" text-anchor="end">${n}%</text>`).join('');
    const lines=['baseRate','nextRate'].map(k=>`<g class="${k}">`+list.map((row,i)=>{
        const v=row.summary[k],prev=list[i-1]?.summary[k];
        if(v==null)return '';
        const label=(k==='baseRate'?'基线':'候选')+' '+rate(v);
        return (prev==null?'':`<path d="M${x(i-1)} ${y(prev)}L${x(i)} ${y(v)}"/>`)+
            `<a href="#duels/${row.job.id}" aria-label="${label}"><title>${esc(row.job.request.title)} · ${label}</title><circle cx="${x(i)}" cy="${y(v)}" r="5"/></a>`+
            (list.length===1?`<text x="${x(i)+(k==='baseRate'?-14:14)}" y="${y(v)+4}" text-anchor="${k==='baseRate'?'end':'start'}">${label}</text>`:'');
    }).join('')+'</g>').join('');
    return `<svg class="trend" viewBox="0 0 686 220" role="img" aria-label="最近 ${list.length} 批配对通过率"><g class="axis">${grid}</g>${lines}`+
        list.map((r,i)=>`<text x="${x(i)}" y="211" text-anchor="middle">${short(r.job.id)}</text>`).join('')+'</svg>'+
        `<details class="trendDetail"><summary>展开 ${list.length} 批数据</summary>`+
        table(['任务','基线 A','候选 B','可比 / 总数'],list.map(r=>tr(link('go',r.job.request.title,'duels/'+r.job.id),rate(r.summary.baseRate),rate(r.summary.nextRate),r.summary.comparable+' / '+r.summary.total)))+'</details>';
}
// 报告建议只来自当前全量回归，禁止将对比试验的改善当作放行凭证。
function gateBanner(r){
    const blocked=r&&r.advice.startsWith('阻断');
    const head=r? r.advice : '尚无全量回归候选';
    const hint=r?'回归批次 '+short(r.detail.run.id)+'　'+(r.blockers.length?esc(r.blockers[0].replace(/^[a-f0-9-]{36}/i,'关联问题')):'仅供离线决策，未授权部署'):'先核对项目保护范围，再执行全量回归。';
    return `<div class="signal ${blocked?'danger':''}"><span>!</span><div><b>${esc(head)}</b><small>${hint}</small></div>${btn('go',r?'查看证据　→':'全量回归　→',r?'report/'+r.detail.run.id:'fullcase')}</div>`;
}
// 首页卡片复用服务端配对口径；无真实结果时保留空值与下一步入口。
async function homePage(){
    const [data,r,q]=await Promise.all([api('console/overview'),state.candidate?wf('/reports/'+state.candidate):null,api('quality?samples=false')]);
    const top=data.trend[0],s=top?.summary, url=top?'duels/'+top.job.id:'duels';
    const change=s?.nextRate==null||s?.baseRate==null?null:s.nextRate-s.baseRate;
    const desc=top?'最近一次版本对比 · '+top.base+' → '+top.next:'完成版本对比后，这里会显示两版的通过率和变化。';
    const cards=[
        ['候选版通过率',rate(s?.nextRate),change==null?'暂无可比样本':(s.bothPass+s.improved)+' / '+s.comparable+'　'+(change>0?'↑ ':change<0?'↓ ':'')+Math.abs(change).toFixed(1)+' 个百分点'],
        ['新增失败',s?.regressed??'—','两版均未通过 '+(s?.bothFail??'—')+' 项'],
        ['已恢复',s?.improved??'—','两版均通过 '+(s?.bothPass??'—')+' 项'],
        ['可比配对',s?s.comparable+' / '+s.total:'—','不可比 '+(s?s.total-s.comparable:'—')+' 项']
    ];
    const todo=[
        ['新增失败',s?.regressed??'—',url,'检查配对证据'],
        ['标准答案待审核',state.cases.filter(c=>c.state==='PENDING').length,'review','题目与判据'],
        ['全量回归复核',r?.reviewable?1:0,'release','发布决策'],
        ['运行中批次',records.filter(r=>!['DONE','CANCELLED'].includes(r.status)).length,'ops',q.health.connected?'质检通道已连接':'检查质检连接']
    ];
    return heading('质量概览',desc,btn('go','查看全部报告','history')+(canWrite?primary('go','＋　新建评测','run'):canReview()?primary('go','待审题目','review'):''))+gateBanner(r)+
        `<div class="bar shortcuts"><b>常用操作</b><a href="#GOLD">查看金标答案</a><a href="#REGRESSION">看回归用例</a><a href="#issues">跟进问题</a><a href="#history">找评测报告</a></div><div class="kpis">${cards.map(([name,val,sub])=>`<a href="#${url}">${name}<strong>${val}<sup>↗</sup></strong><small>${sub}</small></a>`).join('')}</div>`+
        `<div class="split"><section class="chartPanel"><div class="row"><h2>配对通过率趋势</h2><div class="legend">基线版 A　<i></i> 候选版 B</div></div>${trendChart(data.trend.slice().reverse())+link('go','查看每日质量趋势 →','trends')}</section>`+
        `<section class="todo"><div class="row"><h2>待处理</h2>${link('go','发布检查 →','release')}</div>`+
        todo.map(([l,n,k,note])=>`<a href="#${k}"><span>${l}<small>${note}</small></span><b>${n}</b></a>`).join('')+'</section></div>'+
        `<section class="recent"><div class="row"><h2>最近批次</h2>${link('go','全部报告 →','history')}</div>`+
        table(['批次编号','评测任务','构建版本','已返回 / 计划','通过 / 计划','状态','操作'],records.slice(0,5).map(r=>{
            const t=data.batches.find(b=>b.id===r.id);
            return tr(link('report',r.id.slice(0,8),r.id),`<div class="clip" title="${esc(r.question)}">${esc(r.question)}</div><small>${stamp(Number(r.created))}</small>`,short(r.build),`${t?.finished??'—'} / ${r.total}`,r.status==='DONE'&&t?ratio(t.passed,r.total):'—',tag(r.status),link('report','查看报告',r.id));
        }),'暂无批次，点击新建评测开始')+'</section>';
}

// 将表头绑定到各单元格。包含整行的空状态无需重复列名，集合页已有专用的小屏布局。
function prepareTableLabels(table){
    if(table.closest('#setRows')||!table.tHead||!table.tBodies.length)return;
    const headers=Array.from(table.tHead.rows[0].cells,c=>c.textContent);
    for(const row of table.tBodies[0].rows){
        if(row.cells.length!==headers.length)continue;
        for(const cell of row.cells)cell.dataset.title=headers[cell.cellIndex];
    }
}
// 异步切换、列表分页、弹窗数据均会重新生成表格，只处理本次新增的完整表格。
const tableObserver=new MutationObserver(changes=>{
    for(const change of changes)for(const node of change.addedNodes){
        if(node.nodeType!==Node.ELEMENT_NODE)continue;
        if(node.matches('table.responsive-data'))prepareTableLabels(node);
        node.querySelectorAll('table.responsive-data').forEach(prepareTableLabels);
    }
});
for(const element of ['page','modal'])tableObserver.observe(document.getElementById(element),{childList:true,subtree:true});
