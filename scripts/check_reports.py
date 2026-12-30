"""在空闲的真实工作台逐页读取历史、复算完整报告并核对每日统计。只使用查询接口。"""
from collections import Counter, defaultdict
from getpass import getpass
import os
from check_execution import Workbench
from recompute_aqp import verify_report


def pages(api, daily=False):
    """逐页遍历，防止翻页重复、遗漏或列表总数被最近批次上限截断。"""
    rows = []
    for page in range(10000):
        data = api(f'console/history?page={page}&limit=10&daily={str(daily).lower()}')
        rows.extend(data['items'])
        if len(rows) >= data['total']:
            assert len(rows) == data['total']
            return rows
        assert len(data['items']) == 10
    raise AssertionError('记录超过本验收脚本的逐页检查上限')


def check(api):
    """跨接口检查日趋势、单批、单项纳入清单与原始数据。运行中批次只检查可见性。"""
    records = pages(api)
    assert len({r['id'] for r in records}) == len(records)
    # 同时覆盖空库和末页之后的查询，避免把越界页悄悄当成首页。
    assert not api(f'console/history?page={len(records)}&limit=1')['items']
    for query in ('limit=0','limit=51','page=-1','from=123&until=100','status=abc','daily=true&status=RUNNING'):
        api('console/history?'+query, status=422)
    grouped = defaultdict(Counter)
    verified = 0
    for row in records:
        if row['status'] not in ('DONE', 'CANCELLED'):
            continue
        run = row['id']
        result = api('workflow/reports/' + run)
        verify_report(result)
        counts = result['counts']
        assert row['total'] == sum(counts.values())
        for field, verdict in [('passed','PASS'),('failed','FAIL'),('undecided','UNKNOWN'),('errors','ERROR'),('cancelled','CANCELLED')]:
            assert row[field] == counts.get(verdict, 0)
        if row['status'] == 'DONE':
            day = (row['created'] + 28800000) // 86400000
            grouped[day].update({key: row[key] for key in ['passed','failed','errors','undecided','total']})
            grouped[day]['batches'] += 1
        verified += 1
    trend = pages(api, True)
    assert len(trend) == len(grouped)
    for row in trend:
        assert row['day_no'] in grouped
        for key, count in grouped[row['day_no']].items():
            assert row[key] == count
    if records:
        run = records[0]['id']
        hit = api('console/history?limit=1&q='+run)
        assert hit['total'] == 1 and hit['items'][0]['id'] == run
        detail = api('workflow/reports/' + run)
        metrics = api('runs/' + run + '/metrics')
        assert metrics == detail['indicators']
        first = api('runs/' + run + '/metrics/M19/items?limit=1')
        assert first['total'] == len(detail['detail']['trials'])
        assert first['items'][0]['trial'] == detail['detail']['trials'][0]
    print(f'批次 {len(records)}，逐份复算 {verified}，每日统计 {len(trend)} 天')


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('验收不得禁用断言')
    check(Workbench(int(os.environ['AQP_PORT']), 'evaluator', getpass('评测员口令：')).api)
