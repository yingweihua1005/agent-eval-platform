"""仅使用本轮独占的隔离账号验证正常问答经抽检进入质检台。不得对共享服务开启全采样。"""
from live_support import *
from check_execution import Workbench
from getpass import getpass
from playwright.sync_api import sync_playwright, expect


def connected(version):
    """等受测端确认接收该版策略，避免用旧策略下的请求判定本次成功。"""
    state = api('quality?samples=false')['health']
    return state['connected'] and state['samplingVersion'] == version


def inspect_sample(question, version):
    """使用真实账号发普通问答，不附离线通道头。只接收来自本条 SSE 的实际轮次。"""
    auth = os.environ['AQP_AGENT_USER']+':'+os.environ['AQP_AGENT_PASSWORD']
    req = dict(question=question, requestId=str(uuid.uuid4()))
    conn = http.client.HTTPConnection('127.0.0.1',int(os.environ['AQP_AGENT_PORT']),timeout=140)
    try:
        conn.request('POST','/api/ask',json.dumps(req).encode(),{
            'Authorization':'Basic '+base64.b64encode(auth.encode()).decode(),
            'X-Agent-Request':'1','Content-Type':'application/json','Accept':'text/event-stream'})
        res = conn.getresponse()
        assert res.status==200 and 'text/event-stream' in res.getheader('Content-Type','')
        stream = res.read().decode()
    finally:
        conn.close()

    def reviewed():
        """新旧样本可能同题。轮次、题面和策略版本必须同时匹配。"""
        for row in api('quality')['samples']:
            s = row['sample']
            if s['turnId'] in stream and s['question']==question and s['samplingVersion']==version:
                if row['review'] or row['status']=='ERROR':
                    return row
        return None

    row = save('online-row',wait_for(reviewed,150))
    assert row['status'] in ('PASS','FAIL','WARN','UNKNOWN') and row['review'] and row['sample']['answer'] and row['sample']['sampled']
    print(row['sample']['turnId'],row['status'],row['review'].get('faith'))


def online():
    """从实际记录读取题面。退出时按开启版本恢复，发生并发修改时交给服务端拒绝。"""
    if os.environ.get('AQP_DEDICATED_CAPTURE')!='yes':
        raise RuntimeError('仅可在专属隔离靶场和专用账号执行')
    if (OUT/'online-before.json').exists():
        raise RuntimeError('请先核对本轮已有抽检记录')
    question = os.environ['AQP_REVIEW_QUESTION'].strip()
    assert question
    admin = Workbench(PORT, os.environ.get('AQP_ADMIN_USER','admin'),
                      os.environ.get('AQP_ADMIN_PASSWORD') or getpass('本机平台管理员口令 '))
    path = 'management/sampling'
    before = admin.api(path)['plan']
    assert not before['accounts'] and not before['rules'] and connected(before['version'])
    assert not api('quality?samples=false')['policy']['enabled']
    save('online-before',before)
    # 只对专用账号的一条普通对话开放，超时后规则独立截止，避免异常退出后继续采集。
    rule = dict(name='专用问答验收-'+uuid.uuid4().hex[:10], type='NORMAL', percent=100, priority=1,
                daily=1, slowMs=0, enabled=True, **{'from':0, 'until':int(time.time()*1000)+300000})
    active = admin.api(path,dict(before,accounts=[os.environ['AQP_AGENT_USER']],rules=[rule]))
    try:
        save('online-active',active)
        wait_for(lambda:connected(active['version']),40)
        assert api('quality?samples=false')['health']['matched']==1
        inspect_sample(question,active['version'])
    finally:
        restored = save('online-restored',admin.api(path,dict(before,version=active['version'])))
        assert dict(restored,version=before['version'])==before
        wait_for(lambda:connected(restored['version']),40)
        assert not api('quality?samples=false')['health']['matched']
        print('已确认撤销本次抽检授权')
    view(question)


def view(question):
    """登录原工作台验证抽检样本与已恢复的策略，界面重查不触发新问答。"""
    with sync_playwright() as pl:
        browser = pl.chromium.launch(channel='chrome',headless=True)
        page = login(browser)
        page.goto(ORIGIN+'/#quality')
        expect(page.locator('#sampleList')).to_contain_text(question)
        expect(page.locator('#health')).to_contain_text('有效账号 0')
        shot(page,'online')
        browser.close()


if __name__=='__main__':
    online()
