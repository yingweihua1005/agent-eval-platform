"""只读走查已启动的本机工作台。沿用 live_support 的账号和端口，不发起任何评测。"""
import json
import os

from playwright.sync_api import expect, sync_playwright
from live_support import ORIGIN, api, login

# 顺序刻意覆盖一级和二级导航之间的切换，检查可见标题以防旧页面残留。
GROUPS = {
    'home': {'home':'质量概览'},
    'bank': {'bank':'用例库','review':'标准答案审核','DATA':'评测集','GOLD':'金标集','REGRESSION':'回归测试集','import':'数据导入'},
    'test': {'test':'快速测试','run':'批量评测','duels':'版本对比','records':'运行记录'},
    'basecase': {'basecase':'基础业务回归','badcase':'历史问题回归','fullcase':'全量回归'},
    'quality': {'quality':'质检记录','human':'人工质检'},
    'business': {'business':'业务实验','experiment':'A/B 配置','baseline':'检索参数'},
    'history': {'history':'评测报告','trends':'质量趋势','retrieval':'检索评测','release':'发布决策'},
    'issues': {'issues':'问题库（Bad Case）','repairs':'问题修复','verification':'修复复验'},
    'targets': {'targets':'被测 Agent','judge':'评分配置与复核','ops':'运行监控','audit':'操作记录'},
}
PAGES = {path:title for group in GROUPS.values() for path,title in group.items()}


def check_project_links():
    """从原库目录打开已有候选和配对报告，当前目标变化不应使同项目链接返回拒绝或不存在。"""
    candidate = api('workflow')['candidate']
    if candidate:
        assert api('workflow/reports/'+candidate)['detail']['run']['id'] == candidate
    jobs = api('duels')['jobs']
    if jobs:
        job = jobs[0]
        assert api('duels/'+job['id'], reviewer=True)['job']['id'] == job['id']
    for reviewer in (True, False):
        api('management/settings', reviewer=reviewer, expected=403)
        api('quality/links/00000000-0000-0000-0000-000000000000', reviewer=reviewer)
    api('runs/plan', {}, reviewer=True, expected=403)


def check_login_navigation(browser):
    """直接登录系统管理，检查两个角色的首屏、搜索和原先消失的子菜单。"""
    for reviewer in (False, True):
        page = login(browser, 'targets', reviewer=reviewer)
        try:
            expect(page.locator('#side a')).to_have_count(len(GROUPS))
            expect(page.locator('main h1:visible')).to_have_text('被测 Agent')
            page.locator('[data-act=find]').click()
            page.fill('#lookup', '修复复验')
            page.locator('#found [data-id=verification]').click()
            expect(page.locator('main h1:visible')).to_have_text('修复复验')
            page.goto(ORIGIN+'/#experiment')
            expect(page.locator('main h1:visible')).to_have_text('A/B 配置')
            expect(page.locator('#side [data-id=import]')).to_have_count(0 if reviewer else 1)
        finally:
            page.close()


def current_versions():
    """用服务端签名探测核对选择器，要求已启用且授权的实例处于可连接状态。"""
    catalog = api('duels')
    live = {t['id']: api('duels/targets/'+t['id']+'/probe')['manifest']
            for t in catalog['targets'] if t['enabled'] and t['port'] in catalog['ports']}
    return {v['id']:v['targetId'] for v in catalog['versions']
            if v['manifest']==live.get(v['targetId'])}


def check_history(page):
    """按真实数据量覆盖空列表、跨页返回、批次精确查询及按天查看报告，不创建批次。"""
    page.goto(ORIGIN+'/#history')
    panel = page.locator('.batch-list')
    expect(panel).to_be_visible()
    if panel.locator('[data-act=list-page]').count():
        panel.locator('[data-act=list-page]').first.click()
        expect(panel).to_contain_text('第 2 /')
        page.reload()
        expect(panel).to_contain_text('第 2 /')
    reports = panel.locator('[data-act=report]')
    if reports.count():
        run = reports.first.get_attribute('data-id')
        label = panel.locator('.row span').last.inner_text()
        reports.first.click()
        expect(page.locator('#trialDetails')).to_be_visible()
        page.go_back()
        expect(panel).to_contain_text(label)
        page.fill('#batchQ', run)
        page.press('#batchQ','Enter')
        expect(panel).to_contain_text('共 1 批')
        expect(panel.locator('tbody tr')).to_have_count(1)
        expect(reports.first).to_have_attribute('data-id',run)
    else:
        expect(panel).to_contain_text('暂无匹配')
    page.goto(ORIGIN+'/#trends')
    expect(page.locator('main h1')).to_have_text('质量趋势')
    days = panel.locator('[data-act=list-day]')
    if days.count():
        day = days.first.get_attribute('data-id')
        days.first.click()
        expect(page.locator('main h1')).to_have_text('评测报告')
        expect(page.locator('#batchFrom')).to_have_value(day)
        expect(page.locator('#batchEnd')).to_have_value(day)
        expect(page.locator('#batchStatus')).to_have_value('DONE')


def check_start(page):
    """从首页按任务进入快测，确认示例只填表，取消再次填入时不覆盖手工内容。"""
    # 关闭后立即刷新，验证本机记忆的偏好不依赖异步界面事件。
    page.locator('#coach .start-panel summary').click()
    page.reload()
    expect(page.locator('#coach .start-panel:not([open])')).to_be_visible()
    page.locator('#coach .start-panel summary').click()
    page.locator('#coach .start-lead a').click()
    expect(page.locator('#coach .how-content')).to_be_visible()
    expect(page.locator('#fillQuote')).to_be_enabled()
    writes = []
    # 登录已结束，只检查填表示例期间是否意外提交评测或修改用例。
    def observe(request):
        """仅记录有副作用的请求地址，不读取账号、口令或问答正文。"""
        if request.method == 'POST':
            writes.append(request.url)

    page.on('request', observe)
    try:
        page.locator('#fillQuote').click()
        expect(page.locator('#must')).to_have_value('284')
        expect(page.locator('#forbid')).to_have_value('300')
        expect(page.locator('#repeats')).to_have_value('1')
        page.locator('#question').fill('保留我的未保存问题')
        page.once('dialog', lambda dialog: dialog.dismiss())
        page.locator('#fillQuote').click()
        expect(page.locator('#question')).to_have_value('保留我的未保存问题')
        assert not writes, writes
    finally:
        page.remove_listener('request', observe)
    page.locator('#helpIndex').click()
    expect(page.locator('#guideIndex a')).to_have_count(len(PAGES))
    page.locator('#guideIndex input').fill('报价')
    page.locator('#guideIndex a[href="#bank"]').click()
    expect(page.locator('#coach .how-content')).to_contain_text('安装报价题')


def missing_evidence(items, capabilities):
    """只对已探测到的单轮签名目标检查缺证分支，未知目标仍须正常预检。"""
    # 仅对实测清单断言缺项。清单扩展后要先核对新证据，不能把其他错误误判为预期拒绝。
    if capabilities != {'SINGLE_TURN','SIGNED_RESULT','TRIAL_LOOKUP','GUARD_DECISION','ROUTE_ACTION','USAGE'}:
        return None
    for index, item in enumerate(items, 1):
        spec = item['spec']
        criteria = spec.get('criteria') or {}
        if (spec.get('gold') or {}).get('requireEvidence'):
            return index, '举证'
        if criteria.get('documents'):
            return index, '文档检索排名'
        if criteria.get('calls'):
            return index, '工具调用与参数'
        if criteria.get('outcome'):
            return index, '业务终态'
    return None


def check_regression(browser):
    """对真实项目逐个预检三类回归，核对修订、权限和范围冲突。只读报告，不提交运行。"""
    page = login(browser, 'home')
    reviewer = login(browser, 'home', reviewer=True)
    workflow = api('workflow')
    tickets = api('workflow/issues')
    port = api('target')['agentPort']
    target = next((t for t in api('duels')['targets'] if t['port']==port and t['enabled']), None)
    live = api('duels/targets/'+target['id']+'/probe') if target else None
    capabilities = set(json.loads(live['manifest']).get('capabilities', [])) if live else set()
    # 无论历史回归题是否需要额外证据，都必须通过实际单题和多题预检。
    cases = [dict(caseId=None, revision=0, spec=dict(question=q, must=['客服'], forbid=[]))
             for q in ('怎么联系平台客服？', '如何向客服咨询售后？')]
    for size in (1, 2):
        preview = api('runs/plan', dict(items=cases[:size], repeats=1, sourceTrials=[]))
        assert preview['total']==size and preview['plan']['agentPort']==port

    def revision(item):
        """用题号与修订共同识别必测项，防止只按数量断言。"""
        return item['caseId'], item['revision']

    protected = {revision(i) for i in workflow['protection']}
    linked = {revision(i) for t in tickets for i in t['items']}
    snapshots = {v['snapshot']['id']:v['snapshot']['items'] for g in workflow['groups']
                 if g['draft']['kind']=='REGRESSION' for v in g['versions']
                 if {revision(i) for i in v['snapshot']['items']}==protected}
    requests = []
    page.on('request', lambda r: requests.append(r.url) if r.method=='POST' else None)
    for route, selection, scope in [('basecase','BASE_CASE',protected-linked),
                                    ('badcase','BAD_CASE',protected & linked),
                                    ('fullcase','FULL_REGRESSION',protected)]:
        for p in (page, reviewer):
            if route=='basecase':
                p.locator('#side a[href="#basecase"]').click()
            else:
                p.locator(f'#side [data-id="{route}"]').click()
            expect(p.locator('#page h1')).to_have_text(PAGES[route])
            expect(p.locator('#tabs, .reg-counts a, .reg-links')).to_have_count(0)
            expect(p.locator('.reg-items tbody tr')).to_have_count(len(scope))
        expect(reviewer.locator('#runVersion, [data-act=reg-plan]')).to_have_count(0)
        button = page.locator('[data-act=reg-plan]')
        if not button.count():
            # 空范围、过期修订或缺少完整快照均应给出可继续处理的入口。
            expect(page.locator('.next-action')).to_be_visible()
            states = {revision(c['item']):c['state'] for c in workflow['cases']}
            assert not scope or (route=='fullcase' and not snapshots) or any(states[k]!='APPROVED' for k in scope)
            continue
        with page.expect_response('**/runs/plan') as response:
            button.click()
        result = response.value
        body = result.request.post_data_json
        assert body['selection']==selection and {revision(i) for i in body['items']}==scope
        if route=='fullcase':
            assert snapshots[body['snapshotId']]==body['items']
        else:
            assert body['snapshotId'] is None
        blocked = missing_evidence(body['items'], capabilities)
        if blocked:
            index, reason = blocked
            assert result.status==422, (route, result.status)
            message = result.json()['message']
            assert message.startswith(f'第{index}题') and reason in message, message
            expect(page.locator('#msg')).to_have_text(message)
            expect(page.locator('#modal')).not_to_be_visible()
        else:
            assert result.status==200 and result.json()['total']==len(scope)
            expect(page.locator('#modal h3').first).to_contain_text(PAGES[route])
            expect(page.locator('#modal [data-act=submit]')).to_have_text(f'确认运行 {len(scope)} 次')
            page.locator('#modal [data-act=close]').first.click()
        # 只向预检接口提交错误范围。分类对调或全量缺少绑定快照时必须拒绝。
        wrong = dict(body, snapshotId=None) if route=='fullcase' else dict(body, selection='BAD_CASE' if route=='basecase' else 'BASE_CASE')
        api('runs/plan', wrong, expected=409)
        if len(scope)>1:
            api('runs/plan', dict(body,items=body['items'][:-1]), expected=409)
        print(PAGES[route], len(scope), '题，', message if blocked else '预检通过', '，错误范围拦截和只读权限通过')
    assert all(url.endswith('/runs/plan') for url in requests)


def check(browser):
    """点击实际菜单，验证版本过滤、窄屏导航、旧链接定位和审核员权限。"""
    page = login(browser, 'home')
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    expect(page.locator('#side a')).to_have_count(len(GROUPS))
    current = current_versions()
    check_start(page)
    for path, title in PAGES.items():
        if path in GROUPS:
            page.locator(f'#side a[href="#{path}"]').click()
        else:
            page.locator(f'#side [data-id="{path}"]').click()
        expect(page.locator('main h1:visible')).to_have_text(title, timeout=15000)
        # 逐页展开实际操作示例，下一步必须在当前角色可访问的页面内。
        lesson = page.locator('#coach .how-to')
        expect(lesson.locator('summary span')).not_to_be_empty()
        lesson.locator('summary').click()
        expect(lesson.locator('ol')).to_be_visible()
        expect(lesson.locator('li')).to_have_count(3)
        assert lesson.locator('.how-next a').get_attribute('href')[1:] in PAGES
        lesson.locator('summary').click()
        assert page.evaluate('document.body.scrollWidth <= innerWidth'), path
        if path == 'bank':
            # 直接打开新增表单，确认当前评测员能选择真实项目成员和维护判据，关闭时不产生新草稿。
            expect(page.locator('[data-act=biz-categories]').first).to_be_visible()
            page.locator('main [data-act=edit][data-id=""]').first.click()
            expect(page.locator('#bizOwner')).to_have_value(page.locator('#user').get_attribute('data-actor'))
            expect(page.locator('#bizCalls')).to_have_count(1)
            # 只覆盖不可提交的表单状态，核对送审错误分别指出业务依据和判分规则。
            page.locator('#q').fill('主件 238 元，配件 46 元，合计多少钱？')
            expect(page.locator('#basisHelp')).to_contain_text('238 + 46 = 284')
            page.locator('[data-act=send]').click()
            expect(page.locator('#alert')).to_contain_text('请填写业务依据')
            expect(page.locator('#alert')).to_contain_text('判分规则')
            page.locator('#basis').fill('安装总价等于主件费加配件费')
            page.locator('[data-act=send]').click()
            expect(page.locator('#alert')).not_to_contain_text('请填写业务依据')
            expect(page.locator('#alert')).to_contain_text('判分规则')
            page.locator('#basis').fill('')
            page.locator('#modal #must').fill('284')
            page.locator('[data-act=send]').click()
            expect(page.locator('#alert')).to_contain_text('请填写业务依据')
            expect(page.locator('#alert')).not_to_contain_text('判分规则')
            page.locator('#modal [data-act=close]').first.click()
        if path in ('GOLD','REGRESSION'):
            # 用真实新建表单核对集合名称和默认类型，仅关闭弹窗，不保存草稿。
            page.get_by_role('button',name='＋ 新建'+title,exact=True).click()
            expect(page.locator('#kind')).to_have_value(path)
            expect(page.locator('#kind option')).to_have_text(['评测集','金标集','回归测试集'])
            expect(page.locator('#modal')).to_contain_text('金标集和回归测试集需全部审核通过')
            page.locator('#modal [data-act=close]').first.click()
        if path == 'judge':
            expect(page.locator('#main')).to_contain_text('评分校准')
            expect(page.locator('[data-act=biz-policy]')).to_have_count(0)
        if path == 'run':
            options = page.locator('#runVersion option').evaluate_all('xs=>xs.map(x=>x.value)')
            assert set(options)=={'', *current}
        if path == 'duels' and page.locator('#dvBase').count():
            base, candidate = (page.input_value(key) for key in ('#dvBase','#dvNext'))
            assert current[base] != current[candidate]
    check_history(page)
    page.goto(ORIGIN+'/studio.html#bank')
    expect(page).to_have_url(ORIGIN+'/#bank')
    page.set_viewport_size({'width':390,'height':844})
    page.locator('#menu').click()
    page.locator('#side a[href="#test"]').click()
    expect(page.locator('#fillQuote')).to_be_visible()
    expect(page.locator('#library #all')).to_have_count(1)
    page.locator('#coach .how-to summary').click()
    expect(page.locator('#coach .how-content')).to_be_visible()
    page.locator('#helpIndex').click()
    expect(page.locator('#guideIndex')).to_be_visible()
    assert page.evaluate('document.body.scrollWidth <= innerWidth')
    page.keyboard.press('Escape')
    page.locator('#menu').click()
    page.locator('#side [data-id="duels"]').click()
    expect(page.locator('main h1:visible')).to_have_text('版本对比')
    assert page.evaluate('document.body.scrollWidth <= innerWidth')
    reviewer = login(browser, 'human', reviewer=True)
    expect(reviewer.locator('main h1:visible')).to_have_text('人工质检')
    expect(reviewer.locator('[data-act=handoff]')).to_have_count(0)
    reviewer.locator('#helpIndex').click()
    for hidden in ('management','import','test','records','run'):
        expect(reviewer.locator(f'#guideIndex a[href="#{hidden}"]')).to_have_count(0)
    reviewer.keyboard.press('Escape')
    reviewer.goto(ORIGIN+'/#run')
    expect(reviewer.locator('main h1:visible')).to_have_text('标准答案审核')
    assert not errors, errors
    print(f'导航 {len(PAGES)} 页、当前版本 {len(current)} 个、历史与趋势、旧链接、移动端和审核员权限通过')


if __name__ == '__main__':
    with sync_playwright() as pw:
        instance = pw.chromium.launch(channel=os.environ.get('AQP_BROWSER_CHANNEL'),headless=True)
        try:
            check_project_links()
            check_login_navigation(instance)
            check(instance)
            check_regression(instance)
        finally:
            instance.close()
