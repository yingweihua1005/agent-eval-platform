"""读取隔离验收项目的原始报告，在另一控制实例复核终态并离线重算。"""
from collections import Counter
from live_support import *
from recompute_duel import verify_duel, verify_report


def audit():
    """对受测端回执、真实裁判请求、指标归档和配对归属分别核账。"""
    catalog = save('final-catalog',api('duels'))
    summary = dict(turns={}, judges=[], missing=[], pairs={}, runs=[],counts=Counter())
    for item in api('runs'):
        rid = item['id']
        report = save('run-'+rid,api('workflow/reports/'+rid))
        record = report['detail']['run']
        if record['status'] not in ('DONE','CANCELLED'):
            raise RuntimeError('请在全部运行结束后核对')
        verify_report(report)
        assert api('runs/'+rid+'/metrics',peer=True)==report['indicators']
        assert len(report['indicators'])==21
        summary['runs'].append(rid)
        for trial in report['detail']['trials']:
            result = trial.get('result') or {}
            summary['counts'][result.get('verdict',trial['status'])] += 1
            if not result:
                assert trial['status']=='CANCELLED'
                continue
            trace = result.get('trace') or {}
            if not trace.get('receipt'):
                summary['missing'].append(trial['id'])
                assert result['verdict'] not in ('PASS','FAIL')
                continue
            assert trace['source']=='ISOLATED' and not trace['replayed']
            assert trace['receipt']['snapshot']==record['plan']['environment']['agent']
            summary['turns'].setdefault(str(record['plan']['agentPort']),[]).append(trace['turnId'])
            if result.get('review'):
                review = result['review']
                if review.get('billing') and review['billing'].get('requestId'):
                    summary['judges'].append([review['model'],review['billing']['requestId']])
    for job in catalog['jobs']:
        path = 'duels/'+job['id']
        z = save('duel-'+job['id'],api(path))
        peer = api(path,peer=True)
        for k in ('matches','metrics','changes','interval'):
            assert peer[k]==z[k]
        summary['pairs'][job['id']] = verify_duel(z)
    save('issues',api('workflow/issues'))
    save('health',api('quality?samples=false')['health'])
    save('audit',summary)
    print('批次',len(summary['runs']),'双版本',len(summary['pairs']),'初判回执',len(summary['judges']),summary['counts'])


if __name__=='__main__':
    audit()
