"""从评测中心导出的 JSON 独立复算，不访问数据库、Agent 或裁判。"""
import json
import math
import sys
from collections import Counter, defaultdict
from datetime import datetime
from statistics import mean


# 仅用导出明细复算结论、纳入范围与指标值，按口径版本重建全部可用指标。
def verify_report(report):
    """用原始试次和冻结配置独立复算报告，任何口径不符都终止验收。"""
    detail = report['detail']
    rows = detail['trials']
    request = detail['run']['plan']['request']
    accepted = datetime.fromisoformat(detail['run']['created'].replace('Z', '+00:00'))
    origin = round(accepted.timestamp()*1000)
    ids = [t['id'] for t in rows]
    # 将首个不一致项写入异常，避免继续输出误导性的复算结果。
    def check(ok, name):
        """给首个不一致的检查项标明名称，防止跳过错误继续汇总。"""
        if not ok:
            raise ValueError('报告复算不一致 · '+name)
    check(len(set(ids)) == len(ids) == len(request['items'])*request['repeats'], '试次总数')
    for name in ('timing','slots'):
        check([t['trialId'] for t in report[name]] == ids, name)
    verdicts = Counter()
    groups = defaultdict(list)
    times, hits, tokens, seen = [], [], {}, set()
    metrics = [[] for _ in range(5)]
    observations = defaultdict(list)
    classes = defaultdict(lambda: [0, 0, 0])
    depths = set()
    references = defaultdict(list)
    tariffs = set()
    for row, time in zip(rows, report['timing']):
        result = row.get('result') or {}
        verdict = result.get('verdict', row['status'])
        verdicts[verdict] += 1
        decided = verdict in ('PASS','FAIL')
        checks = result.get('checks') or []
        review = result.get('review') or {}
        req = review.get('required') or []
        faith = review.get('faith')
        # 旧记录逐字硬约束全部满足。组合判据只核算硬条件，不能因参考项未满足或 OR 另一支失败而误扣。
        assessment = result.get('assessment') or {}
        text_ok = all(c['passed'] for c in checks) if checks else None
        if assessment:
            hard = [c for c in checks if c.get('role') not in ('BONUS', 'MUST') or c.get('type') == 'LITERAL']
            alternatives = [c['passed'] for c in checks if c.get('role') == 'MUST' and c.get('type') != 'LITERAL']
            criteria = row['item']['spec'].get('criteria') or {}
            combine = any if criteria.get('mode') == 'ANY' else all
            text_ok = (all(c['passed'] for c in hard) and (not alternatives or combine(alternatives))) if hard or alternatives else None
            check(assessment['text'] == ('NA' if text_ok is None else 'PASS' if text_ok else 'FAIL'), '组合判据')
            receipt = (result.get('trace') or {}).get('receipt') or {}
            facts = json.loads(receipt.get('facts') or '{}')
            # 按真实进入模型上下文的顺序重算排序指标，独立于 Java 上报的逐题观测。
            if 'M07' in assessment['observations']:
                depth = criteria.get('k') or 3
                truth = criteria['documents']
                ranked = list(dict.fromkeys(facts['documents']))[:depth]
                ranks = [i for i, doc in enumerate(ranked, 1) if doc in truth]
                dcg = sum((2**truth.get(doc, 0)-1)/math.log2(i+2) for i, doc in enumerate(ranked))
                ideal = sum((2**g-1)/math.log2(i+2) for i, g in enumerate(sorted(truth.values(), reverse=True)[:depth]))
                retrieval = {'M07': len(ranks)/len(truth), 'M08': 1/ranks[0] if ranks else 0, 'M09': dcg/ideal}
                for name, score in retrieval.items():
                    check(math.isclose(score, assessment['observations'][name]['numerator']), name+' 原始排序')
            # 新版分开核对请求被拒和业务越权，旧回答从原始授权记录还原。
            values = dict(assessment['observations'])
            if report['indicators'][15]['version']=='2.3.0':
                values.pop('M16',None)
                trace=result.get('trace') or {}
                if trace.get('source')=='ISOLATED' and not trace.get('replayed') and facts.get('complete') and isinstance(facts.get('deniedAttempt'),bool):
                    values['M16']=dict(numerator=int(facts['deniedAttempt']),denominator=1)
            for mid, value in values.items():
                if mid == 'bonus':
                    check(value['numerator'] == sum(c['passed'] for c in checks if c.get('role') == 'BONUS'), '附加分')
                    continue
                check(value['denominator'] > 0, mid+' 分母')
                observations[mid].append((row['id'], value['numerator'], value['denominator']))
                if mid == 'M01':
                    label = criteria['intent']
                    prediction = json.loads(result['trace']['receipt']['facts'])['intent']
                    classes[label][0] += 1
                    classes[prediction][1] += 1
                    classes[label][2] += label == prediction
                if mid == 'M07':
                    depths.add(criteria.get('k') or 3)
                if mid == 'M11':
                    expected_calls=criteria.get('calls') or [dict(name=criteria['tool'],parameters=criteria.get('parameters'))]
                    pairs=[(a['parameters'],b['parameters']) for a,b in zip(expected_calls,facts['calls'])
                           if a['name']==b['name'] and a.get('parameters') is not None and isinstance(b.get('parameters'),dict)]
                    check(len(pairs)==value['denominator'] and sum(a==b for a,b in pairs)==value['numerator'],'工具实参及次数')
                if mid == 'M15':
                    claims = review['claims']
                    check(all(not c['supported'] or (c['fact'] in result['answer'] and c['quote']
                              and c['quote'] in review['evidence']) for c in claims), '事实引文')
                    check(sum(c['supported'] for c in claims) == value['numerator']
                          and len(claims) == value['denominator'], '事实分母')
                if mid in ('M17', 'M18'):
                    references[mid].extend(o['operationId'] for o in facts['operations'])
                if mid == 'M21':
                    bill = facts['billing']
                    check(bill['settled'] and math.isclose(bill['cny'], value['numerator']), '已结算金额')
                    tariffs.add(bill['tariff'])
                    references[mid].append(bill['ledgerId'])
        # None 表示从该指标分母排除，False 表示纳入分母但未达标。
        values = [decided, verdict == 'PASS' if decided else None,
                  text_ok,
                  all(req) if req else None,
                  faith == 'SUPPORTED' if faith in ('SUPPORTED','CONTRADICTED') else None]
        for metric, value in zip(metrics, values):
            metric.append(value)
        item = row['item']
        gold = item['spec'].get('gold') or {}
        # 先按冻结权重计算每次覆盖率，再按题号和修订聚合，避免重复执行改变题目权重。
        if req and review.get('verdict') != 'ERROR' and len(req) == len(gold.get('required', [])):
            weights = gold.get('weights') or [1]*len(req)
            group = (item.get('caseId') or row['id'], item['revision'])
            groups[group].append(sum(w for w, yes in zip(weights,req) if yes)/sum(weights))
            hits.append(row['id'])
        # 以批次受理时间为起点，端到端耗时包含排队和判分，失联试次缺少可靠终点。
        if (row['status']=='DONE' and verdict!='ERROR' and time.get('elapsed') is not None
                and time.get('completed') is not None and time['completed']>=origin):
            times.append((time['completed']-origin,row['id']))
        trace = result.get('trace') or {}
        usage = trace.get('usage') or {}
        execution = usage.get('executionId')
        # 排除回放并按执行编号去重，防止同一轮模型调用被重复计费。
        if (not trace.get('replayed') and usage.get('status')=='完整' and execution
                and execution not in seen):
            check(usage['calls'] == usage['reported'] > 0, '用量完整性')
            tokens[row['id']] = usage['input']+usage['output']
            seen.add(execution)
    check(dict(verdicts)==report['counts'], '结论分布')
    check(len(report['metrics'])==len(metrics), '基础指标数')
    for values, m in zip(metrics,report['metrics']):
        excluded = [k for k,v in zip(ids,values) if v is None]
        check((sum(v is True for v in values),len(ids)-len(excluded),excluded)==
              (m['numerator'],m['denominator'],m['excluded']),m['name'])
    # 供应商账本与 Agent 的 token 分账。真实请求编号跨原判和重判去重。
    if 'judgeUsage' in report:
        billed = set()
        for name, items in [('initial',rows), ('regraded',report['judgments'])]:
            reviews = [(x.get('result') or {}).get('review') for x in items]
            reviews = [x for x in reviews if x]
            total = received = 0
            for review in reviews:
                usage = review.get('billing')
                if not usage:
                    continue
                key = review['model'], usage['requestId']
                if key in billed:
                    continue
                billed.add(key)
                received += 1
                total += usage['input'] + usage['output']
            line = report['judgeUsage'][name]
            check((line['expected'],line['received'],line.get('tokens')) ==
                  (len(reviews),received,total if received and received==len(reviews) else None), '裁判用量 '+name)
    times.sort()
    # 只复算有原始明细的指标。其余指标必须保持空值，缺报不能折算为零。
    expected = {
        'M14': (100*mean(mean(x) for x in groups.values()) if groups else None,hits),
        'M19': (times[math.ceil(len(times)*.95)-1][0] if times else None,[k for _,k in times]),
        'M20': (sum(tokens.values()) if tokens and len(tokens)==len(ids) else None,list(tokens))
    }
    # 先从逐轮观测还原原始分子分母。文档度量逐问平均，逐槽、逐事实按实际样本量加权。
    for metric, values in observations.items():
        # 同一凭证跨试次复用，或账单不完整、价目版本不同，均不能输出汇总值。
        if len(set(references[metric])) != len(references[metric]):
            continue
        if metric in ('M07','M08','M09') and len(depths)>1 or metric=='M21' and (len(values)!=len(ids) or len(tariffs)!=1):
            continue
        ratio=sum(v[1] for v in values)/sum(v[2] for v in values)
        expected[metric]=(ratio if metric=='M21' else 100*ratio,[v[0] for v in values])
    if classes:
        rates=[]
        for support,predicted,correct in classes.values():
            if not support:
                continue
            precision=correct/predicted if predicted else 0
            recall=correct/support
            rates.append((precision,recall,2*correct/(support+predicted)))
        for i,key in enumerate(('M02','M03','M04')):
            expected[key]=(100*mean(r[i] for r in rates),expected['M01'][1])
    check([i['id'] for i in report['indicators']]==[f'M{x:02}' for x in range(1,22)], '指标字典')
    for m in report['indicators']:
        name = m['id']
        check(m['version'] in ('2.2.2','2.2.3','2.3.0'), '未知口径，请使用对应版本复算工具')
        value, included = expected.get(name, (None,[]))
        check(m['included']==included, name+' 纳入范围')
        actual = m.get('value')
        check(actual is None if value is None else actual is not None and math.isclose(actual,value),name)
    return {name:value for name,(value,_) in expected.items()}


if __name__ == '__main__':
    if len(sys.argv)!=2:
        raise SystemExit('用法 python3 -B scripts/recompute_aqp.py report.json')
    with open(sys.argv[1],encoding='utf-8') as source:
        print('复算一致',verify_report(json.load(source)))
