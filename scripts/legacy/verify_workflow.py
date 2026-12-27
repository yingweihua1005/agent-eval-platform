"""V2.2 集成验收。复用隔离靶场，在两个服务进程之间检查状态是否持久化。"""
import json
import uuid
# 仅历史工具需要被测工程的开发辅助脚本，真实验收和运行服务均不导入这些模块。
import os
import sys
from pathlib import Path
CONTROL = Path(__file__).resolve().parents[2]
AGENT = Path(os.environ.get('AGENT_PROJECT',CONTROL.parent/'agent-learning')).expanduser().resolve()
sys.path.extend([str(CONTROL/'scripts'),str(AGENT/'scripts')])

from e2e_turn_requests import eventually
from recompute_aqp import verify_report


# 跨两个控制端实例核对导入、审核、冻结、验证和报告的持久化结果。
def verify(a, b, api, stub, password, reviewer):
    # 统一访问首个实例的工作流接口，保留调用方指定的角色和预期状态码。
    def wf(path='', *args, **kw):
        return api(a, 'workflow'+path, *args, **kw)

    assert not wf()['cases']
    example = dict(external='wx-1', q='请介绍一下保修政策', tokens='保修期为一年', basis='政策第七条')
    raw = '\n'.join([json.dumps(example), json.dumps(example), json.dumps(dict(example, q='冲突')), '{'])
    batch = wf('/imports/preview', dict(text=raw))
    assert [x['status'] for x in batch['rows']] == ['NEW','DUPLICATE','CONFLICT','ERROR'], batch
    assert not wf()['cases']
    data = dict(text=raw, digest=batch['digest'])
    item, = wf('/imports', data)['created']
    wf('/imports', data, expected=409)
    other = api(a, 'cases', dict(caseId=None, revision=0, spec=dict(question='你好',must=[],forbid=['已撤销'])))
    ref = lambda x: dict(caseId=x['caseId'], revision=x['revision'])
    # 只提交题号和修订号，验证服务端能恢复正确的审核对象。
    def review(x, action, **kw):
        return wf('/reviews', dict(ref=ref(x), action=action, remark='政策第七条'), **kw)

    group = '/groups/'+str(uuid.uuid4())
    draft = dict(title='售后金标',kind='GOLD',members=[ref(item)],generation=0)
    wf(group, draft)
    wf(group+'/versions?generation=1', {}, expected=409)
    wf(group, draft, reviewer=True, expected=403)
    for x in (item, other):
        review(x,'SUBMIT')
        review(x,'APPROVE',expected=422)
        review(x,'APPROVE',reviewer=True)
    snap = wf(group+'/versions?generation=1', {})
    assert snap['items']==[item]
    assert len(api(b,'workflow')['cases'])==2
    print('PASS: 空库导入、冲突与重复、送审、禁止自审、冻结版、跨实例回读',flush=True)

    # 从另一实例等待批次结束，再回到首个实例读取报告。
    def done(r):
        rid = r['runId']
        eventually(lambda: api(b,'runs/'+rid)['run']['status']=='DONE',90)
        return rid,wf('/reports/'+rid)

    # 将计划预检和提交分给两个实例，检查摘要和执行目标是否一致。
    def execute(**req):
        plan = api(a,'runs/plan', req)
        return done(api(b,'runs',dict(request=req,planDigest=plan['planDigest'])))

    # 同题重复失败必须保留五个独立来源，部分复测后逐一核对父试次。
    rid, first = execute(items=[item],sourceTrials=[],repeats=5,snapshotId=snap['id'])
    assert first['counts']=={'FAIL':5}, first['counts']
    assert first['evidence']['sources']=={'SIMULATION':5} and not first['evidence']['deploymentAuthorized']
    assert verify_report(first)['M20']==5*112, first['indicators'][19]
    trials = [t['id'] for t in first['detail']['trials']]
    child, second = execute(items=[item]*5,sourceTrials=trials,repeats=1,parentId=rid)
    pairs = wf('/reports/'+child+'/comparison?baseline='+rid)
    assert len(pairs)==5 and all(p['change']=='稳定失败' for p in pairs),pairs
    assert {x['parent'] for x in second['slots']}==set(trials)
    print('PASS: 五次重复失败逐次配对，无丢失',flush=True)

    payload = dict(trialId=trials[0],owner='售后 QA',cause='政策漏答',related=[ref(other)])
    issue = wf('/issues',payload)
    assert wf('/issues',dict(payload,trialId=pairs[0]['after']))==issue
    action = '/issues/'+issue
    current = lambda: next(i for i in wf('/issues') if i['id']==issue)
    fix = dict(fix='patch-01',expectedSeq=0)
    wf(action+'/regress',fix,expected=409)
    key = uuid.uuid4()
    receipt = wf(action+'/verify',fix,key)
    assert receipt==wf(action+'/verify',fix,key)
    _, failed = done(receipt)
    assert current()['state']=='待继续修复'
    fail = next(t for t in failed['detail']['trials'] if t['result']['verdict']=='FAIL')
    assert wf('/issues',dict(payload,trialId=fail['id']))==issue
    wf(action+'/verify',fix,expected=409)
    stub.fixed=True
    fix.update(fix='patch-02',expectedSeq=current()['steps'][0]['seq'])
    _, good = done(wf(action+'/verify',fix))
    assert good['counts']=={'PASS':2} and current()['state']=='待沉淀回归',good['counts']
    fix.update(expectedSeq=current()['steps'][0]['seq'])
    full, report = done(wf(action+'/regress',fix))
    assert report['scope']=='REGRESSION' and report['counts']=={'PASS':2}
    assert current()['state']=='待发布复核' and '待人工复核' in report['advice']
    assert good['slots'][0]['parent']==failed['detail']['trials'][0]['id']
    # 回归反例。另一个实例重跑后，旧页面不能再给出待观察结论。
    stale = dict(runId=full,digest=report['detail']['run']['digest'],decision='OBSERVE',reason='旧页')
    req = dict(report['detail']['run']['plan']['request'],parentId=full)
    stub.fixed=False
    newer, broken = execute(**req)
    assert broken['counts'].get('FAIL') and not wf('/reports/'+full)['reviewable']
    wf('/report-reviews',stale,reviewer=True,expected=409)
    tr=next(t for t in broken['detail']['trials'] if t['result']['verdict']=='FAIL')
    for _ in range(2):
        assert wf('/issues',dict(payload,trialId=tr['id']))==issue
    assert sum(e['trialId']==tr['id'] for e in current()['events'])==1
    assert current()['state']=='待继续修复'
    print('PASS: 跨实例重跑阻断旧复核、复发回原单且去重',flush=True)
    stub.fixed=True
    browser(a,password,reviewer,stub)
    review(item,'EXPIRE',reviewer=True)
    assert '失效' in wf('/reports/'+full)['advice'] and current()['state']=='审核已失效'
    api(a,'runs/plan', report['detail']['run']['plan']['request'],expected=409)
    print('PASS: 失败回原单、复验防重、关联题、全量回归、失效阻断',flush=True)
    # 已失效保护项只能凭同题的独立批准换版，原有报告仍保留原修订。
    updated=api(a,'cases',dict(item,spec=dict(item['spec'],must=['保修期'])))
    review(updated,'SUBMIT')
    review(updated,'APPROVE',reviewer=True)
    replacement=dict(oldRef=ref(item),newRef=ref(updated),reason='业务规则更新')
    wf('/replacements',replacement,expected=422)
    wf('/replacements',replacement,reviewer=True)
    assert current()['state']=='换版待复验'
    assert not wf('/reports/'+full)['reviewable']
    fresh=dict(fix='patch-03',expectedSeq=current()['steps'][0]['seq'])
    _, after = done(wf(action+'/verify',fresh))
    assert after['counts']=={'PASS':2} and after['slots'][0]['parent']
    fresh['expectedSeq']=current()['steps'][0]['seq']
    wf(action+'/regress',dict(fresh,base=report['detail']['run']['plan']['request']['snapshotId']),expected=409)
    currentFull, recheck=done(wf(action+'/regress',fresh))
    assert recheck['reviewable'] and recheck['counts']=={'PASS':3}
    assert len(recheck['protection'])==3
    # 模拟选择一份更小但修订完全有效的旧清单，不能让项目分母缩水。
    subset='/groups/'+str(uuid.uuid4())
    wf(subset,dict(title='局部基线',kind='REGRESSION',members=[ref(other)],generation=0))
    smaller=wf(subset+'/versions?generation=1',{})
    _, local=execute(items=[other],snapshotId=smaller['id'],sourceTrials=[],repeats=1)
    assert not local['reviewable'] and '缺少项目保护项' in local['advice']
    _, selected=execute(items=[other],sourceVersion=smaller['id'],sourceTrials=[],repeats=1)
    assert selected['detail']['run']['plan']['request']['sourceVersion']==smaller['id']
    api(a,'runs/plan',dict(items=[updated],sourceVersion=smaller['id'],sourceTrials=[],repeats=1),expected=409)
    assert len(wf()['protection'])==3
    print('PASS: 失效替代、父试次、保护不减、局部版与来源选测',flush=True)

    # 独立评分不增加问答批次，禁词不能被语义裁判抵消。
    spec=dict(question='请介绍一下保修政策',must=[],forbid=['一年'],gold=dict(
        category='售后',required=['一年','两年'],prohibited=[],requireEvidence=True,weights=[3,1]))
    weighted=api(a,'cases',dict(caseId=None,revision=0,spec=spec))
    rid2, scores=execute(items=[weighted],repeats=1,sourceTrials=[])
    assert scores['counts']=={'FAIL':1} and scores['indicators'][13]['value']==75
    assert len(scores['indicators'])==21
    values=verify_report(scores)
    assert values['M14']==75 and values['M20'] is None
    timing=scores['timing'][0]
    from datetime import datetime
    start=round(datetime.fromisoformat(scores['detail']['run']['created'].replace('Z','+00:00')).timestamp()*1000)
    assert timing['completed']-start==scores['indicators'][18]['value']
    path='/trials/'+scores['detail']['trials'][0]['id']+'/regrade'
    before=len(api(a,'runs'))
    key=uuid.uuid4()
    wf(path,{},key)
    wf(path,{},key)
    revised=wf('/reports/'+rid2)
    assert len(revised['judgments'])==1 and revised['judgments'][0]['result']['verdict']=='FAIL'
    assert before==len(api(a,'runs')) and revised['detail']==scores['detail']
    print('PASS: 重判独立留痕、M14 权重 75%、M19 原始时钟复算',flush=True)
    wrapper=dict(schemaVersion='2.2',cases=[example],toolPolicy={'forbid':'write'})
    wf('/imports/preview',dict(text=json.dumps(wrapper)),expected=422)
    dup=wf('/imports/preview',dict(text=json.dumps(dict(q='你好',avoid=['已撤销']))))
    assert dup['rows'][0]['status']=='DUPLICATE'
    target='/groups/'+str(uuid.uuid4())
    wf(target,dict(title='大题集',kind='DATA',members=[],generation=0))
    dst=dict(id=target.split('/')[-1],generation=1)
    text=json.dumps([dict(q='第 '+str(n)+' 题',tokens='一年') for n in range(51)])
    pr=wf('/imports/preview',dict(text=text,target=dst))
    added=wf('/imports',dict(text=text,target=dst,digest=pr['digest']))['created']
    frozen=wf(target+'/versions?generation=2',{})
    assert len(added)==len(frozen['items'])==51
    _, large=execute(items=added,sourceTrials=[],repeats=1,snapshotId=frozen['id'])
    assert large['counts']=={'PASS':51} and [t['part'] for t in large['timing']]==[1]*50+[2]
    verify_report(large)
    assert len(large['slots'])==51 and large['metrics'][0]['denominator']==51
    print('PASS: 模板外层校验、手工导出回灌、目标集合原子导入、51 题分段实跑与统一汇总',flush=True)
    stub.fixed=False


def browser(port, password, reviewer, stub, empty=False):
    """用两个独立 Cookie 会话覆盖编辑、审核、执行和回归操作。"""
    from playwright.sync_api import sync_playwright, expect
    errors = []
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel='chrome',headless=True)

        # 使用独立页面登录指定角色，隔离编辑和审核会话。
        def login(user, secret):
            page = chrome.new_page(viewport={'width':1440,'height':960})
            page.on('pageerror',lambda e: errors.append(str(e)))
            page.set_default_timeout(10000)
            page.goto('http://127.0.0.1:'+str(port)+'/studio.html')
            page.locator('#account').fill(user)
            page.locator('#password').fill(secret)
            page.locator('#enter').click()
            expect(page.locator('#user')).to_contain_text(user)
            return page

        edit = login('evaluator',password)
        audit = login('reviewer',reviewer)
        # 按完整按钮名称操作，避免同名片段匹配到其他动作。
        def click(name, page=edit):
            button=page.get_by_role('button',name=name,exact=True).first
            if name.startswith('确认运行 '):
                # 同页重跑必须等到新批次标题生效，不能误读上一份已完成的报告。
                with page.expect_response(lambda r:r.url.endswith('/aqp/v1/runs') and r.request.method=='POST') as request:
                    button.click()
                run=request.value.json()['runId']
                expect(page.locator('main h1')).to_contain_text(run[:8])
            else:
                button.click()
        # 在编辑端通过侧栏切换功能区。
        def nav(name):
            edit.locator('aside a').filter(has_text=name).click()
        # 按控件标识填写对应角色的表单。
        def field(name,value,page=edit):
            page.locator('#'+name).fill(value)
        # 等待进入报告并核对批次结束状态，避免读取运行中的中间结果。
        def finished():
            expect(edit.locator('main h1')).to_contain_text('评测报告 ·')
            expect(edit.locator('main')).to_contain_text('已完成',timeout=30000)
        try:
            stub.fixed=False
            if empty:
                return from_blank(edit,audit,click,nav,field,finished,expect,stub,errors)
            nav('数据导入')
            click('填入示例')
            click('预检数据')
            click('确认导入 1 项')
            expect(edit.locator('main')).to_contain_text('保修期多久')
            click('清空')
            click('＋ 新增用例')
            field('q','请介绍一下保修政策，期限多久？')
            field('must','保修期为一年')
            field('basis','售后细则')
            click('保存并送审')
            expect(edit.locator('main h1')).to_have_text('金标审核')
            click('刷新',audit)
            click('审核',audit)
            field('reason','已核对政策',audit)
            click('审核通过',audit)
            expect(audit.locator('dialog')).not_to_be_visible()
            nav('金标集')
            click('＋ 新建金标集')
            field('title','浏览器验收')
            edit.locator('dialog tr').filter(has_text='期限多久').locator('input').check()
            click('保存草稿')
            click('冻结版本')
            scope=edit.locator('main section').filter(has_text='浏览器验收')
            scope.get_by_role('button',name='运行全量').click()
            click('确认运行 1 次')
            finished()
            edit.screenshot(path=CONTROL / 'target/studio-report.png')
            click('重判原答')
            click('确认重判')
            expect(edit.locator('main')).to_contain_text('原答重判记录')
            click('归因 / 回原单')
            field('owner','售后')
            field('cause','政策回答遗漏')
            click('记录并查看问题单')
            stub.fixed=True
            click('按原标准复验')
            field('fix','QA-build')
            click('运行修复复验')
            finished()
            nav('Bad Case 归因')
            click('沉淀并全量回归')
            edit.locator('#base').select_option(index=1)
            click('冻结并运行全量')
            finished()
            expect(edit.locator('main')).to_contain_text('3 / 3')
            expect(edit.locator('main')).to_contain_text('待人工复核')
            audit.goto(edit.url)
            click('独立复核报告',audit)
            field('opinion','回归通过，待观察真实效果',audit)
            click('转待观察',audit)
            expect(audit.locator('main')).to_contain_text('待观察')
            click('逐次比较')
            expect(edit.locator('#pairs')).to_contain_text('可比')
            nav('用例库')
            expect(edit.locator('main h1')).to_have_text('用例库')
            edit.screenshot(path=CONTROL / 'target/studio-bank.png')
            edit.set_viewport_size({'width':390,'height':844})
            assert edit.evaluate('document.documentElement.scrollWidth <= innerWidth')
            assert not errors, errors
            print('PASS: Chrome 双会话操作，导入、建题、独立审核、冻结、归因、复验、保留原两题的三题全量回归',flush=True)
        except Exception:
            print(errors,edit.locator('body').inner_text()[-580:],audit.locator('body').inner_text()[-350:],flush=True)
            raise
        finally:
            # 先释放上下文，驱动与无头浏览器由 sync_playwright 的上下文统一退出。
            for ctx in chrome.contexts:
                ctx.close()


def from_blank(edit,audit,click,nav,field,finished,expect,stub,errors):
    """只通过真实页面写数据。测试服务端在复验前切换回复，不修改数据库。"""
    main=edit.locator('main')
    expect(main).to_contain_text('还没有用例')
    nav('金标集')
    click('＋ 新建金标集')
    field('title','售后验收')
    click('保存草稿')
    click('新增用例')
    assert edit.locator('#dest').input_value()
    field('q','请介绍一下保修政策')
    field('must','保修期为一年')
    field('basis','待核对政策')
    click('保存草稿')
    expect(main).to_contain_text('草稿成员 · 1 题')
    click('导入到本集')
    raw=json.dumps(dict(q='你好',external='ticket-02',avoid=['已撤销'],basis='话术规范'),ensure_ascii=False)
    edit.locator('#file').set_input_files(dict(name='售后.jsonl',mimeType='application/json',buffer=raw.encode()))
    expect(edit.locator('#raw')).to_have_value(raw)
    click('预检数据')
    click('确认导入 1 项')
    expect(main).to_contain_text('已选 1 题')
    click('选择可见')
    with edit.expect_download() as event:
        click('导出所选 JSON')
    data=event.value.path().read_text()
    nav('数据导入')
    field('raw',data)
    click('预检数据')
    expect(edit.locator('#preview')).to_contain_text('共 2 项 · 可新增 0 项')
    nav('金标集')
    expect(main).to_contain_text('草稿成员 · 2 题')
    edit.screenshot(path=CONTROL / 'target/acceptance-draft.png')
    print('PASS: 空库双会话，先建金标集，手工和 JSONL 定向加入，下载两题再导入零新增',flush=True)
    nav('用例库')
    # 将操作限定在指定题目所在行，避免相邻修订的同名按钮被误点。
    def row(name,action):
        main.locator('tr').filter(has_text=name).get_by_role('button',name=action,exact=True).click()
    # 在独立审核页面刷新并提交审核意见，再等待弹窗关闭。
    def review(action):
        click('刷新',audit)
        click('审核',audit)
        field('reason','根据政策第七条复核',audit)
        click(action,audit)
        expect(audit.locator('dialog')).not_to_be_visible()
    row('保修政策','运行')
    click('确认运行 1 次')
    finished()
    click('归因 / 回原单')
    field('owner','业务质检')
    field('cause','保修期限缺失')
    click('记录并查看问题单')
    click('送审')
    click('确认送审')
    expect(main).to_contain_text('待审核')
    review('退回')
    nav('用例库')
    expect(main).to_contain_text('已退回')
    row('保修政策','修订')
    field('basis','售后政策第七条')
    click('保存并送审')
    expect(main.locator('h1')).to_have_text('金标审核')
    review('审核通过')
    click('批准换版',audit)
    field('changeReason','更正依据，保留原问题与文本标准',audit)
    click('确认换版并要求复验',audit)
    expect(audit.locator('main')).to_contain_text('已换至 r2')
    nav('Bad Case 归因')
    expect(main).to_contain_text('换版待复验')
    nav('用例库')
    row('你好','送审')
    click('确认送审')
    expect(main).to_contain_text('待审核')
    review('审核通过')
    nav('金标集')
    expect(main).to_contain_text('r2')
    click('冻结版本')
    click('成员与选测')
    edit.locator('dialog input[name=subset]').last.check()
    click('选测（探索）')
    click('确认运行 1 次')
    finished()
    expect(main).to_contain_text('版本选测')
    nav('金标集')
    click('运行全部已审 2 题')
    click('确认运行 2 次')
    finished()
    expect(main).to_contain_text('全部有效已审')
    print('PASS: 退回 r1 → 另存并审批 r2 → 批准替代 → 草稿冻结、版本选测和全部已审',flush=True)
    nav('Bad Case 归因')
    # 已审全量真实失败也应进入原单。换版动作只更新标准，无法抵消失败。
    expect(main).to_contain_text('待继续修复')
    expect(main).to_contain_text('失败记录 · 2 次')
    stub.fixed=True
    click('按原标准复验')
    field('fix','fixture-patch')
    click('运行修复复验')
    finished()
    nav('Bad Case 归因')
    click('沉淀并全量回归')
    click('冻结并运行全量')
    finished()
    expect(main).to_contain_text('待人工复核')
    audit.goto(edit.url)
    click('独立复核报告',audit)
    field('opinion','核对时有新批次',audit)
    stub.fixed=False
    click('整批重跑')
    click('确认运行 1 次')
    finished()
    expect(main).to_contain_text('阻断 · 存在失败')
    with audit.expect_response('**/workflow/report-reviews') as response:
        click('转待观察',audit)
    assert response.value.status==409
    expect(audit.locator('#alert')).to_contain_text('仅允许复核')
    audit.screenshot(path=CONTROL / 'target/acceptance-stale.png')
    click('单项复测')
    click('确认运行 1 次')
    finished()
    nav('Bad Case 归因')
    expect(main).to_contain_text('待继续修复')
    expect(main).to_contain_text('失败记录 · 4 次')
    edit.screenshot(path=CONTROL / 'target/acceptance-reopen.png')
    stub.fixed=True
    click('按原标准复验')
    field('fix','fixture-patch-2')
    click('运行修复复验')
    finished()
    nav('Bad Case 归因')
    click('沉淀并全量回归')
    click('冻结并运行全量')
    finished()
    expect(main).to_contain_text('待人工复核')
    audit.goto(edit.url)
    click('独立复核报告',audit)
    field('opinion','已核对修复与全量结果，待观察',audit)
    click('转待观察',audit)
    expect(audit.locator('main')).to_contain_text('待观察')
    with audit.expect_download() as event:
        click('导出报告',audit)
    report=json.loads(event.value.path().read_text())
    verify_report(report)
    from datetime import datetime
    dt=lambda s: datetime.fromisoformat(s.replace('Z','+00:00'))
    assert 0 <= (dt(report['opinion']['created'])-dt(report['detail']['run']['created'])).total_seconds() < 120
    nav('Bad Case 归因')
    expect(main).to_contain_text('待观察')
    edit.screenshot(path=CONTROL / 'target/acceptance-observe.png',full_page=True)
    nav('回归测试集')
    click('按保护清单建集')
    expect(edit.locator('dialog input[name=member]:checked')).to_have_count(1)
    assert not errors,errors
    print('PASS: 首次回归、审核旧页保留、编辑重跑失败、旧页 409、单项复测、原单共四次失败、再次复验全量复核待观察、导出时差核验',flush=True)
