"""按原始两批明细独立复算双版本导出。离线只核对数据一致性，不能替代服务端验签。"""
import json
import math
import sys
from collections import Counter
from recompute_aqp import verify_report


def check(ok, label):
    """首个不一致位置立即终止，避免错误的对照结论继续传播。"""
    if not ok:
        raise ValueError('双版本复算不一致 · ' + label)


def same(a, b):
    """缺失与零严格区分，仅为数值运算保留浮点误差。"""
    return a is b if a is None or b is None else math.isclose(a, b, abs_tol=1e-10)


def decided(trial, version):
    """仅使用有隔离证据、环境相符且已经定案的试次。"""
    result = trial.get('result') or {}
    trace = result.get('trace') or {}
    receipt = trace.get('receipt') or {}
    if (trial['status'] == 'DONE' and result.get('verdict') in ('PASS', 'FAIL')
            and (result.get('review') or {}).get('verdict') != 'ERROR'
            and trace.get('source') == 'ISOLATED' and trace.get('replayed') is False
            and receipt.get('snapshot') == version['manifest']
            and receipt.get('build') == json.loads(version['manifest'])['build']):
        return result['verdict']
    return None


def measures(data, complete, pairs):
    """按每个位置还原两侧指标分母。纳入题数相同也必须核对题目是否相同。"""
    left, right = (data[k]['indicators'] for k in ('left', 'right'))
    check(len(left) == len(right) == len(data['metrics']) == 21, '指标数')
    for i, (a, b, m) in enumerate(zip(left, right, data['metrics']), 1):
        code = f'M{i:02}'
        x, y = set(a['included']), set(b['included'])
        check(a['id'] == b['id'] == m['id'] == code and a['unit'] == m['unit'], code)
        check(x <= {u for u, _, _ in pairs} and y <= {v for _, v, _ in pairs}, code+' 范围')
        check(len(x) == m['leftCount'] and len(y) == m['rightCount'], code+' 样本数')
        check(same(a['value'], m['baseline']) and same(b['value'], m['candidate']), code+' 原值')
        delta = None
        if not complete:
            state = '任务未完整结束'
        elif a['value'] is None or b['value'] is None:
            state = '缺少数据'
        elif a['unit'] != b['unit'] or a['version'] != b['version']:
            state = '口径不同'
        elif any((u in x) != (v in y) for u, v, _ in pairs):
            state = '纳入样本不同'
        elif any(u in x and excluded for u, _, excluded in pairs):
            state = '含不可比试次'
        else:
            delta = b['value'] - a['value']
            better = delta > 0 if i < 16 else delta < 0
            state = '持平' if delta == 0 else '改善' if better else '退化'
        check(same(delta, m['delta']) and state == m['change'], code+' 差值或方向')


def verify_interval(data, done):
    """用实体标签或用例编号重新聚合所有重复位置，有缺项的实体不作推断。"""
    groups = {}
    for t, m in zip(data['left']['detail']['trials'], data['matches']):
        item = t['item']
        tags = (item['spec'].get('context') or {}).get('tags') or ''
        parts = (part.strip() for part in tags.replace('，', ',').split(','))
        entity = next((part[7:].strip() for part in parts if part.startswith('entity=') and part[7:].strip()), None)
        key = ('entity', entity) if entity else ('case', item['caseId'])
        groups.setdefault(key, []).append(m['change'])
    effects = [100 * (v.count('恢复') - v.count('新增失败')) / len(v)
               for v in groups.values() if '不可比' not in v]
    x, n = data['interval'], len(effects)
    check(x['entities'] == len(groups) and x['complete'] == n, '实体数')
    effect = sum(effects) / n if done and n else None
    check(same(effect, x['effect']), '实体等权差')
    low = high = None
    if done and n >= 2:
        width = 200 * math.sqrt(math.log(2 / 0.05) / (2 * n))
        low, high = max(-100, effect-width), min(100, effect+width)
    check(same(low, x['lower']) and same(high, x['upper']), '双侧区间')


def verify_duel(data):
    """重建版本差异、试次映射、转移计数与通过率，拒绝错配或漏行的报告。"""
    job, s = data['job'], data['summary']
    q = job['request']
    left, right = data['left'], data['right']
    base, candidate = data['baseline'], data['candidate']
    a, b = (json.loads(v['manifest']) for v in (base, candidate))
    fields = sorted(k for k in a.keys() | b.keys() if a.get(k) != b.get(k))
    check(fields and fields == sorted(q['variables']), '声明变量')
    check(data['changes'] == [dict(field=k, before=a.get(k), after=b.get(k)) for k in fields], '清单差异')
    check(job['baseRun'] != job['nextRun'] and base['port'] != candidate['port'], '运行与部署')
    for r, name, key in [(left, 'baseline', 'base'), (right, 'candidate', 'next')]:
        verify_report(r)
        run, v = r['detail']['run'], data[name]
        p = run['plan']
        check(not r['reviewable'] and run['status'] == job[key+'State'] and run['id'] == job[key+'Run'], key)
        check(q[name] == v['id'] and p['comparison'] == dict(id=job['id'], side=name.upper(), versionId=v['id']), name)
        check(p['agentPort'] == v['port'] and p['environment']['agent'] == v['manifest']
              and p['build'] == json.loads(v['manifest'])['build'], name+' 部署')
    p, t = (r['detail']['run']['plan'] for r in (left, right))
    req = p['request']
    check(req == t['request'] and req['snapshotId'] == q['snapshotId'] and p['grader'] == t['grader'], '冻结输入')
    check(all(p['environment'][k] == t['environment'][k] for k in ('binding', 'policy', 'judge')), '控制项')
    n = req['repeats']
    check(n == q['repeats'] and s['total'] == len(data['matches']) == n * len(req['items']), '规模')
    labels = {('FAIL', 'PASS'): '恢复', ('PASS', 'FAIL'): '新增失败',
              ('PASS', 'PASS'): '均通过', ('FAIL', 'FAIL'): '均失败'}
    counts, pairs = Counter(), []
    for i, m in enumerate(data['matches']):
        u, v = (r['detail']['trials'][i] for r in (left, right))
        label = labels.get((decided(u, base), decided(v, candidate)), '不可比')
        check(m['position'] == u['position'] == v['position'] == i+1 and m['repeat'] == i % n+1, '序号')
        check(u['item'] == v['item'] == req['items'][i//n], '修订')
        check(m['before'] == u['id'] and m['after'] == v['id'] and m['change'] == label
              and bool(m['reason']) == (label == '不可比'), '配对 '+str(i+1))
        pairs.append((u['id'], v['id'], label == '不可比'))
        counts[label] += 1
    total = len(pairs) - counts['不可比']
    check(total == s['comparable'], '可比样本')
    for k, label in zip(('improved', 'regressed', 'bothPass', 'bothFail'), labels.values()):
        check(s[k] == counts[label], k)
    for k, label in [('baseRate', '新增失败'), ('nextRate', '恢复')]:
        rate = 100 * (counts['均通过'] + counts[label]) / total if total else None
        check(same(s[k], rate), k)
    done = job['baseState'] == job['nextState'] == 'DONE'
    measures(data, done, pairs)
    verify_interval(data, done)
    return dict(counts)


if __name__ == '__main__':
    if len(sys.argv) < 2:
        raise SystemExit('用法 python3 -B scripts/recompute_duel.py 对比报告.json')
    for path in sys.argv[1:]:
        with open(path, encoding='utf-8') as stream:
            print(path, '复算一致', verify_duel(json.load(stream)))
