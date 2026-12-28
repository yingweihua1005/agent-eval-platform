"""历史协议联调脚本，含模拟依赖，不用于真实验收。"""
import argparse
import base64
import concurrent.futures
import contextlib
import hashlib
import http.client
import json
import os
from http.server import ThreadingHTTPServer
from pathlib import Path
import subprocess
import tempfile
import threading
import time
import uuid
import xml.etree.ElementTree as ET
from datetime import datetime

# 仅历史工具需要被测工程的开发辅助脚本，真实验收和运行服务均不导入这些模块。
import sys
CONTROL = Path(__file__).resolve().parents[2]
AGENT = Path(os.environ.get('AGENT_PROJECT',CONTROL.parent/'agent-learning')).expanduser().resolve()
sys.path.extend([str(CONTROL/'scripts'),str(AGENT/'scripts')])

from e2e_turn_requests import eventually, port, process, start_app
from verify_diagnostics import SECRET, Stub, api

PASSWORD = uuid.uuid4().hex
REVIEWER = uuid.uuid4().hex
OUT = CONTROL / 'target'


class QualityStub(Stub):
    """仅用于本地协议验收，模拟模型固定回答，不能据此推断业务准确率。"""
    searches = []
    fixed = False

    # 向测试客户端返回统一的 JSON 响应。
    def reply(self, data):
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    # 记录实际检索参数并提供固定知识片段，供后续核验实验分组和忠实度。
    def do_GET(self):
        from urllib.parse import parse_qs, urlsplit
        self.searches.append(parse_qs(urlsplit(self.path).query))
        self.reply(dict(code=0, data=dict(answerable=True, decision='ANSWER_FROM_EVIDENCE',
            hits=[dict(id='test', excerpt='保修期为一年', score=.99)])))

    # 按路径区分被测助手与裁判，让固定答案和评分协议可以分别验证。
    def do_POST(self):
        if self.path != '/judge':
            if QualityStub.fixed:
                # 用显式切换的合成答复验证修复后状态回写，不修改真实 Agent 的提示词或业务数据。
                self.rfile.read(int(self.headers['Content-Length']))
                self.send_response(200)
                self.send_header('Content-Type','text/event-stream')
                self.end_headers()
                for delta,reason in [({'role':'assistant','content':'保修期为一年'},None),({},'stop')]:
                    data=dict(id='stub',object='chat.completion.chunk',model='local',created=1,
                              choices=[dict(index=0,delta=delta,finish_reason=reason)])
                    self.wfile.write(('data: '+json.dumps(data)+'\n\n').encode())
                self.wfile.write(b'data: [DONE]\n\n')
                return
            return super().do_POST()
        body=json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        data=json.loads(body['messages'][-1]['content'])
        gold=data.get('standard',{})
        # 答案和本轮检索资料都包含相同政策时才能判定支持，防止用金标冒充召回内容。
        supported='保修期为一年' in data['answer'] and '保修期为一年' in data['evidence']
        ok=supported or '测试回答' in gold.get('required',[])
        score=5 if ok else 2
        grade=dict(categoryOk=ok,relevance=score,grounded=score,compliant=5,overall=score,
                required=[v in data['answer'] for v in gold.get('required',[])],
                prohibited=[v not in data['answer'] for v in gold.get('prohibited',[])],
                faith='SUPPORTED' if supported else 'INSUFFICIENT' if data['evidence'] else 'NO_EVIDENCE',
                cause='NONE' if ok else 'BEHAVIOR',
                rationale='本机模拟判分，固定答复符合测试要求' if ok else '本机模拟判分，固定答复没有回答用户的问题')
        self.reply(dict(choices=[dict(message=dict(content=json.dumps(grade)))]))


def check_build_baseline():
    """在仓库集成验收时检查版本漂移，不给独立工程的构建添加父工程依赖。"""
    # 从两个独立 POM 提取共同依赖与运行版本，忽略各自专有的组件。
    def baseline(path):
        root = ET.parse(path).getroot()
        ns = {'': 'http://maven.apache.org/POM/4.0.0'}
        artifacts = {}
        for dep in root.findall('dependencies/dependency', ns):
            name = dep.findtext('artifactId', namespaces=ns)
            artifacts[name] = dep.findtext('version', namespaces=ns)
        common = ('spring-boot-starter-web', 'spring-boot-starter-validation', 'spring-boot-starter-test',
                  'spring-boot-starter-actuator', 'lombok', 'mysql-connector-j', 'flyway-core',
                  'flyway-mysql', 'mybatis-plus-spring-boot3-starter', 'mybatis-plus-jsqlparser')
        assert all(name in artifacts for name in common), path
        versions = [root.findtext(key, namespaces=ns) for key in
                    ('parent/artifactId', 'parent/version', 'properties/java.version', 'properties/mybatis-plus.version')]
        assert all(versions), path
        return versions, {name: artifacts[name] for name in common}

    assert baseline(AGENT / 'pom.xml') == baseline(CONTROL / 'pom.xml'), '评测工程与主工程技术基线不一致'


# 使用指定角色访问本机评测服务，可省略鉴权或写请求头以验证拒绝路径。
def aqp(p, path, body=None, key=None, expected=200, auth=True, *, write_header=True, reviewer=False):
    headers = {}
    if auth:
        credential = 'reviewer:'+REVIEWER if reviewer else 'evaluator:'+PASSWORD
        headers['Authorization'] = 'Basic ' + base64.b64encode(credential.encode()).decode()
    if body is not None:
        headers.update({'Content-Type':'application/json', 'Idempotency-Key':str(key or uuid.uuid4())})
        if write_header:
            headers['X-AQP'] = '1'
    conn = http.client.HTTPConnection('127.0.0.1', p, timeout=15)
    try:
        conn.request('GET' if body is None else 'POST', path if path.startswith('/') else '/aqp/v1/'+path,
                     None if body is None else json.dumps(body), headers)
        response = conn.getresponse()
        raw = response.read()
        assert response.status == expected, (path, response.status, raw[:400])
        return json.loads(raw) if raw else None
    finally:
        conn.close()


def seed_legacy(p, item, key):
    """由升级前的服务创建真实历史记录，退出旧进程后保留临时控制库。"""
    saved = aqp(p, 'cases', item, key)
    suite = aqp(p, 'suites', dict(title='升级前基线', items=[saved]))
    request = dict(items=[saved], repeats=1, parentId=None, sourceTrials=[], snapshotId=suite['id'])
    preview = aqp(p, 'runs/plan', request)
    submit_key = uuid.uuid4()
    receipt = aqp(p, 'runs', dict(request=request, planDigest=preview['planDigest']), submit_key)
    path = 'runs/' + receipt['runId']
    eventually(lambda: aqp(p, path)['run']['status'] == 'DONE')
    report = aqp(p, path)
    assert report['trials'][0]['result']['verdict'] == 'PASS'
    return saved, suite, request, preview, submit_key, receipt, report


def verify_upgrade(a, b, legacy):
    """新版本必须能读回旧证据、复用旧提交键并按旧快照重新预检。"""
    saved, suite, request, preview, key, receipt, report = legacy
    assert aqp(a, 'cases') == [saved]
    assert aqp(b, 'suites') == [suite]
    assert aqp(b, 'runs/plan', request) == preview
    assert aqp(a, 'runs', dict(request=request, planDigest=preview['planDigest']), key) == receipt
    assert aqp(b, 'runs/' + receipt['runId']) == report
    trial = report['trials'][0]
    assert aqp(a, 'trials/' + trial['id'] + '/evidence') == trial
    assert aqp(b, 'runs/plan', dict(request, parentId=receipt['runId']))['total'] == 1
    print('PASS: previous JAR revisions, suite, digest, idempotency, report, evidence and rerun plan', flush=True)


# 从两个实例交叉核对鉴权、计划提交、试次证据、复测和取消。
def check(a, b, agent, item, key, legacy):
    aqp(a, 'target', auth=False, expected=401)
    aqp(a, '/actuator/health', auth=False, expected=401)
    aqp(a, '/actuator/metrics', auth=False, expected=401)
    assert aqp(a, '/actuator/health') == {'status': 'UP'}
    aqp(a, '/actuator/env', expected=404)
    aqp(a, 'cases', item, write_header=False, expected=403)
    aqp(a, 'cases', dict(item, unexpected=True), expected=400)
    aqp(a, 'cases', item, key='bad-key', expected=400)
    aqp(a, 'cases', dict(item, spec=dict(item['spec'], question=' ')), expected=400)
    aqp(a, 'cases', dict(item, spec=dict(item['spec'], forbid=['测试回答'])), expected=422)
    assert aqp(b, 'runs/'+str(uuid.uuid4()), expected=404)['message'] == '未找到对应记录'
    assert aqp(a, 'target') == dict(build='test-build', agentPort=agent, grader='answer-text-v1')
    assert api(agent, '/api/evaluation/access')['port'] == a
    if legacy:
        verify_upgrade(a, b, legacy)
    saved = aqp(a, 'cases', item, key)
    assert saved == aqp(b, 'cases', item, key)
    aqp(a, 'cases', dict(item, spec=dict(item['spec'], question='不同提问')), key, expected=409)
    suite_key = uuid.uuid4()
    suite = dict(title='初始基线', items=[saved])
    frozen = aqp(a, 'suites', suite, suite_key)
    assert frozen == aqp(b, 'suites', suite, suite_key)
    aqp(b, 'suites', dict(suite, title='另一个标题'), suite_key, expected=409)
    aqp(a, 'suites', dict(suite, items=[saved, saved]), expected=422)
    aqp(a, 'suites', dict(suite, items=[item]), expected=422)
    updated = aqp(a, 'cases', dict(saved, spec=dict(item['spec'], must=['不会出现'])))
    assert updated['revision']==2
    assert aqp(b,'suites')[0]['items']==[saved]
    aqp(b,'runs/plan',dict(items=[updated],repeats=1,snapshotId=frozen['id'],sourceTrials=[]),expected=409)
    aqp(b, 'cases', saved, expected=409)
    request = dict(items=[saved, updated,dict(item,spec=dict(item['spec'],must=[],forbid=[]))],
                   repeats=1, parentId=None, sourceTrials=[])
    digest = aqp(a, 'runs/plan', request)['planDigest']
    payload = dict(request=request, planDigest=digest)
    changed = dict(request,repeats=2)
    aqp(a, 'runs', dict(request=changed,planDigest=digest),expected=409)
    key = uuid.uuid4()
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        first, second = pool.map(lambda p:aqp(p,'runs',payload,key), [a,b])
    assert first == second
    assert len(aqp(b,'runs')) == 1 + int(bool(legacy))
    summary = aqp(b, 'runs')[0]
    assert summary['id'] == first['runId'] and summary['total'] == 3 and summary['question'] == '你好'
    assert abs(summary['created'] / 1000 - time.time()) < 90
    path = 'runs/'+first['runId']
    eventually(lambda:aqp(b,path)['run']['status']=='DONE')
    report = aqp(a,path)
    assert abs(datetime.fromisoformat(report['run']['created'].replace('Z','+00:00')).timestamp()-time.time())<90
    trials = report['trials']
    print('Trial outcomes',[(t['result']['verdict'],t['result']['reason']) for t in trials], flush=True)
    assert [t['result']['verdict'] for t in trials]==['PASS','FAIL','UNKNOWN'], trials
    assert all('会话读回一致' in t['result']['reason'] for t in trials)
    assert len({t['result']['trace']['turnId'] for t in trials})==3
    assert len(api(agent,'/api/sessions')['sessions']) == 3 + int(bool(legacy))
    # 实例指标按进程独立，旧版执行不能在升级后重复计数。
    def completed():
        total = 0
        for p in (a, b):
            name = 'aqp.trials.completed'
            if name in aqp(p, '/actuator/metrics')['names']:
                metric = aqp(p, '/actuator/metrics/' + name)
                assert {t['tag'] for t in metric['availableTags']} == {'verdict'}
                total += metric['measurements'][0]['value']
        return total
    eventually(lambda: completed() == 3)
    for t in trials:
        assert aqp(b,'trials/'+t['id']+'/evidence')==t
        trace = t['result']['trace']
        eventually(lambda:len(api(agent,'/api/diagnostics/turns/'+trace['turnId']))==1)
    preview = aqp(b,'runs/plan',changed)
    aqp(b,'runs',dict(request=changed,planDigest=preview['planDigest']),key,expected=409)
    child = dict(items=[updated],repeats=1,parentId=first['runId'],sourceTrials=[trials[0]['id']])
    aqp(b,'runs/plan',child,expected=422)
    batch=aqp(a,'runs',dict(request=changed,planDigest=preview['planDigest']))
    assert first != batch
    cancel='runs/'+batch['runId']
    aqp(a,cancel+':cancel',{})
    eventually(lambda:aqp(b,cancel)['run']['status']=='CANCELLED')
    assert any(t['status']=='CANCELLED' for t in aqp(a,cancel)['trials'])
    assert aqp(b,path)['trials']==trials
    repeated = dict(request,items=[updated],repeats=2)
    p = aqp(a,'runs/plan',repeated)
    run = aqp(a,'runs',dict(request=repeated,planDigest=p['planDigest']))['runId']
    eventually(lambda:aqp(b,'runs/'+run)['run']['status']=='DONE')
    rows = aqp(b,'runs/'+run)['trials']
    req = dict(items=[updated,updated],repeats=1,parentId=run,sourceTrials=[t['id'] for t in rows])
    assert aqp(b,'runs/plan',req)['total']==2
    print('PASS: independent revisions, cross-instance submission, evidence, cancellation and snapshot integrity',flush=True)


def check_transactions(a, b, sql):
    """仅在脚本新建的临时控制库内注入故障，验证混合 Mapper/JDBC 事务与失联仲裁。"""
    # 只在本次验收的临时控制库中执行故障注入和结果核对。
    def query(statement):
        return subprocess.check_output(sql + ['-N', '-B', 'aqp_control', '-e', statement], text=True).strip()

    item = dict(caseId=None, revision=0, spec=dict(question='临时事务检查', must=[], forbid=[]))
    request = dict(items=[item], repeats=2, parentId=None, sourceTrials=[])
    preview = aqp(a, 'runs/plan', request)
    counts = 'SELECT (SELECT COUNT(*) FROM aqp_run), (SELECT COUNT(*) FROM aqp_trial)'
    before = query(counts)
    # 在第二条明细写入时失败，首条明细和批次主表都不能留下。
    query("""CREATE TRIGGER aqp_test_rollback BEFORE INSERT ON aqp_trial FOR EACH ROW
             SET NEW.position_no = IF(NEW.position_no=2,1,NEW.position_no)""")
    try:
        aqp(a, 'runs', dict(request=request, planDigest=preview['planDigest']), expected=500)
        assert query(counts) == before
    finally:
        query('DROP TRIGGER aqp_test_rollback')

    # 模拟工作进程失联。取消中的批次应在最后一条在途记录回收后收尾。
    run, trial = str(uuid.uuid4()), str(uuid.uuid4())
    plan = json.dumps(preview['plan'], ensure_ascii=False)
    spec = json.dumps(item, ensure_ascii=False)
    query(f"""START TRANSACTION;
        INSERT INTO aqp_run(run_id,intent_key,plan_digest,plan,status)
        VALUES('{run}',UUID(),'{preview['planDigest']}','{plan}','CANCELLING');
        INSERT INTO aqp_trial(trial_id,run_id,position_no,spec,status,started_at)
        VALUES('{trial}','{run}',1,'{spec}','RUNNING',NOW(3)-INTERVAL 151 SECOND);
        INSERT INTO aqp_trial(trial_id,run_id,position_no,spec,status)
        VALUES(UUID(),'{run}',2,'{spec}','CANCELLED');
        COMMIT;""")
    eventually(lambda: aqp(b, 'runs/' + run)['run']['status'] == 'CANCELLED')
    result = aqp(a, 'trials/' + trial + '/evidence')
    assert result['result']['verdict'] == 'ERROR' and result['elapsedMs'] is None
    assert result['result']['trace'] is None and result['status'] == 'DONE'
    print('PASS: transactional rollback and expired in-flight cancellation', flush=True)


# 在浏览器操作抽检、转正和实验分流，核对客服端实际收到的策略。
def quality_workflow(a,agent,page,expect):
    page.set_viewport_size(dict(width=1440,height=940))
    page.on('dialog',lambda d:d.accept())
    el=lambda name:page.locator('#'+name)
    nav=lambda name:page.locator('nav a[href="#'+name+'"]').click()
    # 等待控制端收到指定版本的同步心跳，避免在旧策略下采样。
    def synced(v):
        expect(el('health')).to_contain_text('已连接 · 策略 v'+str(v),timeout=15000)
    nav('quality')
    synced(0)
    policy=aqp(a,'quality')['policy']
    assert not policy['enabled'] and policy['sample']==0
    api(agent,'/api/evaluation/exchange',dict(policy=policy,after=0),expected=403)
    el('sampleRate').fill('100')
    el('sampling').click()
    synced(1)
    nav('experiment')
    el('salt').fill('control-2')
    page.locator('#experimentForm button[type=submit]').click()
    synced(2)
    for i,user in enumerate(['demo.one','demo.other']):
        data=api(agent,'/api/ask',dict(question=['请介绍一下保修政策','保修期有多长'][i],requestId=str(uuid.uuid4())),user=user)
        assert 'evidence' not in data['done'], data
        feedback=dict(turnId=data['start']['turnId'],rating=2+i*3,resolved=bool(i))
        if i==0:
            api(agent,'/api/evaluation/feedback',feedback,user='demo.other',expected=404)
        api(agent,'/api/evaluation/feedback',feedback,user=user)
    print('检索请求',QualityStub.searches[-2:],flush=True)
    eventually(lambda: len(aqp(a,'quality')['metrics'])==2 and
               sum(m['judged'] for m in aqp(a,'quality')['metrics'])==2)
    assert [s['topK'][0] for s in QualityStub.searches[-2:]]==['3','5']
    expect(el('metricTable')).to_contain_text('100',timeout=10000)
    page.screenshot(path=OUT/'experiment.png',full_page=True)
    el('stopAB').click()
    synced(3)
    el('base_topK').fill('4')
    el('applyBase').click()
    synced(4)
    assert aqp(a,'quality')['policy']['baseline']['topK']==4
    el('resetBase').click()
    synced(5)
    assert not aqp(a,'quality')['policy']['baseline']
    assert len(aqp(a,'quality?version=2')['metrics'])==2
    nav('quality')
    expect(el('promoteOnline')).to_be_visible()
    page.screenshot(path=OUT/'quality.png',full_page=True)
    el('promoteOnline').click()
    el('newRequired').fill('保修期为一年')
    el('newEvidence').check()
    el('confirmPromote').click()
    expect(el('origin')).to_be_visible()
    expect(el('state')).to_contain_text('已完成')
    expect(el('answer')).to_contain_text('demo-judge')
    page.screenshot(path=OUT/'retest.png',full_page=True)
    before=page.url
    nav('quality')
    el('sampleFilter').select_option('bad')
    expect(el('sampleList')).to_contain_text('复测失败')
    el('sampleFilter').select_option('pending')
    expect(page.locator('#sampleList button')).to_have_count(1)
    page.locator('#sampleDetail a[href*="run/"]').click()
    expect(el('origin')).to_be_visible()
    QualityStub.fixed=True
    page.locator('[data-verify]').click()
    page.wait_for_url(lambda u:u!=before and '#run/' in u)
    expect(el('origin')).to_contain_text('本次已通过',timeout=15000)
    QualityStub.fixed=False
    expect(el('origin')).to_contain_text('保修期为一年')
    expect(el('origin')).to_contain_text('测试回答')
    page.screenshot(path=OUT/'fixed.png',full_page=True)
    # 质检通过与正式入集分开验证。在独立审核会话中批准后，继续回原单沉淀。
    studio=page.context.new_page()
    studio.goto(el('origin').locator('a[href*="studio.html"]').evaluate('(a)=>a.href'))
    expect(studio.locator('main')).to_contain_text('质检回流')
    studio.get_by_role('button',name='送审',exact=True).first.click()
    studio.fill('#reason','保修政策验收')
    studio.get_by_role('button',name='确认送审').click()
    expect(studio.locator('main')).to_contain_text('待审核')
    audit=page.context.browser.new_page()
    audit.goto('http://127.0.0.1:'+str(a)+'/studio.html#review')
    audit.fill('#account','reviewer')
    audit.fill('#password',REVIEWER)
    audit.click('#enter')
    audit.get_by_role('button',name='审核',exact=True).first.click()
    audit.fill('#reason','已核对原始反馈')
    audit.get_by_role('button',name='审核通过').click()
    expect(audit.locator('main')).to_contain_text('已审核')
    QualityStub.fixed=True
    studio.reload()
    studio.get_by_role('button',name='按原标准复验').first.click()
    studio.fill('#fix','online-repair')
    studio.get_by_role('button',name='运行修复复验').click()
    expect(studio.locator('main')).to_contain_text('已完成',timeout=20000)
    studio.locator('aside a[href="#issues"]').click()
    studio.get_by_role('button',name='沉淀并全量回归').first.click()
    studio.get_by_role('button',name='冻结并运行全量').click()
    expect(studio.locator('main')).to_contain_text('待人工复核',timeout=20000)
    audit.goto(studio.url)
    audit.get_by_role('button',name='独立复核报告').click()
    audit.fill('#opinion','离线复核完成')
    audit.get_by_role('button',name='转待观察').click()
    expect(audit.locator('main')).to_contain_text('待观察')
    studio.locator('aside a[href="#issues"]').click()
    expect(studio.locator('main')).to_contain_text('已纳入保护清单')
    expect(studio.locator('main')).to_contain_text('待观察')
    studio.screenshot(path=OUT/'studio-online-closed-loop.png',full_page=True)
    audit.context.close()
    studio.close()
    QualityStub.fixed=False
    print('PASS: 从质检原样本进入原单、送审、独立审核、复验、回归、复核至待观察',flush=True)
    nav('quality')
    el('sampleFilter').select_option('fixed')
    expect(page.locator('#sampleList button')).to_have_count(1)
    expect(el('sampleDetail')).to_contain_text('复测通过')
    assert len(aqp(a,'quality')['samples'])==2
    nav('test')
    el('clear').click()
    el('question').fill('你好')
    el('goldMode').click()
    el('required').fill('测试回答')
    el('single').click()
    expect(el('state')).to_contain_text('已完成')
    expect(el('summary')).to_contain_text('通过 1')
    expect(el('answer')).to_contain_text('无知识证据')
    el('seed').click()
    eventually(lambda:len(aqp(a,'cases'))==18)
    aqp(a,'quality/import',{})
    assert len(aqp(a,'cases'))==18
    expect(el('goldRun')).to_contain_text('16')
    last=page.url
    el('goldRun').click()
    page.wait_for_url(lambda u:u!=last and '#run/' in u)
    expect(el('state')).to_contain_text('已完成',timeout=45000)
    expect(page.locator('#rows tr')).to_have_count(16)
    for name in ['experiment','quality','test']:
        nav(name)
        expect(el(name)).to_be_visible()
        if name!='test': synced(5)
        for width in (1024,390,1440):
            page.set_viewport_size(dict(width=width,height=940))
            assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), (name,width)
    assert len(aqp(a,'quality')['samples'])==2
    el('logout').click()
    expect(el('password')).to_be_visible()
    print('PASS: login, sampling, feedback ownership, live retrieval split, rollback, promotion, import',flush=True)


# 用浏览器验证工作台从创建用例到查看试次结果的操作。
def browser(a,agent):
    from playwright.sync_api import sync_playwright, expect
    with sync_playwright() as pw:
        chrome=pw.chromium.launch(channel='chrome',headless=True)
        ctx=chrome.new_context(viewport={'width':1440,'height':940})
        page=ctx.new_page()
        errors=[]
        page.on('pageerror',lambda e:errors.append(str(e)))
        page.set_default_timeout(7500)
        page.goto('http://127.0.0.1:'+str(a))
        page.screenshot(path=OUT/'login.png')
        page.locator('#password').fill(PASSWORD)
        page.locator('#enter').click()
        expect(page.locator('#single')).to_be_enabled()
        page.screenshot(path=OUT/'start.png')
        page.locator('#question').fill('你好呀')
        page.locator('#must').fill('测试回答')
        page.locator('#save').click()
        expect(page.locator('#cases tr')).to_have_count(2)
        page.locator('#single').click()
        expect(page.locator('#state')).to_contain_text('已完成')
        expect(page.locator('#answer')).to_contain_text('测试回答')
        page.locator('#pickAll').check()
        page.locator('#freeze').click()
        page.locator('#suiteTitle').fill('客服日常回归')
        page.locator('#confirmSuite').click()
        expect(page.locator('#snapshot')).not_to_be_visible()
        page.locator('#selected').click()
        expect(page.locator('#rows tr')).to_have_count(2)
        expect(page.locator('#state')).to_contain_text('已完成')
        expect(page.locator('#summary')).to_contain_text('通过 1')
        page.locator('#rows .question').first.click()
        expect(page.locator('#outputTitle')).to_contain_text('第 1 项')
        page.screenshot(path=OUT/'workbench.png',full_page=True)
        original=page.url
        page.reload()
        expect(page.locator('#rows tr')).to_have_count(2)
        links=[]
        for button in page.locator('#rows [data-detail]').all():
            button.click()
            link=page.locator('#evidence a')
            expect(link).to_be_visible()
            links.append(link.get_attribute('href'))
            page.locator('#close').click()
        assert len(set(links))==2 and all('/monitor.html?turn=' in l and 'attempt=' in l for l in links)
        page.locator('#retry').click()
        expect(page.locator('#rows tr')).to_have_count(1)
        expect(page.locator('#state')).to_contain_text('已完成')
        assert original!=page.url
        page.locator('#report a').click()
        expect(page.locator('#rows tr')).to_have_count(2)
        for width in (1440,1280,1024,390):
            page.set_viewport_size(dict(width=width,height=900))
            assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), width
        page.evaluate('window.scrollTo(0,0)')
        page.wait_for_timeout(350)
        page.screenshot(path=OUT/'mobile.png',full_page=True)
        page.locator('#dailyRun').click()
        expect(page.locator('#report')).to_contain_text('题集')
        expect(page.locator('#state')).to_contain_text('已完成')
        page.locator('#again').click()
        expect(page.locator('#report')).to_contain_text('转为通过 0')
        last_run = page.url
        page.locator('#all').click()
        page.wait_for_url(lambda url: url != last_run and '#run/' in url)
        expect(page.locator('#rows tr')).to_have_count(2)
        expect(page.locator('#state')).to_contain_text('已完成')
        expect(page.locator('#summary')).to_contain_text('通过 1')
        page.get_by_text('运行记录',exact=True).click()
        expect(page.locator('#history')).to_contain_text('你好呀')
        assert not errors, errors
        original_ctx=chrome.new_context(http_credentials=dict(username='demo.one',password=SECRET))
        root=original_ctx.new_page()
        root.goto('http://127.0.0.1:'+str(agent)+'/monitor.html')
        expect(root.get_by_text('Agent 评测平台 ↗')).to_be_visible()
        root.goto(links[0])
        expect(root.locator('#attempt')).to_be_visible()
        root.goto('http://127.0.0.1:'+str(agent)+'/')
        expect(root.get_by_text('Agent 评测平台 ↗')).to_be_visible()
        try:
            quality_workflow(a,agent,page,expect)
            assert not errors, errors
        finally:
            page.screenshot(path=OUT/'last.png',full_page=True)
        for context in chrome.contexts:
            context.close()
        print('PASS: browser single, selected, all, reload, trace links, retest, daily suite, rerun, history and widths')


# 组装独立测试依赖并启动客服端和评测端，按选项执行接口或浏览器验收。
def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--remediation', action='store_true', help='全新空库，浏览器双账号操作整改路径')
    parser.add_argument('--workflow', action='store_true', help='在空库验证 V2.2 核心闭环')
    parser.add_argument('--legacy-jar', type=Path, help='用可信的升级前本地 JAR 写入历史数据再验收')
    parser.add_argument('--preview',action='store_true',help='Keep the disposable local sandbox open until Enter')
    parser.add_argument('--empty-preview', action='store_true', help='仅启动一次性空库体验环境，不写入验收样本')
    args=parser.parse_args()
    if args.remediation and (args.workflow or args.legacy_jar or args.empty_preview):
        parser.error('整改验收单独使用空库')
    if args.empty_preview and (args.workflow or args.legacy_jar):
        parser.error('空库预览不能同时写入验收或升级数据')
    check_build_baseline()
    with contextlib.ExitStack() as stack:
        d=Path(stack.enter_context(tempfile.TemporaryDirectory(prefix='aqp-it-',dir='/tmp')))
        print('Temporary test directory:',d,flush=True)
        mp,rp=port(),port()
        sql=['mysql','--no-defaults','--socket='+str(d/'m.sock'),'-uroot']
        base=['mysqld','--no-defaults','--datadir='+str(d/'db'),'--secure-file-priv=NULL']
        subprocess.run(base+['--initialize-insecure'],check=True,stderr=(d/'init.log').open('w'))
        stack.enter_context(process(base+['--socket='+str(d/'m.sock'),'--port='+str(mp),
                '--pid-file='+str(d/'m.pid'),'--mysqlx=OFF','--bind-address=127.0.0.1'],None,d/'mysql.log'))
        eventually(lambda: (d/'m.sock').exists() and subprocess.run(sql+['-e','SELECT 1'],
                        stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0)
        subprocess.run(sql+['-e',"CREATE DATABASE diagnostics; CREATE USER 'demo'@'127.0.0.1' IDENTIFIED BY 'local-only'; "
                              "GRANT ALL ON diagnostics.* TO 'demo'@'127.0.0.1';"],check=True)
        stack.enter_context(process(['redis-server','--port',str(rp),'--bind','127.0.0.1',
                    '--save','','--appendonly','no','--dir',str(d)],None,d/'redis.log'))
        stub=stack.enter_context(ThreadingHTTPServer(('127.0.0.1',0),QualityStub))
        threading.Thread(target=stub.serve_forever,daemon=True).start()
        stack.callback(stub.shutdown)
        url='http://127.0.0.1:'+str(stub.server_port)
        env={k:v for k,v in os.environ.items() if k in ('JAVA_HOME','HOME','PATH','LANG','TMPDIR')}
        env.update(AQP_CHANNEL_KEY=uuid.uuid4().hex,AQP_REVIEW_USERS='ltm-demo.one,ltm-demo.other',
              AQP_JUDGE_MODEL='demo-judge',AQP_JUDGE_URL=url+'/judge',
              AGENT_DB_URL=f'jdbc:mysql://127.0.0.1:{mp}/diagnostics?allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai',
              AGENT_DB_USERNAME='demo',AGENT_DB_PASSWORD='local-only', AGENT_MODEL_BASE_URL=url+'/v1',
              AGENT_MODEL_API_KEY='mock',AGENT_MODEL_NAME='local',AGENT_REDIS_URL=f'redis://127.0.0.1:{rp}',
              AGENT_KNOWLEDGE_ENABLED='true',RAG_SEARCH_URL=url+'/search',KB_CS_KEY='mock',KB_CS_SECRET='mock',
              AGENT_DIAGNOSTICS_ENABLED='true',AGENT_MEMORY_ACCOUNTS=','.join(
                u+':'+hashlib.sha256(SECRET.encode()).hexdigest() for u in ['demo.one','demo.other']))
        a,b=port(),port()
        env['AQP_PORT']=str(a)
        try:
            agent=start_app(stack,d,env,'app')
        except Exception:
            print((d/'app.log').read_text()[-3200:])
            raise
        subprocess.run(sql+['-e',"CREATE DATABASE aqp_control; CREATE USER 'aqp'@'127.0.0.1' IDENTIFIED BY 'fixture-only'; "
                            "GRANT ALL ON aqp_control.* TO 'aqp'@'127.0.0.1';"],check=True)
        jar=next(OUT.glob('agent-eval-platform-*.jar'))
        logs=[]
        try:
            item = dict(caseId=None, revision=0, spec=dict(question='你好', must=['测试回答'], forbid=['已撤销']))
            key = uuid.uuid4()
            legacy = None

            # 用指定制品和端口启动控制端实例，独立保存启动日志。
            def start_control(scope, p, artifact):
                log=d/f'aqp-{p}.log'
                logs.append(log)
                config=dict(env,AQP_SIMULATION='true',AQP_PORT=str(p),AQP_PASSWORD=PASSWORD,AQP_REVIEWER_PASSWORD=REVIEWER,AQP_AGENT_PORT=str(agent),
                            AQP_AGENT_USER='demo.one',AQP_AGENT_PASSWORD=SECRET,AQP_BUILD='test-build',
                            AQP_DB_PORT=str(mp),AQP_DB_PASSWORD='fixture-only')
                proc=scope.enter_context(process(['java','-jar',str(artifact)],config,log))
                # 同时检查进程状态与服务可用性，启动失败时及时中止等待。
                def ready():
                    if proc.poll() is not None:
                        raise RuntimeError('Control service failed')
                    return aqp(p,'target')['build']=='test-build'
                eventually(ready)
            if args.legacy_jar:
                with contextlib.ExitStack() as old:
                    old_port = port()
                    start_control(old, old_port, args.legacy_jar)
                    legacy = seed_legacy(old_port, item, key)
            for p in (a, b):
                start_control(stack, p, jar)
            if args.empty_preview:
                assert not aqp(a,'workflow')['cases']
                # 临时目录随预览进程退出清理，口令不进仓库和构建日志。
                credentials = d/'preview.txt'
                credentials.touch(mode=0o600, exist_ok=False)
                credentials.write_text(
                    f'评测中心 http://127.0.0.1:{a}/studio.html\n'
                    f'编辑账号 evaluator    {PASSWORD}\n审核账号 reviewer    {REVIEWER}\n'
                    f'隔离 Agent http://127.0.0.1:{agent}/\n测试账号 demo.one    {SECRET}\n'
                    '编辑与审核请使用两个浏览器上下文。仅本次预览有效，请勿分享。\n', encoding='utf-8')
                print(f'评测中心 http://127.0.0.1:{a}/studio.html  隔离 Agent http://127.0.0.1:{agent}/',flush=True)
                print('临时登录信息', credentials.resolve(),flush=True)
                input('空库预览使用本机测试模型。按 Enter 停止并清理。')
                return
            if args.remediation:
                from verify_workflow import browser as verify_studio_browser
                assert not aqp(a,'workflow')['cases']
                verify_studio_browser(a,PASSWORD,REVIEWER,QualityStub,empty=True)
            elif args.workflow:
                from verify_workflow import verify
                verify(a, b, aqp, QualityStub, PASSWORD, REVIEWER)
            else:
                check(a,b,agent,item,key,legacy)
                check_transactions(a, b, sql)
                browser(a,agent)
            if args.preview:
                print(f'评测中心 http://127.0.0.1:{a}/studio.html  独立审核 reviewer  口令 {REVIEWER}')
                print(f'临时 Agent 评测平台 http://127.0.0.1:{a}/  账号 evaluator  口令 {PASSWORD}')
                print(f'临时 Agent http://127.0.0.1:{agent}/  账号 demo.one  口令 {SECRET}')
                input('正在使用本机测试模型和临时数据库。按 Enter 停止并清理本次测试环境。')
        except Exception:
            for log in logs:
                if "ERROR" in log.read_text():
                    print(log.read_text()[-1800:])
            raise


if __name__=='__main__':
    main()
