"""仅使用本轮独占的隔离账号验证正常问答经抽检进入质检台。不得对共享服务开启全采样。"""
from live_support import *
from playwright.sync_api import sync_playwright, expect


def connected(version):
    """等受测端确认接收该版策略，避免用旧策略下的请求判定本次成功。"""
    state = api('quality?samples=false')['health']
    return state['connected'] and state['version'] == version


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
            if s['turnId'] in stream and s['question']==question and s['version']==version:
                if row['review'] or row['status']=='ERROR':
                    return row
        return None

    row = save('online-row',wait_for(reviewed,150))
    assert row['review'] and row['sample']['answer'] and row['sample']['sampled']
    print(row['sample']['turnId'],row['status'],row['review'].get('faith'))


def online():
    """从实际记录读取题面。退出时按开启版本恢复，发生并发修改时交给服务端拒绝。"""
    if os.environ.get('AQP_DEDICATED_CAPTURE')!='yes':
        raise RuntimeError('仅可在专属隔离靶场和专用账号执行')
    if (OUT/'online-before.json').exists():
        raise RuntimeError('请先核对本轮已有抽检记录')
    question = os.environ['AQP_REVIEW_QUESTION'].strip()
    assert question
    state = api('quality')
    before = state['policy']
    assert not before['enabled'] and before['sample']==0 and not state['samples']
    assert connected(before['version'])
    save('online-before',before)
    active = api('quality/policy',dict(before,sample=100))
    try:
        save('online-active',active)
        wait_for(lambda:connected(active['version']),40)
        inspect_sample(question,active['version'])
    finally:
        restored = save('online-restored',api('quality/policy',dict(before,version=active['version'])))
        assert dict(restored,version=before['version'])==before
        wait_for(lambda:connected(restored['version']),40)
        print('已确认抽样恢复',restored['sample'])
    view(question)


def view(question):
    """登录原工作台验证抽检样本与已恢复的策略，界面重查不触发新问答。"""
    with sync_playwright() as pl:
        browser = pl.chromium.launch(channel='chrome',headless=True)
        page = login(browser)
        page.goto(ORIGIN+'/#quality')
        expect(page.locator('#sampleList')).to_contain_text(question)
        expect(page.locator('#sampleRate')).to_have_value('0')
        shot(page,'online')
        browser.close()


if __name__=='__main__':
    online()
