'use strict';
// 为工作台的每个菜单提供任务说明、一个可操作的例子和后续入口。仅在浏览器内导航，不替用户提交操作。
const onboarding=(()=>{
    const panel=document.getElementById('coach');
    const directory=document.getElementById('guideIndex');
    const trigger=document.getElementById('helpIndex');
    let activeKey='',requested='',labels,entries;

    // 一级菜单按用户目标解释用途。目录中的子页面从实际导航获取，沿用同一套权限过滤。
    const topics={
        工作台:'先了解今天要处理什么，也可以从一道题开始。',
        用例管理:'准备问题和判断标准，再把要一起测的题编成一套。',
        评测运行:'选一道题、一套题或两个版本，执行测试并跟踪进度。',
        回归测试:'检查基础业务、历史问题，或一次复跑全部保护题。',
        线上质检:'从授权采集的真实对话中发现问题，交给人工判断。',
        实验管理:'比较两套知识检索策略对实际用户的影响。',
        分析报告:'查找具体失败原因，观察变化并复核发布条件。',
        问题管理:'把问题交给负责人，验证修复并防止问题再次发生。',
        系统管理:'管理账号、被测服务、评分方式和运行状态。'
    };

    // 步骤使用页面上的实际操作名称。写入、分流和调用模型前提示影响，只读角色给出可完成的查询示例。
    function lessons(){
        const admin=state.member.role==='admin',review=canReview();
        return {
            home:['看最近一次版本对比和待办，找到优先要处理的问题。','昨天改了提示词，今天先看效果',
                ['查看「新增失败」和「已恢复」两项。','点有数据的指标，核对同一问题在两个版本中的回答。','没有对比数据时，从「最近批次」打开一份报告。'],'history'],
            bank:canWrite?['把客户问题和判断对错的条件存成用例，方便反复测试。','保存一道安装报价题',
                ['点「新增用例」，在用户问题里填“主件 238 元，配件 46 元，合计多少元？”','在「必含词」填 284，业务依据填“报价是主件与配件金额之和”。','先点「保存草稿」。检查无误后点「送审」，由另一位审核员复核。'],'review']:
                ['查看题目的业务依据、判分规则和修订状态。','核对一条报价题',
                ['搜索“报价”，或选择已有业务分类。','点「详情」，对照问题和必含词，检查是否还要求调用工具。','记录题号和修订号，审核时核对同一版。'],'review'],
            review:['检查预期答案和判分规则是否有依据，避免把错误标准用于正式评测。','核对一条待审报价题',
                ['找到「待审核」修订。列表为空时需由评测员先在用例库送审。','点「详情」核对金额、业务依据和判据。要求调用工具的题还要检查工具参数。',
                review?'点「审核」，写明意见后选择「审核通过」或「退回」。':canWrite?'审核员独立审核。若被退回，按意见在用例库修订后重新送审。':'查看审核意见和状态。退回的修订需重新送审。'],'GOLD'],
            DATA:collection('评测集','临时测试一批题，可以使用未审核的用例。','退款咨询初测','挑几道退款题，允许保留草稿题。'),
            GOLD:collection('金标集','用通过独立审核的题衡量 Agent 的标准能力。','安装报价标准题','选审核通过且有效的报价题。缺题时先在用例库新增并送审。'),
            REGRESSION:[...collection('回归测试集','维护主流程和历史问题的长期保护范围。','报价与改约','选择已审核的业务用例。保存版本会扩大项目保护范围。').slice(0,3),'basecase'],
            basecase:['检查基础业务能否正常办理。','修改提示词后，先检查改约和收费说明',
                ['查看未关联问题单的长期保护题。缺题时在回归测试集里选题并保存版本。',canWrite?'选择实际部署，点「下一步」核对题数、端口和判据。':'点用例名称查看完整标准。','从报告查看失败和异常，再检查历史问题。'],'badcase'],
            badcase:['复跑关联问题单的长期保护题，检查是否复发。','检查报价工具能否按要求调用',
                ['从用例来源打开问题单，核对原始失败和当前状态。','有调用待核实时先查运行监控。正式修复复验从问题单发起。',canWrite?'日常防复发时选部署并核对运行计划。分类结果不推进问题状态。':'在评测报告中查看执行证据。'],'fullcase'],
            fullcase:['按当前长期保护清单执行全量，检查发布复核条件。','发布前同时检查正常业务和历史问题',
                ['确认基础业务和历史问题的合计题数。','缺少匹配版本时，请评测员按保护清单建集并保存版本。',canWrite?'选择执行版本和完整回归版本。核对计划再提交，完成后看报告和阻断项。':'查看对应批次的覆盖范围和阻断项。'],'release'],
            import:['批量导入 JSON 或 JSONL 文件。先预览，确认后才写入用例库。','先试一次导入检查',
                ['空表单点「填入示例」，看 q 对应问题、tokens 对应必含词。','点「检查导入数据」，核对可新增、重复或报错的行。','练习到这里就可以停。换成真实文件并选好目标草稿后，再检查并确认导入。'],'bank'],
            test:['临时问 Agent 一道题，先看它的回答和判断理由。无需提前建题。','安装费算对了吗？',
                ['点「填入报价示例」。主件 238 元加配件 46 元，预期合计 284 元。','核对「必须包含」为 284、每题运行 1 次。点「运行单题」会真实调用 Agent，可能产生费用。','在「执行结果」看回答和关键词命中情况。关键词只能检查文字，不能证明调用过工具。'],'records'],
            run:['选好由谁回答、用哪套题，再一次跑完。','用当前部署跑一套报价题',
                ['「执行版本」选当前部署。若要指定某个 Agent 版本，先到「被测 Agent」保存快照。','「固定版本」选已保存的题集版本。列表为空时先去评测集选题并保存版本。','点「运行全量」查看计划，核对题数、次数和端口。确认运行才会发出请求，可能产生费用。'],'records'],
            records:['查看一批测试跑到了哪一步，区分执行状态和题目对错。','找到刚才跑的报价题',
                ['搜索“安装费”或粘贴批次编号，按回车。','看状态和执行次数。排队中的请求还没有回答。','点「查看执行」核对原始回答。批次已完成也可能有失败题。'],'history'],
            duels:['用相同的题比较新旧两个 Agent，找出哪些回答改善了、哪些变差了。','检查修改提示词后的效果',
                canWrite?['先在「被测 Agent」核对两个可用版本。在这里选现有版本 A 和待验证版本 B。','填任务名称，选同一套题和运行次数，点「核对版本差异」。','确认变化符合预期后再提交。两侧都会真实执行，完成后优先看新增失败。']:
                ['打开已完成的版本对比。','找一条新增失败，对照基线 A 和候选 B 的回答。','核对两边的工具调用和判定依据，再看不可比的数量。'],'targets'],
            quality:['按时间和状态查找真实对话，核对采集情况和异常原因。','排查一条退款答复',
                ['按对话时间选择起止日期，筛选需要检查的样本。','打开一条记录，对照客户问题、实际回答和业务规定。','需要人工判断时到「人工质检」。没有样本时先确认授权范围和抽检策略。'],'human'],
            human:['人工核对回答，记录独立判断并处理人机分歧。','判断一条退款承诺是否有依据',
                ['在质检队列选择来源和状态，例如「待质检及待复核」。',review?'点「开始质检」，对照原问题和规则，选择问题类型与独立判定。':'点「查看详情」，对照原问题、回答和已有判断。',
                review?'写明依据后提交质检。证据不足时选「待核实」。':'切换到「人机分歧」查看需要复核的记录。'],'quality'],
            business:['看不同检索策略下用户的实际反馈，判断实验数据是否足够。','比较两组的反馈解决率',
                ['在策略版本中选择要查看的实验。','对照 A、B 两组的反馈解决率和有效反馈份数。','低于每组最低反馈数时继续观察。没有实验时先了解 A/B 参数。'],'experiment'],
            experiment:['把授权账号分成两组，比较不同的知识检索设置。','比较每次返回 3 条和 5 条资料',
                ['对照 A 和 B 两栏的「返回条数」，假设分别是 3 和 5。','核对其他参数一致，再看 B 组占比、分组标识和截止时间。','练习时无需启动。正式启动会改变授权账号新对话的分流，结果到「业务实验」查看。'],'business'],
            baseline:['查看或调整默认的知识检索方式，控制返回多少资料。','检查为什么只返回少量资料',
                ['查看「返回条数」和「候选数量」，例如从 10 条候选中返回 3 条。','检查「最低得分」是否过滤了相关资料。','练习无需应用。修改前先停止分流，应用默认参数会影响后续检索。'],'retrieval'],
            history:['查一批测试的结果，定位每道题为什么通过或失败。','金额正确，为什么还会失败？',
                ['搜“服务费”并按回车，或选任一有失败的批次，点「查看报告」。','在执行详情中找到失败项，点「判定依据与执行详情」。','对照原始回答、工具名和参数。即使金额正确，漏调指定工具也会失败。'],'issues'],
            trends:['按天看测试质量，分清通过率变化和可判断的题量变化。','某天通过率很高，能放心吗？',
                ['筛选要对比的日期，按北京时间查看已完成批次。','假如 10 次里 8 次通过、2 次异常，通过率为 100%，覆盖率只有 80%。','点「查看批次」，检查当天的异常和无法判断项。'],'history'],
            retrieval:['把预期找到的文档与实际检索结果对照，判断问题是否出在找资料这一步。','为什么没找到退款政策？',
                ['在知识库标注题中点「查看标准」，记下期望文档和要求的排名范围。','选择包含标注题的已完成批次，查看文档实际召回顺序。','检查期望文档是否在前几条。缺少检索证据时，先核对执行记录。'],'history'],
            release:['检查全量回归是否满足复核条件。这里记录意见，不会发布到生产。','确认修复后还有哪些风险',
                ['核对当前候选的构建和保护题数量。没有候选时先完成全量回归。','检查阻断项和缺少的发布证据，打开全量报告。','有未解决问题时点「查看失败归因」。满足条件后由审核员独立复核。'],'issues'],
            issues:['查找评测失败和质检反馈，核对来源、责任人和是否已纳入回归。','判断费用核算问题是否已经登记',
                ['搜索“费用核算”，也可按来源、状态或回归范围筛选。','点标题查看原始回答和执行依据。没有记录时，从失败报告登记或由质检转入。','按问题当前状态进入问题修复或修复复验。这里包含尚未纳入回归的问题。'],'repairs'],
            repairs:['确认问题、分配责任人，部署修复后提交复验。','处理漏调费用工具的问题',
                ['打开待确认的问题，核对原始回答、判据和责任人。','评测员确认问题并开始修复，研发在被测 Agent 中调整工具配置。','部署后点「提交复验」，填写修复版本和处理依据。'],'verification'],
            verification:['按原标准复验，核对执行回执和全量结果。','检查费用核算工具是否恢复',
                ['核对待复验的问题、原始判据和修复版本。','评测员点「按原标准复验」确认部署，真实执行会产生调用。遇到未核实回执时先查运行监控。','通过复验后从本单加入回归测试集并全量验证。发布复核和观察完成后由独立审核员关闭。'],'badcase'],
            management:['管理员在这里维护项目成员、权限、服务连接和执行设置。','给同事选择合适的权限',
                ['在项目成员里检查账号是否已存在。','新增成员时，准备和跑题选评测员，独立复核选审核员，只看结果选只读成员。','核对账号和角色后再保存。修改已有权限可能使原登录失效。'],'targets'],
            targets:['查看被测 Agent 的部署和版本。版本快照保留当时的模型、工具和知识库配置。','找到批量评测中的执行版本',
                ['按名称和端口找到目标，例如本机 8080。','在「版本记录」点「查看快照」，核对模型、构建和工具。',
                canWrite?'部署变化后点「检测并保存版本」，填写名称和变更说明。只有与当前部署匹配的版本可选。':'对照历史配置。当前服务离线或部署变化时，旧快照仍可查看。'],canWrite?'run':'duels'],
            judge:['查看 AI 的评分理由，把模型判定与人工结果进行比较。','复查一次有争议的评分',
                ['选择包含 AI 评分的已完成批次，找到有争议的回答。','对照裁判理由和最终判定，检查是否还有关键词或工具规则未通过。',
                canWrite?'「重判原答」对原回答追加评分，可能产生费用，不会重新提问或覆盖原判。':'查看追加判定与原判是否一致，再对照评分校准中的人工结论。'],'human'],
            ops:['检查平台、被测 Agent 和任务是否正常，定位卡住的执行。','一批评测一直没有结果',
                ['查看平台状态和在途任务，按批次号定位。','核对排队、执行情况和目标端口，点「检测签名」检查连接。','打开「进度与取消」查看详细状态。取消只能阻止后续派发。'],'history'],
            audit:['按事件、编号或操作人追溯最近的操作。','查询一批评测是谁发起的',
                ['可先筛选「评测批次」，再从报告复制批次编号。','在「查找事件、编号、操作人」中输入编号，核对时间和动作。','有链接时打开对应记录。列表仅展示最近 500 条，操作人留空代表没有记录。'],'history']
        };
    }

    // 同一套建集流程随集合类型解释审核及保护范围，避免把草稿误作可执行版本。
    function collection(name,goal,example,selection){
        return [goal,example,canWrite?['点「新建'+name+'」，题集名称可填“'+example+'”。',selection+' 同一题选一个修订，点「保存草稿」。',
            '要加题，点「维护用例」再从用例库选择。核对问题和预期结果后点「保存版本」。后续改草稿不会影响旧报告。']:
            ['找到一个已有的'+name+'，点「用例列表」。','查看每道题的修订号和审核状态。','点「版本历史」中的「查看用例」，核对当时保存的题目。'],canWrite?'run':'history'];
    }

    // 只在当前浏览器按账号记住首页收起偏好，存储不可用时仍可使用本页。
    function preference(value){
        const key='aqp.start.'+state.member.title+'.'+state.member.name;
        try{
            if(value!==undefined)localStorage.setItem(key,value);
            return localStorage.getItem(key)==='compact';
        }catch{return false}
    }

    // 首页以当前身份能执行的任务为入口，不展示没有权限的试跑或发布按钮。
    function startPanel(){
        const first=canWrite?'test':canReview()?'review':'history';
        const cards=canWrite?[
            ['bank','准备测试题','录入问题，写清怎样算答对','M4 5h16v15H4z M8 3v4m8-4v4M8 11h8m-8 4h5'],
            ['run','批量评测','选一个 Agent，跑一整套题','M5 4v16l12-8z M20 5v14'],
            ['history','排查失败','对照回答，找到没通过的原因','M16 10a6 6 0 1 1-12 0 6 6 0 0 1 12 0m-2 5 6 6']
        ]:[
            ['bank','查看测试题','核对问题和判分标准','M4 4h16v16H4z M8 9h8m-8 5h5'],
            ['human','人工质检','检查回答和人工意见','M4 12l6 6L20 6'],
            ['release','发布决策','核对全量回归的阻断项','M12 3l8 3v6q0 5-8 9-8-4-8-9V6z']
        ];
        return `<details class="start-panel" ${preference()?'':'open'}>
          <summary><span>新手入门</span><b>从这里开始</b><i><em>展开</em><em>收起</em></i></summary>
          <div class="start-lead">
            <div><h2>${canWrite?'先用一道题，试试 Agent 的回答':canReview()?'从审核一道题开始':'从一份评测报告开始'}</h2>
              <p>${canWrite?'输入问题，设置预期答案，再看系统为什么判定通过或失败。':entries[first][0]}</p>
              <a data-walk href="#${first}">${canWrite?'试跑一道题':canReview()?'去审核':'读一份报告'} <span>→</span></a>
              <button class="link" data-all>浏览全部指南</button>
            </div>
            <div class="start-preview"><b>${canWrite?'示例问题':'示例任务'}</b><p>${canWrite?'主件 238 元，配件 46 元，合计多少钱？':entries[first][1]}</p>
                <span>${canWrite?'关键词检查':'第一步'}</span> ${canWrite?'回答应包含 <strong>284</strong>':entries[first][2][0]}</div>
          </div>
          <div class="start-actions">${cards.map(([id,title,desc,path])=>`<a data-walk href="#${id}"><svg aria-hidden="true" viewBox="0 0 24 24"><path d="${path}"/></svg><div><strong>${title}</strong><small>${desc}</small></div><span>→</span></a>`).join('')}</div>
        </details>`;
    }

    // 每个说明区都是原生折叠面板，步骤直接指向当前页面控件，切换菜单后可接着看下一步。
    function lesson(id,open){
        const [purpose,example,steps,next]=entries[id];
        return `<details class="how-to" ${open?'open':''}>
            <summary><b>本页指南</b><span>${esc(purpose)}</span><i><em>操作示例</em><em>收起</em></i></summary>
            <div class="how-content"><div class="how-title"><strong>示例 · ${esc(example)}</strong>
              <button class="link" data-all>全部指南</button></div>
              <ol>${steps.map(step=>`<li>${esc(step)}</li>`).join('')}</ol>
              <div class="how-next">接下来可以去 <a data-walk href="#${next}">${labels[next]} →</a></div>
            </div></details>`;
    }

    // 首页和报告都会轮询，只有更换页面或身份才重建引导，保持展开状态和键盘焦点。
    function show(view){
        const key=JSON.stringify([state.member.name,state.member.role,route,arg]);
        if(activeKey===key&&!requested)return;
        activeKey=key;
        labels=Object.fromEntries(navigation.flatMap(([, ,tabs])=>visibleTabs(tabs)));
        entries=lessons();
        const walk=requested===view;
        requested='';
        trigger.disabled=false;
        if(!labels[view]){panel.replaceChildren();return}
        // 运行详情与配置页共享导航，但当前任务是读结果，不再引导用户执行第二次。
        if(route==='run'&&arg)entries.test=['核对这次执行的回答和每条判定，完成只表示任务结束。','检查报价结果',
            ['在执行结果中找到实际回答。','核对必含词或禁用词的命中情况。','需要查工具调用时到评测报告，按批次编号查找。'],'history'];
        if(route==='report')entries.history=['查看每道题的回答与判定依据，定位失败、无法判断和异常。','核对一次失败',
            ['先看通过率和覆盖率。','找到失败项，点「判定依据与执行详情」，核对原题和工具参数。','若漏调工具，即使金额正确也会失败。确认问题后到问题管理跟进。'],'issues'];
        if(route==='duels'&&arg)entries.duels=['核对这次版本对比中每一对回答的变化。','定位一个退化问题',
            ['查看新增失败的数量。','找到基线通过、候选失败的问题。','对照两侧的回答和工具证据，再排查配置差异。'],'targets'];
        panel.innerHTML=(view==='home'?startPanel():'')+lesson(view,walk);
        const start=panel.querySelector('.start-panel');
        // 原生 toggle 事件会排队，点击后立即刷新可能来不及保存。鼠标与键盘激活摘要都先触发 click。
        // 使用事件监听器，避免偏好值 false 被浏览器当作取消展开的指令。
        if(start)start.querySelector('summary').addEventListener('click',()=>{
            preference(start.open?'compact':'full');
        });
        if(walk)panel.querySelector('.how-to summary').focus({preventScroll:true});
    }

    // 索引只收录当前账号能访问的菜单。搜索说明和步骤，例如输入“算对”也能找到快速测试。
    function openIndex(){
        const guides=lessons();
        directory.innerHTML=`<div class="index-head"><div class="row"><h2 id="guideIndexTitle">使用指南</h2>
            <button class="link" data-dismiss>关闭 ×</button></div>
            <input type="search" aria-label="搜索使用指南" placeholder="想做什么？试试「报价」「分流」「报告」" autofocus></div>
            <div class="index-body">${navigation.map(([title,,tabs])=>`<div class="index-topic"><h3>${title}</h3><p>${topics[title]}</p>
                ${visibleTabs(tabs).map(([id,name])=>`<a data-walk href="#${id}"><b>${name}</b><span>${esc(guides[id][0])}</span><i>操作示例 →</i></a>`).join('')}</div>`).join('')}
                <p role="status" hidden>没有相关指南，请换一个关键词。</p></div>`;
        directory.querySelector('[data-dismiss]').onclick=()=>directory.close();
        const search=directory.querySelector('input');
        search.oninput=()=>{
            const term=search.value.trim().toLowerCase();
            for(const block of directory.querySelectorAll('.index-topic')){
                const title=block.querySelector('h3').textContent;
                for(const a of block.querySelectorAll('a')){
                    const data=guides[a.hash.slice(1)];
                    a.hidden=![title,topics[title],a.textContent,data[1],...data[2]].join(' ').toLowerCase().includes(term);
                }
                block.hidden=!block.querySelector('a:not([hidden])');
            }
            directory.querySelector('[role=status]').hidden=!!directory.querySelector('a:not([hidden])');
        };
        directory.showModal();
        directory.scrollTop=0;
    }

    // 点击已打开的页面仅展开步骤，不刷新用户正在填写的表单。
    function follow(event){
        if(event.target.closest('[data-all]'))return openIndex();
        const a=event.target.closest('[data-walk]');
        if(!a||event.metaKey||event.ctrlKey||event.altKey||event.shiftKey)return;
        event.preventDefault();
        directory.close();
        const id=a.hash.slice(1);
        if(route===id&&(!arg||['trends','history','records'].includes(id))){
            const box=panel.querySelector('.how-to');
            box.open=true;
            box.querySelector('summary').focus({preventScroll:true});
            box.scrollIntoView({block:'start'});
        }else{
            requested=id;
            location.hash=id;
        }
    }
    panel.onclick=directory.onclick=follow;
    trigger.onclick=openIndex;
    return {show};
})();
