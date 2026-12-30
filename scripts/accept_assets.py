"""第一阶段验收。对空项目执行真实录入、导入、审核、运行和全量回归。"""
from playwright.sync_api import sync_playwright, expect
from live_support import *


def customer_case(index):
    """从本仓随附的原始业务金标提取标准导入字段。"""
    item = json.loads((ROOT/'src/main/resources/customer-gold.json').read_text(encoding='utf-8'))[index]
    g = item['gold']
    return dict(q=item['question'], category=g['category'], need=g['required'], ban=g['prohibited'],
                evidence=str(g['requireEvidence']).lower(), basis=f'原始业务金标第 {index+1} 题', external='customer/'+str(index+1))


def navigate(page, path):
    """从左侧导航进入评测资产。"""
    item=page.locator('#side [data-id="'+path+'"]')
    if not item.is_visible():
        page.locator('#side a[href="#bank"]').click()
    item.click()


def assets(browser):
    """只在空白专用验收库中建立标准，由两个账号分开操作。"""
    if any(OUT.iterdir()):
        raise ValueError('请为本轮选择空的独立证据目录')
    state = api('workflow')
    catalog = api('duels')
    if any(state[k] for k in ('cases','groups','protection')) or any(catalog[k] for k in ('targets','versions','jobs')) or api('runs') or api('workflow/issues'):
        raise ValueError('仅可在全新项目运行，禁止清理旧数据')
    save('empty',state)
    save('empty-catalog',catalog)
    ed,rv = login(browser),login(browser, reviewer=True)
    expect(ed.locator('main')).to_contain_text('还没有用例')
    shot(ed,'empty')
    navigate(ed,'GOLD')
    click(ed,'＋ 新建金标集')
    ed.fill('#title','客服金标 · 独立部署验收')
    click(ed,'保存草稿')
    ed.locator('.set-tools summary').click()
    click(ed,'新增用例')
    x = customer_case(10)
    ed.fill('#q',x['q'])
    ed.fill('#basis',x['basis'])
    ed.locator('dialog summary').first.click()
    ed.fill('#category',x['category'])
    ed.fill('#need','\n'.join(x['need']))
    ed.fill('#ban','\n'.join(x['ban']))
    click(ed,'保存草稿')
    expect(ed.locator('main')).to_contain_text('显示 1 题')
    ed.locator('.set-tools summary').click()
    click(ed,'批量导入')
    raw = json.dumps(customer_case(0),ensure_ascii=False)
    ed.locator('#file').set_input_files(dict(name='customer-gold.jsonl',mimeType='application/json',buffer=raw.encode()))
    expect(ed.locator('#raw')).to_have_value(raw)
    click(ed,'检查导入数据')
    click(ed,'确认导入 1 项')
    expect(ed.locator('main')).to_contain_text('已选 1 题')
    click(ed,'选择可见')
    with ed.expect_download() as event:
        click(ed,'导出所选 JSON')
    text = event.value.path().read_text(encoding='utf-8')
    save('export',json.loads(text))
    navigate(ed,'import')
    ed.fill('#raw',text)
    click(ed,'检查导入数据')
    expect(ed.locator('#preview')).to_contain_text('共 2 项 · 可新增 0 项')
    shot(ed,'deduplicate')
    navigate(ed,'bank')
    for i in [0,10]:
        ed.locator('main tr').filter(has_text=customer_case(i)['q']).get_by_role('button',name='送审',exact=True).click()
        click(ed,'确认送审')
        expect(ed.locator('dialog')).not_to_be_visible()
        click(rv,'刷新')
        click(rv,'审核')
        expect(rv.locator('dialog')).to_contain_text(customer_case(i)['q'])
        rv.fill('#reason','隔离验收核对随附业务金标，仅验证审核权限与流程')
        click(rv,'审核通过')
        expect(rv.locator('dialog')).not_to_be_visible()
    navigate(ed,'GOLD')
    expect(ed.locator('main')).to_contain_text('显示 2 题')
    shot(ed,'gold')
    click(ed,'保存版本')
    click(ed,'确认保存版本')
    click(ed,'运行评测')
    with ed.expect_response(lambda r:r.url.endswith('/aqp/v1/runs') and r.request.method=='POST') as req:
        click(ed,'确认运行 2 次')
    return save('initial',req.value.json()['runId'])


def regression(rid):
    """顺序执行原金标及原回归，避免两轮争用同一评测账号。"""
    report = done(rid)
    items = report['detail']['run']['plan']['request']['items']
    snap = save('reg',group(items,'REGRESSION','客服保护基线'))
    done(save('normal',run(items,snapshotId=snap['id'])))
    save('before',api('workflow'))


if __name__=='__main__':
    with sync_playwright() as p:
        br = p.chromium.launch(channel='chrome',headless=True)
        first = assets(br)
        br.close()
    regression(first)
