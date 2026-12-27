"""在候选版执行知识库原始标注题，验证退回、再审、检索证据与指标。"""
from live_support import *


def decide(item, action, note, reviewer):
    """审核动作绑定具体修订，退回后原记录必须保留。"""
    ref = dict(caseId=item['caseId'],revision=item['revision'])
    api('workflow/reviews',dict(action=action,ref=ref,remark=note),reviewer=reviewer)


def retrieval():
    """仅接受外部知识库提供的原始 JSONL。未找到真实金标时不创建用例。"""
    if (OUT/'revision1.json').exists():
        raise RuntimeError('请核对已有的知识库审核记录')
    source = Path(os.environ['AQP_KB_GOLD_FILE'])
    rows = (json.loads(line) for line in source.read_text(encoding='utf-8').splitlines() if line.strip())
    gold = next(g for g in rows if g.get('expectedDocIds')=='kb-aft-arbitration-003')
    candidate = read('job')['request']['candidate']
    spec = dict(question=gold['question'],must=[],forbid=[],
                criteria=dict(mode='ALL',rules=[],documents={gold['expectedDocIds']:1},k=3))
    first = save('revision1',api('cases',dict(revision=0,spec=spec)))
    decide(first,'SUBMIT','仲裁知识命中文档测试',False)
    decide(first,'REJECT','需要明确标注原始知识用例来源',True)
    spec.update(context=dict(tags='仲裁,检索',basis='知识库 '+source.name+' · '+gold['expectedDocIds']))
    new = save('revision2',api('cases',dict(first,spec=spec)))
    assert new['caseId']==first['caseId'] and new['revision']==first['revision']+1
    decide(new,'SUBMIT','补充来源后重新送审',False)
    decide(new,'APPROVE','对照真实知识标准的文档编号',True)
    snap = save('ragset',group([new],'DATA','知识服务原始标注查验'))
    report = done(save('rag',run([new],snapshotId=snap['id'],versionId=candidate)))
    print([(i['id'],i['value']) for i in report['indicators'] if i['id'] in ('M07','M08','M09')])


if __name__=='__main__':
    retrieval()
