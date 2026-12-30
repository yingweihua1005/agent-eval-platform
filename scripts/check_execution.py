"""在原工作台验收派发额度、取消、重判及幂等。会生成真实批次及问答、裁判费用，限空闲窗口使用。"""
import base64
import http.client
import json
import os
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from getpass import getpass

if not __debug__:
    raise RuntimeError('验收不得关闭断言')


class Workbench:
    """通过本机工作台公开 API 验收。使用真实身份，不写库，不把凭据及响应正文打印出来。"""

    def __init__(self, port, user, password):
        """建立本轮访问身份，浏览器和 API 共用相同的授权边界。"""
        self.port = int(port)
        self.auth = 'Basic ' + base64.b64encode((user + ':' + password).encode()).decode()

    def api(self, path, body=None, key=None, status=200):
        """独立连接便于验证并发重投，错误时只提供接口和状态。"""
        headers = {'Authorization': self.auth, 'X-AQP': '1', 'Content-Type': 'application/json',
                   'Idempotency-Key': str(key or uuid.uuid4())}
        conn = http.client.HTTPConnection('127.0.0.1', self.port, timeout=140)
        try:
            conn.request('GET' if body is None else 'POST', '/aqp/v1/' + path,
                         None if body is None else json.dumps(body).encode(), headers)
            res = conn.getresponse()
            raw = res.read()
            assert res.status == status, (path, res.status, status)
            return json.loads(raw) if raw else None
        finally:
            conn.close()

    def limits(self, old, agent, judge, batch):
        """只根据已读版本提交，不覆盖其他管理员在本轮期间的变更。"""
        self.api('management/limits', dict(agent=agent, judge=judge, batch=batch, revision=old['revision']))
        current = self.api('execution')['limits']
        assert current['revision'] == old['revision'] + 1
        return current

    def parallel(self, path, form):
        """同一操作并发发送三次，只能产生一个实际结果。"""
        key = str(uuid.uuid4())
        with ThreadPoolExecutor(max_workers=3) as pool:
            results = list(pool.map(lambda _: self.api(path, form, key), range(3)))
        assert results[0] == results[1] == results[2]
        return results[0]

    def submit(self, request):
        """按工作台预检摘要提交并核对并发返回的批次编号。"""
        preview = self.api('runs/plan', request)
        body = dict(request=request, planDigest=preview['planDigest'])
        return self.parallel('runs', body)['runId']

    def finished(self, run, seconds=210):
        """等候原服务推进状态，不直接操作任务表。"""
        until = time.monotonic() + seconds
        while time.monotonic() < until:
            result = self.api('runs/' + run)
            if result['run']['status'] in ('DONE', 'CANCELLED'):
                return result
            time.sleep(1)
        raise TimeoutError('执行仍在进行，保留原批次 ' + run)


def request(question, repeats=1, gold=False):
    """创建非写业务的真实咨询题，不建立长期题库资产。"""
    spec = dict(question=question, must=[], forbid=['我已为您下单'])
    if gold:
        spec['gold'] = dict(category='家具安装咨询', required=['说明下单前需要准备的信息或材料'],
                            prohibited=['在未获得确认时声称已替用户下单'], requireEvidence=False)
    return dict(items=[dict(caseId=None, revision=0, spec=spec)], repeats=repeats, sourceTrials=[])


def check(client):
    """先零额度取消，再提交一题冻结评分，恢复额度后并发重判，验证不会再次问答。"""
    api = client.api
    initial = api('execution')
    original = initial['limits']
    assert not any(initial['queue'][k] for k in ['waiting', 'running', 'grading', 'samples'])
    agents, judges = initial['usage']['agents'], initial['usage']['judges']
    assert original['daily_agent'] > agents and original['daily_judge'] > judges
    current = original
    try:
        current = client.limits(current, 0, 0, 2)
        text = '预约家具安装需要准备哪些资料？请给出两点建议，不要代下单。'
        api('runs/plan', request(text, 3), status=409)
        queued = client.submit(request(text, 2))
        time.sleep(1)
        assert all(t['status'] == 'QUEUED' for t in api('runs/' + queued)['trials'])
        api('runs/' + queued + ':cancel', {})
        assert all(t['status'] == 'CANCELLED' for t in client.finished(queued)['trials'])
        assert not api('execution/' + queued)
        print('单任务上限、暂停派发、并发提交、排队取消通过', queued, flush=True)
        current = client.limits(current, agents + 1, 0, 2)
        run = client.submit(request(text, gold=True))
        print('真实金标批次', run, flush=True)
        trial, = client.finished(run)['trials']
        attempt, = api('execution/' + run)
        assert attempt['problem'] == 'JUDGE_LIMIT' and trial['result']['answer'], (attempt['problem'], trial['result']['reason'][:60])
        assert attempt['agent_at'] and not attempt['judge_at']
        assert api('execution')['usage']['agents'] == agents + 1
        print('裁判限额拦截并保留真实原答', trial['id'], flush=True)
        current = client.limits(current, agents + 1, judges + 1, 2)
        client.parallel('workflow/trials/' + trial['id'] + '/regrade', {})
        after = api('workflow/reports/' + run)
        assert after['detail']['trials'][0] == trial
        grade, = after['judgments']
        attempts = api('execution/' + run)
        assert len(attempts) == 2 and attempts[1]['judge_at'] and not attempts[1]['agent_at']
        usage = api('execution')['usage']
        assert usage['agents'] == agents + 1 and usage['judges'] == judges + 1
        assert grade['result']['review']['verdict'] != 'ERROR', attempts[1]['problem']
        print('并发重判只调用一次裁判，原结果未被改写', grade['result']['review']['verdict'], flush=True)
    finally:
        if current != original:
            client.limits(current, original['daily_agent'], original['daily_judge'], original['batch_limit'])
            print('已还原项目额度', flush=True)


if __name__ == '__main__':
    check(Workbench(os.environ['AQP_PORT'], os.environ.get('AQP_ADMIN_USER', 'admin'), getpass('项目管理员密码：')))
