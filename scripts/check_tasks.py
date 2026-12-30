"""在已运行的真实工作台核对各菜单。使用查询、预览和取消，不创建评测或更改项目配置。"""
import os
from playwright.sync_api import expect, sync_playwright
from check_workbench import PAGES
from live_support import login, ORIGIN, click, shot


def close_dialog(p):
    """关闭确认窗口并等待退出，防止下个动作误触提交。"""
    p.locator('#modal [data-act=close]').first.click()
    expect(p.locator('#modal')).not_to_be_visible()


def open_page(p, path):
    """按菜单地址打开页面，等待实际业务标题，避免将前一页当成目标页。"""
    p.goto(ORIGIN+'/#'+path)
    expect(p.locator('main h1:visible')).to_have_text(PAGES[path])


def check_collection(p, path):
    """逐集检查真实问题、筛选、选题、试跑计划和历史快照，所有写入都在确认前取消。"""
    sets=p.locator('.set-list')
    if sets.count():
        sets.locator('summary').click()
        links=sets.locator('tbody td:first-child a')
        targets=[link.get_attribute('href') for link in links.all()]
    else:
        targets=[p.locator('.set-tabs a').first.get_attribute('href')]
    assert targets
    for href in targets:
        p.goto(ORIGIN+'/'+href)
        expect(p.locator('.set-tabs a').first).to_have_attribute('href',href)
        rows=p.locator('#setRows tr[data-case]')
        if not rows.count():
            expect(p.locator('.set-page')).to_contain_text('还没有题目')
            print(path,'空集已核对')
            continue
        shot(p,path)
        search=p.locator('#setSearch')
        search.fill('不存在的查找条件000')
        expect(p.locator('#setEmpty')).to_be_visible()
        search.fill('')
        p.select_option('#setState',index=1)
        expect(rows.first).to_be_visible()
        p.select_option('#setState',index=0)
        p.select_option('#setCategory',index=1)
        expect(rows.first).to_be_visible()
        p.select_option('#setCategory',index=0)
        first=rows.first
        title=first.locator('.case-name button').inner_text()
        first.locator('.set-ops [data-act=view]').click()
        expect(p.locator('#modal')).to_contain_text(title)
        expect(p.locator('#modal .expected-box')).to_contain_text('判分方式')
        close_dialog(p)
        p.locator('.set-tools summary').click()
        click(p,'从用例库选择')
        expect(p.locator('#modal [name=member]:checked')).to_have_count(rows.count())
        p.locator('#modal [data-filter-table]').fill(title[:6])
        expect(p.locator('#modal tbody tr:visible').first).to_contain_text(title[:6])
        close_dialog(p)
        first.locator('[data-act=set-remove]').click()
        expect(p.locator('#modal')).to_contain_text('仅从')
        close_dialog(p)
        if first.locator('[name=setCase]').count():
            first.locator('[name=setCase]').check()
            expect(p.locator('#setSelected')).to_be_enabled()
            search.fill('不存在的查找条件000')
            expect(p.locator('#setSelected')).to_be_disabled()
            search.fill('')
            first.locator('[data-act=set-one]').click()
            expect(p.locator('#modal')).to_contain_text('确认运行 1 次')
            close_dialog(p)
        if path=='GOLD':
            search.fill('sum_amounts')
            expect(p.locator('#setRows tr[data-case]:visible').first).to_contain_text('184')
            search.fill('')
            click(p,'保存版本')
            expect(p.locator('#modal')).to_contain_text('确认保存版本')
            close_dialog(p)
            p.set_viewport_size({'width':390,'height':844})
            assert p.evaluate('document.body.scrollWidth <= innerWidth')
            p.evaluate('window.scrollTo(0,0)')
            expect(first).to_be_in_viewport()
            p.locator('.set-limits summary').click()
            expect(p.locator('#setCategory')).to_be_visible()
            p.locator('.set-limits summary').click()
            shot(p,'gold-phone')
            p.set_viewport_size({'width':1500,'height':995})
        count=rows.count()
        p.locator('.set-tabs a').last.click()
        expect(p.locator('.set-tabs a').last).to_have_attribute('aria-current','page')
        snapshots=p.locator('.set-page > .tbl tbody a')
        versions=[a.get_attribute('href') for a in snapshots.all()]
        for version in versions:
            p.goto(ORIGIN+'/'+version)
            expect(p.locator('.set-page .tip a')).to_have_attribute('href',href)
            expect(p.locator('#setRows')).to_be_visible()
            expect(p.locator('[data-act=set-remove]')).to_have_count(0)
            p.locator('.set-page .tip a').click()
            expect(p.locator('.set-tabs a').first).to_have_attribute('aria-current','page')
        print(path,'已核对',count,'题和',len(versions),'个历史版本')


def task(p,path):
    """执行对应菜单的日常查看操作，不触发付费请求、状态流转或分流。"""
    open_page(p,path)
    if path=='home':
        p.locator('.shortcuts a[href="#GOLD"]').click()
        expect(p.locator('#setSearch')).to_be_visible()
        p.locator('#side [aria-label="展开或收起分析报告"]').click()
        p.locator('#side [data-id=history]').click()
        expect(p.locator('#batchQ')).to_be_visible()
        p.locator('.lookup').click()
        p.fill('#lookup','人工质检')
        p.locator('#found [data-id=human]').click()
        expect(p.locator('#inspectTable')).to_be_visible()
    elif path in ('DATA','GOLD','REGRESSION'):
        check_collection(p,path)
    elif path in ('bank','review'):
        # 同一工具对应多道题，使用题干中的两个金额定位报价，不依赖题库排序。
        p.fill('#search','sum_amounts')
        row=p.locator('#page tbody tr:visible').filter(has_text='a=238').filter(has_text='b=46').first
        expect(row).to_contain_text('284')
        row.locator('[data-act=view]').first.click()
        expect(p.locator('#modal .expected-box')).to_contain_text('工具调用')
        expect(p.locator('#modal .expected-box')).to_contain_text('284')
        close_dialog(p)
    elif path=='import':
        click(p,'填入示例')
        click(p,'检查导入数据')
        expect(p.locator('#preview')).to_contain_text('共 1 项')
    elif path=='test':
        click(p,'填入报价示例')
        expect(p.locator('#must')).to_have_value('284')
        p.select_option('#repeats','2')
        expect(p.locator('#quickPreview')).to_contain_text('预计问答 2 次')
        p.locator('#goldMode').click()
        expect(p.locator('#modeHelp')).to_contain_text('裁判模型')
        p.locator('#textMode').click()
    elif path in ('run','duels'):
        if path=='duels':
            p.fill('#dvTitle','查看计划')
            p.select_option('#dvSuite',index=1)
            p.select_option('#dvN','2')
        else:
            p.select_option('#scope',index=1)
        p.locator('#scopePreview > details > summary').click()
        expect(p.locator('#scopePreview tbody tr').first).to_be_visible()
        if path=='duels':
            p.locator('[data-act=dv-diff]').click()
            expect(p.locator('#modal')).to_contain_text('声明实验变量')
        else:
            click(p,'运行全量')
            expect(p.locator('#modal')).to_contain_text('确认运行')
        close_dialog(p)
    elif path in ('records','history','trends'):
        click(p,'近 7 天')
        expect(p.locator('#batchFrom')).not_to_have_value('')
        click(p,'重置')
        expect(p.locator('#batchFrom')).to_have_value('')
        if path=='records':
            p.locator('[data-id^="run/"]').first.click()
            expect(p.locator('#quick')).to_be_visible()
        else:
            p.locator('.batch-list tbody button').first.click()
            expect(p.locator('#trialDetails' if path=='history' else '#batchStatus')).to_be_visible()
    elif path=='quality':
        p.locator('#lowSamples').click()
        expect(p.locator('#sampleFilter')).to_have_value('BAD')
        click(p,'清空筛选')
        expect(p.locator('#sampleFilter')).to_have_value('')
    elif path=='human':
        p.locator('#inspectTable [data-filter-table]').fill('不匹配的关键词000')
        expect(p.locator('#inspectTable .filter-count')).to_contain_text('匹配 0 条')
        p.locator('#inspectTable [data-filter-table]').fill('')
        p.locator('[data-act=inspect]').first.click()
        expect(p.locator('#modal')).to_be_visible()
        close_dialog(p)
    elif path=='business':
        expect(p.locator('#policyVersion')).to_be_visible()
        if p.locator('#businessForm').count():
            p.locator('summary').filter(has_text='登记并启动实验').click()
            p.select_option('#businessForm select','BAD')
            expect(p.locator('#businessForm select')).to_have_value('BAD')
        else:
            p.locator('#page [data-id=experiment]').click()
            expect(p.locator('#experimentForm')).to_be_visible()
    elif path in ('experiment','baseline'):
        el=p.locator('#base_topK' if path=='baseline' else '#b_topK')
        original=el.input_value()
        el.fill('4' if p.locator('#a_topK' if path=='experiment' else '#base_topK').input_value()!='4' else '5')
        expect(p.locator('#profileDiff')).to_contain_text('返回条数')
        p.locator('#undoProfile').click()
        expect(el).to_have_value(original)
    elif path in ('judge','retrieval'):
        p.select_option('#chooseReport',index=1)
        expect(p.locator('#chooseReport')).to_have_value(p.locator('#chooseReport option').nth(1).get_attribute('value'))
        p.locator('#page [data-filter-table]').first.fill('不存在的条件000')
        expect(p.locator('#page .filter-count')).to_contain_text('匹配 0 条')
    elif path=='release':
        p.locator('.heading [data-id=REGRESSION]').click()
        expect(p.locator('#setSearch')).to_be_visible()
    elif path in ('basecase','badcase','fullcase'):
        # 按项目实际保护范围打开原题。没有保护项时应显示直接可用的后续引导。
        if p.locator('.reg-items').count():
            p.locator('.reg-items [data-act=view]').first.click()
            expect(p.locator('#modal')).to_contain_text('标准答案与预期结果')
            close_dialog(p)
        else:
            expect(p.locator('.next-action')).to_be_visible()
    elif path=='issues':
        if not p.locator('#issueQuery').count():
            expect(p.locator('.next-action')).to_be_visible()
            return
        p.fill('#issueQuery','不匹配的词000')
        expect(p.locator('#issueCount')).to_have_text('匹配 0 条')
        p.fill('#issueQuery','')
        if p.locator('[data-issue]').count():
            p.select_option('#issueState',index=1)
            expect(p.locator('[data-issue]:visible').first).to_be_visible()
            p.locator('[data-issue]:visible td:first-child button').first.click()
            expect(p.locator('.issue-evidence')).to_be_visible()
            p.locator('.issue-evidence .bar [data-act=origin]').click()
            expect(p.locator('#modal')).to_contain_text('实际回答')
            close_dialog(p)
    elif path in ('repairs','verification'):
        if p.locator('[data-issue]').count():
            p.locator('[data-issue] td:last-child button').first.click()
            expect(p.locator('.issue-evidence')).to_be_visible()
            expect(p.locator('.next-action')).to_contain_text('下一步')
        else:
            expect(p.locator('.next-action')).to_be_visible()
    elif path=='targets':
        p.locator('#page [data-filter-table]').fill('8080')
        p.locator('[data-act=dv-version]:visible').first.click()
        expect(p.locator('#modal')).to_be_visible()
        close_dialog(p)
    elif path=='ops':
        for probe in p.locator('[data-act=probe]').all():
            probe.click()
            expect(p.locator('#modal')).to_contain_text('签名验证通过')
            close_dialog(p)
    elif path=='audit':
        if p.locator('[data-act=audit-page]').count():
            p.locator('[data-act=audit-page]').first.click()
            expect(p.locator('#auditRows')).to_contain_text('第 2 /')
        p.select_option('#auditKind',index=1)
        p.fill('#auditFilter','不匹配的词000')
        expect(p.locator('#auditRows')).to_contain_text('暂无记录')
        p.fill('#auditFilter','')
        expect(p.locator('#auditRows tbody tr').first).not_to_contain_text('暂无记录')
    else:
        raise AssertionError(path)


def check_sources():
    """用原批次核对操作记录、人工质检时间，并逐条复算可供分析的样本数。"""
    from live_support import api
    from check_reports import pages
    runs={r['id']:r for r in pages(api)}
    events=[e for e in api('console/audit') if e['kind']=='评测批次' and e['source'] in runs]
    assert events and all(e['event_ms']==runs[e['source']]['created'] for e in events)
    samples=[]
    for page in range(len(runs)+1):
        batch=api('console/inspections?kind=TRIAL&page='+str(page))
        samples.extend(batch[:25])
        if len(batch)<=25:
            break
    assert samples and all(s['event_ms']==runs[s['batch']]['created'] for s in samples)
    for key,r in runs.items():
        if r['status']!='DONE':
            continue
        trials=api('workflow/reports/'+key)['detail']['trials']
        assert r['judge_count']==sum(bool((t.get('result') or {}).get('review')) for t in trials)
        assert r['retrieval_count']==sum(bool((t['item']['spec'].get('criteria') or {}).get('documents')) for t in trials)
    print('时间与分析样本核对通过',len(runs),'批',len(events),'条操作记录',len(samples),'条离线质检记录')


def check_tasks(browser, paths=PAGES):
    """分项记录通过和失败，单项失败时仍继续核对其他菜单，最后统一报告错误。"""
    p=login(browser,'home')
    p.set_default_timeout(6000)
    errors=[]
    p.on('pageerror',lambda error:errors.append(str(error)))
    for path in paths:
        try:
            task(p,path)
            print('通过',PAGES[path],flush=True)
        except Exception as error:
            print('未通过',path,str(error)[:320],flush=True)
            errors.append(path)
            shot(p,'failure-'+path)
            p.goto(ORIGIN+'/#home')
            p.reload()
    assert not errors,errors


if __name__=='__main__':
    check_sources()
    with sync_playwright() as pw:
        browser=pw.chromium.launch(channel=os.environ.get('AQP_BROWSER_CHANNEL'),headless=True)
        try:
            check_tasks(browser)
        finally:
            browser.close()
