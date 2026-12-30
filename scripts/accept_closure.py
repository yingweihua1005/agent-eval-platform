"""跨阶段真实验收。业务失败从双版本报告转入问题、复现、正式复验和独立复核。"""
import argparse
from playwright.sync_api import sync_playwright, expect
from live_support import *
from accept_versions import finished
from recompute_duel import verify_duel


def submit(page, suffix, label, name):
    """保存实际提交结果。任何非成功响应都应暂停流程。"""
    with page.expect_response(lambda r:r.request.method=='POST' and r.url.endswith(suffix),timeout=60000) as res:
        click(page,label)
    if not res.value.ok:
        raise RuntimeError(res.value.status,res.value.text()[:180])
    return save(name,res.value.json())


def issue():
    """按首次创建编号定位问题，不能误取其他问题的步骤。"""
    return next(x for x in api('workflow/issues') if x['id']==read('issue'))


def replay(page, source):
    """按失败的确切试次复现。新位置必须绑定原位置，且不允许切到默认靶场。"""
    page.goto(ORIGIN+'/#issues/'+read('issue'))
    click(page,'原报告与单项复测')
    click(page,'原版本单项复测')
    expect(page.locator('dialog')).to_contain_text(source['job']['request']['baseline'])
    shot(page,'original')
    receipt = submit(page,'/runs','确认运行 1 次','replay')
    report = done(receipt['runId'])
    assert report['counts'].get('FAIL')==1
    assert report['slots'][0]['parent']==source['matches'][0]['before']
    # 第二次复现以第一次为直接父试次，仍须属于原探索分支。
    t = report['detail']['trials'][0]
    rid = save('again',run([t['item']],sourceTrials=[t['id']],parentId=receipt['runId'],
                            versionId=source['job']['request']['baseline']))
    again = done(rid)
    assert again['slots'][0]['parent']==t['id'] and again['slots'][0]['root']==report['slots'][0]['root']
    assert again['counts'].get('FAIL')==1
    assert len(save('events',issue())['events'])==3


def repeat(source, changed):
    """实际重跑。变更范围时只对相同用例、同序号的位置继承，原样重跑时全部继承。"""
    parent = source['job']
    q = dict(parent['request'],parentId=parent['id'])
    if changed:
        q.update(snapshotId=read('toolset')['id'],repeats=2,title='工具专项 · 原位置与新增位置')
    pre = api('duels/plan',q)
    name = 'derived' if changed else 'repeat'
    save(name+'-preview',pre)
    op = str(uuid.uuid4())
    body = dict(request=q,digest=pre['digest'])
    job = api('duels',body,key=op)
    assert api('duels',body,key=op,peer=True)['id']==job['id']
    result = save(name,finished(job))
    print(name,verify_duel(result),flush=True)
    for side in ['left','right']:
        slots = result[side]['slots']
        assert slots[0]['parent']==source[side]['detail']['trials'][0]['id']
        assert slots[1]['parent']==(None if changed else source[side]['detail']['trials'][1]['id'])
    return result


def verify_fix(page):
    """原配置必须被拒绝。修复候选完整复验通过后才合并全部回归保护项。"""
    q = read('job')['request']
    path = '/workflow/issues/'+read('issue')+'/'
    page.goto(ORIGIN+'/#issues/'+read('issue'))
    for step in ['确认问题','开始修复','提交复验']:
        click(page,step)
        page.fill('#issueNote',step+'，核对候选主助手工具清单及执行回执')
        if step=='提交复验':
            page.fill('#issueFix','候选主助手启用真实求和工具，验证参数与返回值')
        with page.expect_response(lambda r:r.url.endswith('/actions')) as res:
            page.locator('#modal [data-act="biz-update"]').click()
        assert res.value.status==200
    click(page,'按原标准复验')
    page.fill('#fix','候选主助手启用真实求和工具，验证参数与返回值')
    page.select_option('#fixVersion',q['baseline'])
    with page.expect_response(lambda r:r.url.endswith('/verify')) as res:
        click(page,'运行修复复验')
    assert res.value.status==409
    save('rejected',res.value.json())
    page.select_option('#fixVersion',q['candidate'])
    shot(page,'fix')
    check = done(submit(page,path+'verify','运行修复复验','fix')['runId'])
    assert check['counts']=={'PASS':1}
    page.goto(ORIGIN+'/#issues/'+read('issue'))
    click(page,'加入回归测试集并全量验证')
    shot(page,'merge')
    full = done(submit(page,path+'regress','保存回归测试集版本并运行全量','full')['runId'])
    for r in [check,full]:
        plan = r['detail']['run']['plan']
        assert plan['agentPort']==int(os.environ['AQP_CANDIDATE_PORT']) and plan['request']['versionId']==q['candidate']
    return full


def approve(browser, full):
    """独立账号授权只到待观察，禁止替代生产观察和结案。"""
    page = login(browser,'report/'+full['detail']['run']['id'],True)
    click(page,'独立复核报告')
    page.fill('#opinion','仅核对本机隔离验收，不授权生产发布。')
    with page.expect_response(lambda r:r.url.endswith('report-reviews')) as res:
        click(page,'转待观察')
    assert res.value.status==200
    page.goto(ORIGIN+'/#issues/'+read('issue'))
    expect(page.locator('main')).to_contain_text('待观察')
    shot(page,'observed')
    save('observed',issue())


def recheck(page):
    """只有操作人明确要求时才能重核失败的全量，旧结论和旧证据必须保留。"""
    if (OUT/'second-full.json').exists() or issue()['state']!='其他保护项阻断':
        raise ValueError('未处于本轮允许再次核对的状态')
    page.goto(ORIGIN+'/#issues/'+read('issue'))
    click(page,'重新核对全量回归')
    receipt = submit(page,'/regress','保存回归测试集版本并运行全量','second-full')
    report = done(receipt['runId'])
    previous = read(read('full')['runId'])
    # 只复核同一候选与同一组合的保护项，报告编号可以不同。
    left,right = [x['detail']['run']['plan']['request']['items'] for x in (previous,report)]
    # 全量合并的冻结顺序可能改变。逐题按唯一用例及修订校验，另记顺序差异，不能按位置比较。
    assert sorted(left,key=lambda i:i['caseId'])==sorted(right,key=lambda i:i['caseId'])
    save('order-changed',left!=right)
    for k in ('versionId','repeats'):
        assert report['detail']['run']['plan']['request'][k]==previous['detail']['run']['plan']['request'][k]
    return report


def main():
    """验证真实业务失败后才能建单。异常和无法判定的样本不得强行转正。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--recheck',action='store_true',help='保留上次全量阻断，按原范围再次核对一次')
    args = parser.parse_args()
    if not args.recheck and (OUT/'issue.json').exists():
        raise ValueError('本轮已建单，请查看当前问题步骤')
    pair = read('pair')
    assert pair['matches'][0]['change']=='恢复'
    with sync_playwright() as p:
        browser = p.chromium.launch(channel='chrome',headless=True)
        page = login(browser,'duels/'+pair['job']['id'])
        if args.recheck:
            full = recheck(page)
            derived = read('derived')
        else:
            click(page,'并排查看')
            click(page,'原报告与失败归因')
            click(page,'登记或查看问题')
            page.select_option('#owner','evaluator')
            page.fill('#cause','基线未向主助手提供求和工具，缺少原始调用回执')
            submit(page,'/workflow/issues','记录并查看问题单','issue')
            expect(page.locator('main')).to_contain_text('原报告与单项复测')
            replay(page,pair)
            derived = repeat(pair,True)
            save('after-derived',issue())
            full = verify_fix(page)
        if not full['reviewable'] or full['counts']!={'PASS':3}:
            save('blocked',issue())
            raise RuntimeError('已保留阻断，请检查原始判据和真实回执，禁止自动放行')
        approve(browser,full)
        repeat(derived,False)
        final = save('after-repeat',issue())
        assert final['state']=='待观察'
        print(final['state'],len(final['events']),flush=True)
        browser.close()


if __name__=='__main__':
    main()
