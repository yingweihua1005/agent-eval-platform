package com.ai.aqp.service.impl;

import static com.ai.aqp.exception.EvaluationException.conflict;
import static com.ai.aqp.exception.EvaluationException.invalid;
import static com.ai.aqp.exception.EvaluationException.missing;

import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.SuiteRequest;
import com.ai.aqp.dto.SuiteSnapshot;
import com.ai.aqp.repository.CaseRevisionRepository;
import com.ai.aqp.repository.SuiteSnapshotRepository;
import com.ai.aqp.service.AssetService;
import com.ai.aqp.service.CaseValidator;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 校验并保存用例修订，为固定题集复制发布时的完整内容。
 *
 * <p>只追加修订与快照，原批次不受后续修改影响。</p>
 */
@Service
@RequiredArgsConstructor
public class AssetServiceImpl implements AssetService {

    private final CaseRevisionRepository revisions;
    private final SuiteSnapshotRepository snapshots;
    private final CaseValidator validator;
    private final CaseCatalog catalog;
    private final com.ai.aqp.repository.StandardRepository standards;

    /**
     * 查询题库中各题的最新修订。
     *
     * <p>只展示各题最新修订，历史批次仍保留原始内容。</p>
     *
     * @return 题库中各题的最新修订
     */
    @Override
    public List<CaseItem> cases() {
        return revisions.latest();
    }

    /**
     * 保存用例并生成修订。
     *
     * <p>以指定修订为基础追加新版本，只有同一提交和相同内容才能复用。</p>
     *
     * @param item 评测用例及其修订信息
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 已持久化的用例及修订号
     * @throws com.ai.aqp.exception.EvaluationException 新题指定了修订、待更新的原题不存在或编辑依据已经过期时
     */
    @Override
    public CaseItem save(CaseItem item, UUID key) {
        validator.checkRules(item.spec());
        if(item.spec().profile()!=null) catalog.validate(item.spec().profile());
        if (item.caseId() == null && item.revision() != 0) {
            throw invalid("新题不应指定修订");
        }
        if (item.caseId() != null && revisions.find(item.caseId(), item.revision()).isEmpty()) {
            throw missing();
        }
        // 新题用提交键作为题号，从修订 1 开始。已有题沿用题号，重复请求只有内容和提交键都相同时才能复用。
        var next = new CaseItem(item.caseId() == null ? key : item.caseId(), item.revision() + 1, item.spec());
        try {
            revisions.append(next, key);
        } catch (DuplicateKeyException e) {
            // 并发编辑和网络重试都会命中唯一约束，只放行同一次提交。
            if (!revisions.matches(next, key)) {
                throw conflict("题目已另存新修订，请刷新题库后核对");
            }
        }
        return next;
    }

    /**
     * 查询最近冻结的题集快照。
     *
     * @return 最近冻结的题集快照
     */
    @Override
    public List<SuiteSnapshot> suites() {
        return snapshots.recent();
    }

    /**
     * 将有序用例冻结为可供批次引用的题集快照。
     *
     * @param suite 题集名称和有序用例
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 可供批次引用的题集快照
     * @throws com.ai.aqp.exception.EvaluationException 题目未保存、缺少可执行判据或提交编号已绑定其他题集时
     */
    @Override
    @org.springframework.transaction.annotation.Transactional
    public SuiteSnapshot freeze(SuiteRequest suite, UUID key) {
        // 按统一的可执行条件检查，除文本规则和金标外，可独立判分的结构化判据也允许冻结。
        if (suite.items().stream().anyMatch(i -> i.caseId() == null
                || !i.spec().executable())) {
            throw invalid("日常回归测试集只接受已保存且含文本规则或金标的用例");
        }
        validator.checkItems(suite.items(), false);
        if(suite.items().stream().anyMatch(i->standards.expired(i,true)))throw conflict("停用或失效的用例不能冻结");
        var snapshot = new SuiteSnapshot(key.toString(), suite.title().strip(), List.copyOf(suite.items()));
        try {
            snapshots.insert(snapshot);
        } catch (DuplicateKeyException e) {
            // 提交键同时是快照编号，重试时标题、用例内容与次序都必须和已保存的快照相同。
            if (snapshots.find(key).filter(snapshot::equals).isEmpty()) {
                throw conflict("同一提交编号已用于其他题集");
            }
        }
        return snapshot;
    }
}
