"""在本轮真实报告上核对权限、诊断、取消、指标和原答重判。"""
from live_support import *
from accept_versions import finished
from playwright.sync_api import sync_playwright, expect
from recompute_duel import verify_duel


def checks():
    """仅对已登记的本次两版做业务校验，不停用运行中的靶场。"""
    job = read('job')
    request = job['request']
    version = next(v for v in read('catalog')['versions'] if v['id']==request['candidate'])
    endpoint = 'duels/targets/'+version['targetId']
    probe = api(endpoint+'/probe')
    errors = {}
    errors['duplicate'] = api(endpoint+'/versions',dict(label=version['label'],note=version['note'],
        digest=probe['digest'],generation=probe['target']['generation']),expected=409)
    errors['missing'] = api('duels/plan',dict(request,variables=['model']),expected=409)
    errors['same'] = api('duels/plan',dict(request,baseline=request['candidate']),expected=422)
    original = read('submission')
    errors['idempotency'] = api('duels',dict(original,request=dict(request,title='跨实例冲突')),
                                peer=True,key=job['id'],expected=409)
    save('negative',errors)
    save('strict',api('runs/'+job['nextRun']+'/comparison?baseline='+job['baseRun']))


def diagnostics(browser):
    """在两端实际原报告打开证据。跨入口按试次定位，不能跳到另一侧。"""
    z = read('pair')
    links = {}
    for side,k in [('left','baseRun'),('right','nextRun')]:
        rid = z['job'][k]
        row = z[side]['detail']['trials'][0]
        page = login(browser,'report/'+rid)
        click(page,'判定依据与执行详情')
        link = page.locator('dialog a[href*="monitor.html"]')
        expect(link).to_have_count(1)
        links[side] = link.get_attribute('href')
        assert links[side].startswith('http://127.0.0.1:'+str(z[side]['detail']['run']['plan']['agentPort'])+'/')
        assert row['result']['trace']['turnId'] in links[side]
        shot(page,'diagnostic-'+side)
        page.goto(ORIGIN+'/#run/'+rid,wait_until='networkidle')
        page.locator('[data-show]').first.click()
        entry = page.get_by_text('双版本分析与重跑',exact=True)
        assert entry.get_attribute('href').endswith('/'+row['id'])
        assert not page.locator('#again,#retry').count()
        entry.click()
        expect(page.locator('#dvRows tbody tr')).to_have_count(1)
        shot(page,'locate-'+side)
        click(page,'查看全部位置')
        expect(page.locator('#dvRows tbody tr')).to_have_count(3)
        page.close()
    save('links',links)


def cancel(page):
    """旧批次入口取消双侧。保留全部在途调用结果和未派发位置。"""
    q = dict(read('job')['request'],title='双侧取消验收',repeats=5,snapshotId=read('toolset')['id'])
    plan = api('duels/plan',q)
    job = save('cancel-job',api('duels',dict(request=q,digest=plan['digest'])))
    page.on('dialog',lambda dlg:dlg.accept())
    page.goto(ORIGIN+'/#run/'+job['baseRun'])
    expect(page.locator('#cancel')).to_contain_text('取消两侧运行')
    with page.expect_response(lambda r:r.url.endswith(':cancel')) as res:
        page.click('#cancel')
    assert res.value.status==200
    save('cancel-time',time.time())
    result = save('cancel',finished(job))
    assert result['job']['baseState']==result['job']['nextState']=='CANCELLED'
    verify_duel(result)


def regrade():
    """使用真实裁判重判第一次金标结果，原文和原结论不变。"""
    rid = read('initial')
    report = read(rid)
    t = report['detail']['trials'][0]
    api('workflow/trials/'+t['id']+'/regrade',{})
    after = save('regrade',api('workflow/reports/'+rid))
    assert after['detail']['trials']==report['detail']['trials'] and after['judgments']
    assert after['judgments'][0]['result']['review']['billing']['requestId']
    measures = api('runs/'+rid+'/metrics')
    assert len(measures)==21 and measures==after['indicators']
    p = 'runs/'+rid+'/metrics/M13/items?limit=1&cursor='
    pages = save('drill',[api(p+str(i)) for i in (0,1)])
    assert [s['items'][0]['trial']['id'] for s in pages]==[t['id'] for t in report['detail']['trials']]


if __name__=='__main__':
    if (OUT/'cancel-job.json').exists():
        raise ValueError('已执行取消专项，禁止重投')
    checks()
    with sync_playwright() as p:
        browser = p.chromium.launch(channel='chrome',headless=True)
        diagnostics(browser)
        page = login(browser,'duels')
        cancel(page)
        browser.close()
    regrade()
