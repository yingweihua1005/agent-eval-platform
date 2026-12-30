'use strict';
// 只缓存当前项目的展示信息和编辑版本，不缓存登录凭据。
const roleNames={admin:'管理员',evaluator:'评测员',reviewer:'审核员',viewer:'只读成员'};
let management;
// 审核权限单独判断，不能从缺少编辑权推断。
function canReview(){return state.member.role==='reviewer'}
// 显示当前账号的实际身份。部署账号由原启动配置维护。
function accountDialog(){
    const m=state.member;
    openDialog('当前账号',`<h3>${esc(m.name)} · ${roleNames[m.role]}</h3><p>${esc(m.title)}${m.managed?' · 部署账号':''}</p>`,
        (m.managed?'':btn('mg-password','修改密码'))+btn('logout','退出登录'));
}
// 管理页分别检索项目成员和操作日志，各自只筛选对应的表格。
function managementPage(data,execution){
    management=data;
    const p=data.project;
    return heading('系统管理',p.name+' · '+p.project_key,btn('refresh','刷新')+btn('mg-project','编辑项目')+primary('mg-user','新增成员'))+
        `<section><h2>项目成员</h2><input data-filter-table type="search" placeholder="查找账号、姓名、权限或状态"><p>${esc(p.description||'成员仅能访问当前项目。编辑与审核分开授权，停用或修改后原会话失效。')}</p>`+
        table(['账号','姓名','权限','状态','最近登录','操作'],data.users.map(u=>tr(esc(u.username),esc(u.display_name),
            roleNames[u.role_code],u.enabled?'启用':'已停用',esc(u.last_login||'—'),Number(u.managed)?'部署账号':
            u.username===state.member.name?link('mg-password','修改密码'):link('mg-user','编辑权限与密码',u.username))))+
        '</section><section><div class="row"><h2>Agent 连接</h2>'+btn('go','评测目标与版本','targets')+'</div>'+
        table(['目标','环境','本机端口','问答时限','状态','操作'],data.agents.map(t=>tr(esc(t.name),esc(t.environment_name),t.port,
            t.timeout_seconds+' 秒',t.enabled?'启用':'停用',link('mg-agent','设置',t.port)+(t.enabled?link('probe','验证签名',t.target_id):''))))+
        '</section>'+executionPanel(execution,true)+'<section><h2>操作日志 · 最近 100 条</h2><input data-filter-table type="search" placeholder="按操作人、动作或状态查找日志">'+
        table(['时间','操作人','动作','对象或操作编号','状态','说明'],data.logs.map(l=>tr(esc(l.created_at),esc(l.actor),esc(l.action),
            esc(l.object_key),l.status_code,esc(l.summary))))+'</section>';
}
// 密码不回填，当前密码和新密码分别标注用途，提交时保留原始输入。
function secretField(id,label,current=false){
    return `<label>${label}<input id="${id}" type="password" autocomplete="${current?'current':'new'}-password"></label>`;
}
// 编辑时保留原用户名和版本；重置密码留空表示只修改授权。
function memberDialog(u){
    const roles=Object.entries(roleNames).map(([code,name])=>`<option value="${code}" ${code===(u?.role_code||'viewer')?'selected':''}>${name}</option>`).join('');
    openDialog(u?'编辑成员 · '+u.username:'新增成员',
        (u?'':field('mgLogin','登录名 · 3 至 40 位，以小写字母开头，可含数字、点、下划线和短横线'))+
        field('mgDisplay','姓名',u?.display_name)+`<label>角色<select id="mgRole">${roles}</select></label>`+
        (u?`<label>状态<select id="mgEnabled"><option value="yes">启用</option><option value="no" ${u.enabled?'':'selected'}>停用</option></select></label>`:'')+
        secretField('mgSecret',u?'重置密码 · 留空保留当前密码':'初始密码')+'<p>密码可用英文字母、数字和半角符号，不含空格。审核员独立审核，管理员可编辑但不能代审。</p>',
        primary('mg-save-user','保存成员',u?.username));
}
// 修改均携带加载时的版本，冲突时保留对话框并提示刷新，不自动覆盖。
async function manageAction(action,key){
    const p=management?.project,u=management?.users.find(x=>x.username===key),t=management?.agents.find(x=>String(x.port)===key);
    switch(action){
    case 'mg-limits':
        return openDialog('项目执行额度',field('dailyAgent','每日问答上限 · 0 暂停派发',budget.daily_agent)+
            field('dailyJudge','每日裁判上限 · 首判、重判和在线质检共用',budget.daily_judge)+field('batchLimit','单任务最多执行次数 · 1 至 2500',budget.batch_limit)+
            '<p>按数据库自然日计算。已派发但结果未知的调用也占用额度。单任务限制适用于新提交，双版本按两侧合计。</p>',primary('mg-save-limits','保存额度'));
    case 'mg-save-limits':
        if(['dailyAgent','dailyJudge','batchLimit'].some(id=>!/^\d+$/.test(val(id))))throw Error('请填写整数');
        await api('management/limits',{agent:Number(val('dailyAgent')),judge:Number(val('dailyJudge')),batch:Number(val('batchLimit')),revision:budget.revision});break;
    case 'mg-check':
        return openDialog('核实调用 #'+key,'<p>请先按单次执行或轮次核对 Agent 记录及模型账单。确认后可手动复测或重判，系统不会自动重发。</p>'+
            field('checkNote','核实依据与结论 · 请勿填写问答正文或密钥','',3),primary('mg-save-check','已核账，允许人工重试',key));
    case 'mg-save-check':
        await api('management/attempts/'+key+'/check',{note:val('checkNote')});break;
    case 'mg-password':return openDialog('修改密码',secretField('mgOld','当前密码',true)+secretField('mgNext','新密码 · 可用英文字母、数字和半角符号，不含空格')+
        secretField('mgConfirm','再次输入新密码'),primary('mg-save-password','保存并重新登录'));
    case 'mg-save-password':
        if($('mgNext').value!==$('mgConfirm').value)throw Error('两次新密码不一致');
        await api('password',{old:$('mgOld').value,next:$('mgNext').value});
        return location.replace('/');
    case 'mg-user':return memberDialog(u);
    case 'mg-save-user':
        await api('management/users',{username:u?u.username:val('mgLogin'),displayName:val('mgDisplay'),role:val('mgRole'),
            enabled:!u||val('mgEnabled')==='yes',revision:u?.revision||0,password:$('mgSecret').value});break;
    case 'mg-project':return openDialog('编辑项目',field('mgName','项目名称',p.name)+field('mgDesc','项目说明',p.description,3),primary('mg-save-project','保存项目'));
    case 'mg-save-project':
        await api('management/project',{key:p.project_key,name:val('mgName'),description:val('mgDesc'),revision:p.revision});break;
    case 'mg-agent':return openDialog('连接设置 · '+t.port,field('mgEnv','环境名称',t.environment_name)+
        field('mgTimeout','问答时限 · 1 至 90 秒',t.timeout_seconds)+'<p>仅修改此目标。地址和签名密钥由部署配置管理。</p>',primary('mg-save-agent','保存连接',key));
    case 'mg-save-agent':
        await api('management/connection',{port:t.port,environment:val('mgEnv'),timeout:Number(val('mgTimeout')),generation:t.generation});break;
    default:throw Error('未知管理操作');
    }
    $('modal').close();notify('已保存');return render();
}
// 分开显示执行进度、是否收到问答、是否调用裁判和评分结果。
const attemptStates={CANCELLED:'已取消',CLAIMED:'派发前核对',AGENT:'问答中',ANSWERED:'已保存回答',JUDGING:'裁判中',SCORED:'写回中',DONE:'已完成',FAILED:'执行异常',VERIFY:'待核实'};
// 核账只恢复人工重试资格，原始失败和核账说明永久保留。
function attemptTable(rows,admin=false){
    return table(['执行编号','类型','单次执行或轮次','状态','问答派发','裁判派发','异常环节与原因','核账'],rows.map(a=>tr(
        '#'+a.id,({RUN:'首判',REGRADE:'重判',ONLINE:'在线质检'})[a.kind],
        a.run_id?link('report',a.trial_id,a.run_id):esc(a.turn_id),a.checked_by?'已核实':attemptStates[a.stage],
        esc(a.agent_at||'—'),esc(a.judge_at||'—'),a.problem?esc(a.problem+' · '+a.reason):'—',
        a.checked_by?esc(a.checked_by+' · '+a.check_note):a.stage==='VERIFY'&&admin?btn('mg-check','登记核账',a.id):'—')),
        '暂无异常记录');
}
// 一次刷新使用同一组额度版本。缺失账单的调用不按零消耗计算。
let budget;
// 运行保障和系统管理共用同一份服务端数据。
function executionPanel(m,admin){
    const u=m.usage,q=m.queue,b=m.limits,last=m.latest[0];
    budget=b;
    return `<section><div class="row"><h2>今日调用 · ${esc(u.day)}</h2>${admin?btn('mg-limits','调整执行额度'):''}</div>
        <div class="facts"><b>Agent ${u.agents} / ${b.daily_agent} 次</b><b>裁判 ${u.judges} / ${b.daily_judge} 次</b><b>单任务上限 ${b.batch_limit} 次</b></div>
        <p>已上报 Token　Agent ${u.agent_tokens??'—'} · 裁判 ${u.judge_tokens??'—'}　未取得完整用量 ${Number(u.missing_agent)+Number(u.missing_judge)} 次 · 实际费用未知</p>
        ${u.agents>=b.daily_agent?'<p role="alert">问答已达上限，未派发单次执行留在队列，次日或提高限额后继续。</p>':''}
        ${u.judges>=b.daily_judge?'<p role="alert">裁判已达上限，离线原答保留供后续重判。在线待评分样本继续排队。</p>':''}
        <p>最近裁判　${last?esc(last.judge_at)+' · '+(last.checked_by?'已核实':attemptStates[last.stage]):'暂无记录'}　数据库查询正常</p>
        <h2>当前队列</h2><p>等待问答 ${q.waiting} · 在途单次执行 ${q.running} · 待评分及评分中 ${q.grading} · 执行异常累计 ${q.failed} · 待核实 ${q.pending}</p>
        <p>最近同步 ${m.synced?esc(new Date(m.synced).toLocaleString()):'尚未同步'} · 在线待判 ${q.samples} · 在线评分失败 ${q.sample_errors} · Agent 待确认 ${m.sync.pending<0?"未知":m.sync.pending} · 连续失败 ${m.sync.failures} 次${m.sync.failures>=3?"，请检查同步通道":""}</p>
        <h2>异常记录 · 待核实优先，最多 100 条</h2><div><input data-filter-table type="search" placeholder="查找异常记录">`+attemptTable(m.problems,admin)+'</div></section>';
}
