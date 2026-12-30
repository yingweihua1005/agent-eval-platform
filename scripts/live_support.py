"""仅对本机真实评测中心发请求。禁止注入模型回复、伪造签名或直接更新数据库。"""
import base64
import http.client
import json
import os
from pathlib import Path
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
OUT = Path(os.environ['AQP_EVIDENCE_DIR']).resolve()
PORT = int(os.environ['AQP_PORT'])
ORIGIN = 'http://127.0.0.1:' + str(PORT)
if not __debug__:
    raise RuntimeError('验收脚本禁止以 -O 关闭断言')
os.umask(0o077)
OUT.mkdir(mode=0o700, parents=True, exist_ok=True)


def save(name, value):
    """按操作留存结果，保留完整原始回执供复算。"""
    (OUT / (name+'.json')).write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding='utf-8')
    return value


def read(name):
    """只读本轮已记录的服务端结果。"""
    return json.loads((OUT / (name+'.json')).read_text(encoding='utf-8'))


def api(path, body=None, *, reviewer=False, expected=200, key=None, peer=False):
    """使用工作台两类真实账号。跨控制实例重投必须显式复用操作编号。"""
    user, pwd = ('reviewer', os.environ['AQP_REVIEWER_PASSWORD']) if reviewer else ('evaluator', os.environ['AQP_PASSWORD'])
    headers = {'Authorization': 'Basic '+base64.b64encode((user+':'+pwd).encode()).decode(),
               'Content-Type': 'application/json', 'X-AQP': '1', 'Idempotency-Key': str(key or uuid.uuid4())}
    conn = http.client.HTTPConnection('127.0.0.1', int(os.environ['AQP_PEER_PORT']) if peer else PORT, timeout=140)
    try:
        conn.request('GET' if body is None else 'POST', '/aqp/v1/'+path,
                     None if body is None else json.dumps(body).encode(), headers)
        res = conn.getresponse()
        data = res.read()
        if res.status != expected:
            raise RuntimeError((path, res.status, data[:210].decode(errors='replace')))
        return json.loads(data) if data else None
    finally:
        conn.close()


def wait_for(fn, seconds=600):
    """只等待真实终态，超时交由调用者排查。"""
    stop = time.monotonic()+seconds
    while time.monotonic()<stop:
        result = fn()
        if result:
            return result
        time.sleep(1)
    raise TimeoutError('真实任务尚未完成，请保留现场')


def done(run):
    """同时读取试次与单批报告，不能以队列已结束替代业务判定。"""
    wait_for(lambda: api('runs/'+run)['run']['status'] in ('DONE','CANCELLED'))
    result = save(run, api('workflow/reports/'+run))
    print(run, result['counts'], result['advice'], flush=True)
    return result


def group(items, kind, title):
    """仅使用服务端签发的用例编号和修订构建、冻结新集合。"""
    endpoint = 'workflow/groups/'+str(uuid.uuid4())
    members = [dict(caseId=x['caseId'], revision=x['revision']) for x in items]
    api(endpoint, dict(kind=kind, title=title, members=members, generation=0))
    return api(endpoint+'/versions?generation=1', {})


def run(items, **options):
    """预检并原样提交，保留服务端摘要。"""
    request = dict(items=items, repeats=1, sourceTrials=[])
    request.update(options)
    preview = api('runs/plan', request)
    return api('runs', dict(request=request, planDigest=preview['planDigest']))['runId']


def login(browser, route='', reviewer=False):
    """在独立上下文登录，编辑与复核不会共用会话。"""
    page = browser.new_page(viewport={'width':1500,'height':995})
    page.set_default_timeout(20000)
    page.goto(ORIGIN+'/#'+(route or ('review' if reviewer else 'bank')), wait_until='networkidle')
    page.fill('#account','reviewer' if reviewer else 'evaluator')
    page.fill('#password', os.environ['AQP_REVIEWER_PASSWORD' if reviewer else 'AQP_PASSWORD'])
    page.click('#enter')
    page.wait_for_function("account => document.getElementById('user')?.dataset.actor===account",arg='reviewer' if reviewer else 'evaluator')
    page.locator('main h1').first.wait_for()
    return page


def click(page, label):
    """按真实可访问名称点击。"""
    page.get_by_role('button',name=label,exact=True).first.click()


def shot(page, name):
    """只在完成登录后保存业务界面。"""
    page.screenshot(path=str(OUT/(name+'.png')),timeout=16000)
