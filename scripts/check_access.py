"""在已部署工作台用真实管理员测试成员全生命周期。仅创建一个验收账号，结束时停用。"""
import base64
import json
import os
import secrets
import uuid
from getpass import getpass

from playwright.sync_api import expect, sync_playwright

ORIGIN = 'http://127.0.0.1:' + str(int(os.environ['AQP_PORT']))
API = ORIGIN + '/aqp/v1/'
if not __debug__:
    raise RuntimeError('验收不得关闭断言')


def login(browser, name, password, route):
    """使用独立浏览器会话测试真实登录，不写入持久化配置。"""
    page = browser.new_page(viewport={'width': 1400, 'height': 900})
    page.set_default_timeout(10000)
    page.goto(ORIGIN + '/#' + route)
    page.fill('#account', name)
    page.fill('#password', password)
    page.click('#enter')
    expect(page.locator('#user')).to_have_attribute('data-actor', name)
    return page


def request(page, path, status=200, body=None, headers=None):
    """只输出接口和状态，不把响应中的成员资料和业务内容写入日志。"""
    url = API + path
    extra = {'X-AQP': '1', 'Idempotency-Key': str(uuid.uuid4()), **(headers or {})}
    reply = (page.request.get(url, headers=extra) if body is None
             else page.request.post(url, headers=extra, data=body))
    assert reply.status == status, (path, reply.status, status)
    return reply.json() if reply.body() else None


def rejected(page, name, password):
    """用明确的旧凭据核对失效，不能退回到浏览器会话。"""
    auth = base64.b64encode((name + ':' + password).encode()).decode()
    request(page, 'workflow', 401, headers={'Authorization': 'Basic ' + auth})


def check(browser, account, password):
    """走查配置、版本冲突、越权拒绝、密码轮换、角色切换和停用后的会话。"""
    admin = login(browser, account, password, 'management')
    expect(admin.locator('main h1:visible')).to_have_text('系统管理')
    assert admin.evaluate('document.body.scrollWidth <= innerWidth')
    settings = 'management/settings'
    users = 'management/users'
    data = request(admin, settings)
    assert all('password_hash' not in u for u in data['users'])
    assert any(u['username'] == account and u['role_code'] == 'admin' for u in data['users'])
    request(admin, settings, 403, headers={'X-AQP-Project': str(uuid.uuid4())})
    request(admin, 'console/inspections', 403, {})
    request(admin, users, 400, {'role': 'owner'})
    # 不改项目或连接的实际取值，只验证旧版本会被拒绝，验签仍使用真实 Agent。
    p = data['project']
    form = dict(key=p['project_key'], name=p['name'], description=p['description'], revision=p['revision'])
    request(admin, 'management/project', 409, dict(form, revision=p['revision'] + 1))
    for t in data['agents']:
        entry = dict(port=t['port'], environment=t['environment_name'], timeout=t['timeout_seconds'], generation=t['generation'])
        request(admin, 'management/connection', 409, dict(entry, generation=entry['generation'] + 1))
        request(admin, 'management/connection', 400, dict(entry, timeout=91))
        if t['enabled']:
            probe = request(admin, 'duels/targets/' + t['target_id'] + '/probe')
            assert probe['manifest'] and probe['target']['port'] == t['port']
    print('管理页、跨项目拒绝、参数校验、版本冲突及真实目标验签通过', flush=True)
    name = 'accept.' + secrets.token_hex(6)
    label = '项目权限验收'
    # 创建和个人改密使用不足 16 位的随机口令，重置时同时覆盖原表单、接口和登录头的长度限制。
    first, second, third = secrets.token_urlsafe(9), secrets.token_urlsafe(10), secrets.token_urlsafe(768)

    def member():
        """按本轮随机用户名查找版本，禁止变更其他人的账号。"""
        return next((u for u in request(admin, settings)['users'] if u['username'] == name), None)

    def change(role, secret='', enabled=True):
        """用真实管理接口更新本轮账号，保留版本检查。"""
        u = member()
        assert u['display_name'] == label
        form = dict(username=name, displayName=label, enabled=enabled, role=role,
                    revision=u['revision'], password=secret)
        request(admin, users, body=form)
        return form

    assert member() is None
    try:
        admin.click('[data-act=mg-user][data-id=""]')
        admin.fill('#mgLogin', name)
        admin.fill('#mgDisplay', label)
        admin.fill('#mgSecret', first)
        admin.click('[data-act=mg-save-user]')
        expect(admin.locator('tr').filter(has_text=name).first).to_be_visible()
        assert member()['role_code'] == 'viewer'
        viewer = login(browser, name, first, 'human')
        expect(viewer.locator('#side a[href="#management"],[data-act=handoff]')).to_have_count(0)
        request(viewer, settings, 403)
        request(viewer, 'console/handoffs', 403, {})
        request(viewer, 'console/inspections', 403, {})
        request(viewer, 'runs', 403, {})
        old = change('evaluator')
        request(admin, users, 409, old)
        request(admin, users, 409, dict(old, revision=0, password=first))
        request(viewer, 'workflow', 401)
        editor = login(browser, name, first, 'human')
        expect(editor.locator('[data-act=handoff]')).to_be_visible()
        request(editor, 'duels/targets', 403, {})
        request(editor, 'console/inspections', 403, {})
        message = request(editor, 'console/handoffs', 422, dict(alias=name, question='请联系 person@example.invalid', answer='已知悉'))
        assert '脱敏' in message['message'] and '@' not in message['message']
        request(editor, 'password', body=dict(old=first, next=second))
        request(editor, 'workflow', 401)
        rejected(editor, name, first)
        editor = login(browser, name, second, 'human')
        change('reviewer', third)
        request(editor, 'workflow', 401)
        rejected(editor, name, second)
        reviewer = login(browser, name, third, 'human')
        assert request(reviewer, 'workflow')['member']['role'] == 'reviewer'
        request(reviewer, 'console/handoffs', 403, {})
        request(reviewer, 'console/inspections', 400, {})
        request(reviewer, settings, 403)
        change('viewer', enabled=False)
        request(reviewer, 'workflow', 401)
        rejected(reviewer, name, third)
        logs = request(admin, settings)['logs']
        assert any(l['actor'] == name and l['status_code'] == 403 for l in logs)
        assert any(l['actor'] == account and l['object_key'] == name for l in logs)
        assert all(v not in json.dumps(logs) for v in (password, first, second, third, 'person@example.invalid'))
        print('四角色、改权、改密、重置、停用、会话撤销、接管脱敏和日志核对通过')
    finally:
        if member() and member()['enabled']:
            change('viewer', enabled=False)
        if member():
            assert not member()['enabled']
            print('已停用本轮验收账号', name)


if __name__ == '__main__':
    with sync_playwright() as pw:
        instance = pw.chromium.launch(channel=os.environ.get('AQP_BROWSER_CHANNEL', 'chrome'), headless=True)
        try:
            check(instance, os.environ.get('AQP_ADMIN_USER', 'admin'), getpass('当前项目管理员密码：'))
        finally:
            instance.close()
