"""第二阶段真实双版本验收。仅连接明确指定的本机靶场。"""
from playwright.sync_api import sync_playwright, expect
from live_support import *
from recompute_duel import verify_duel
from check_access import login as login_member
from getpass import getpass


def register(page):
    """从页面登记并冻结两个真实实例，核对授权端口和版本差异。"""
    ports = [int(os.environ[k]) for k in ('AQP_AGENT_PORT','AQP_CANDIDATE_PORT')]
    if ports[0]==ports[1] or api('duels')['targets']:
        raise ValueError('需要两个不同端口和空的目标目录')
    for port,name,note in zip(ports,['客服基线','工具增强'],['主助手不直接使用求和工具','仅增加主助手真实求和工具']):
        click(page,'＋ 登记目标')
        page.fill('#dvName',name)
        page.select_option('#dvPort',str(port))
        click(page,'检测并登记')
        expect(page.locator('dialog')).not_to_be_visible()
        page.locator('main tr').filter(has_text=name).get_by_text('检测并保存版本',exact=True).first.click()
        page.fill('#dvVersion',name+'版')
        page.fill('#dvNote',note)
        click(page,'保存固定版本')
        expect(page.locator('dialog')).not_to_be_visible()
        expect(page.locator('main')).to_contain_text(name+'版')
    shot(page,'targets')
    catalog = save('catalog',api('duels'))
    base,candidate = [next(v for v in catalog['versions'] if v['port']==p) for p in ports]
    diff = save('diff',api('duels/differences?baseline='+base['id']+'&candidate='+candidate['id']))
    if [d['field'] for d in diff]!=['mainTools'] or 'mcp-test-server__sum_amounts' not in diff[0]['after']:
        raise ValueError('需要主助手工具范围为唯一差异，且候选必须具备求和工具')
    return base,candidate


def tool_case():
    """使用本轮真实裁判的两条用量与实际工具回执验证参数、工具选择、结果三项。"""
    report = read(read('initial'))
    bills = [x['result']['review']['billing'] for x in report['detail']['trials']]
    a,b = [sum(bill[k] for k in ('input','output')) for bill in bills]
    spec = dict(question=f'请实际调用 sum_amounts 工具核算本次两个评审的 Token 合计。按顺序传 a={a} 和 b={b}。直接给我计算结果。',
                must=[],forbid=[],criteria=dict(mode='ALL',rules=[],tool='mcp-test-server__sum_amounts',
                parameters=dict(a=str(a),b=str(b)),outcome=str(a+b),limits=dict(M10=100,M11=100,M12=100)),
                context=dict(tags='工具,entity=judge',basis='独立工作台首批两个真实裁判请求的 Token 用量'))
    item = save('tool',api('cases',dict(revision=0,spec=spec)))
    ref = {k:item[k] for k in ('caseId','revision')}
    for op in ['SUBMIT','APPROVE']:
        api('workflow/reviews',dict(ref=ref,action=op,remark='核对本轮两份账单及真实工具参数'),reviewer=op=='APPROVE')
    save('toolset',group([item],'DATA','求和工具专项'))
    return save('suite',group([item]+read('reg')['items'],'DATA','工具与客服综合对照'))


def finished(job):
    """只使用两个真实终态，取消与完成分别处理。"""
    def fetch():
        """同时读取两侧的一致快照。"""
        result = api('duels/'+job['id'])
        if all(result['job'][k] in ('DONE','CANCELLED') for k in ['baseState','nextState']):
            return result
    return wait_for(fetch)


def compare(page,base,candidate,suite):
    """先验证缺少工具判据的题集，再跑全量。记录关窗后的自动刷新和真实下载。"""
    page.goto(ORIGIN+'/#duels')
    page.fill('#dvTitle','独立工程 · 工具范围对照')
    page.select_option('#dvBase',base['id'])
    page.select_option('#dvNext',candidate['id'])
    for snap in [read('reg'),suite]:
        page.select_option('#dvSuite',snap['id'])
        click(page,'核对版本差异 →')
        page.check('input[name=factor][value=mainTools]')
        with page.expect_response(lambda r:r.url.endswith('/duels/plan')) as res:
            click(page,'运行前检查两侧计划')
        preview = save('preview-'+snap['id'],res.value.json())
        if snap['id']!=suite['id']:
            assert not preview['coverage']['sufficient']
            expect(page.locator('dialog')).to_contain_text('M10 缺少')
            shot(page,'missing')
            click(page,'关闭 ×')
        else:
            assert preview['coverage']['sufficient']
    shot(page,'confirm')
    with page.expect_response(lambda r:r.url.endswith('/aqp/v1/duels') and r.request.method=='POST') as res:
        click(page,'确认运行 6 次')
    response = res.value
    job = save('job',response.json())
    request = save('submission',response.request.post_data_json)
    assert api('duels',request,peer=True,key=job['id'])['id']==job['id']
    api('duels',request,reviewer=True,expected=403)
    path = 'duels/'+job['id']
    hits = []
    page.on('response',lambda r:hits.append(time.time()) if r.url.endswith(path) else None)
    expect(page.get_by_text('取消两侧运行',exact=True)).to_be_visible()
    click(page,'并排查看')
    click(page,'关闭 ×')
    page.wait_for_timeout(3200)
    click(page,'并排查看')
    page.keyboard.press('Escape')
    shot(page,'progress')
    result = save('pair',finished(job))
    expect(page.get_by_text('导出对比报告',exact=True)).to_be_visible(timeout=15000)
    save('refresh',hits)
    shot(page,'pair')
    with page.expect_download() as download:
        click(page,'导出对比报告')
    download.value.save_as(OUT/'download.json')
    assert read('download')['matches']==result['matches']
    print(verify_duel(result),len(hits),flush=True)
    assert save('after',api('workflow'))['candidate']==read('pre-duel')['candidate']


if __name__=='__main__':
    if (OUT/'job.json').exists() or api('duels')['targets']:
        raise ValueError('本轮已登记目标，禁止重复建单')
    save('pre-duel',api('workflow'))
    with sync_playwright() as p:
        browser = p.chromium.launch(channel='chrome',headless=True)
        # 登记目标需管理员权限，随后恢复普通评测身份，不扩大发起批次的权限。
        manager = login_member(browser,os.environ.get('AQP_ADMIN_USER','admin'),getpass('登记目标的管理员密码：'),'targets')
        base,candidate = register(manager)
        manager.context.close()
        page = login(browser,'targets')
        compare(page,base,candidate,tool_case())
        browser.close()
