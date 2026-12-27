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

/** 只追加修订与快照，原批次不受后续修改影响。 */
@Service
@RequiredArgsConstructor
public class AssetServiceImpl implements AssetService {

    private final CaseRevisionRepository revisions;
    private final SuiteSnapshotRepository snapshots;
    private final CaseValidator validator;

    /** 只展示各题最新修订，历史批次仍保留原始内容。 */
    @Override
    public List<CaseItem> cases() {
        return revisions.latest();
    }

    /** 以指定修订为基础追加新版本，只有同一提交和相同内容才能复用。 */
    @Override
    public CaseItem save(CaseItem item, UUID key) {
        validator.checkRules(item.spec());
        if (item.caseId() == null && item.revision() != 0) {
            throw invalid("新题不应指定修订");
        }
        if (item.caseId() != null && revisions.find(item.caseId(), item.revision()).isEmpty()) {
            throw missing();
        }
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

    /** 列出近期冻结的题集快照。 */
    @Override
    public List<SuiteSnapshot> suites() {
        return snapshots.recent();
    }

    /** 核对已保存修订和判据，用操作键固定题目内容及顺序。 */
    @Override
    public SuiteSnapshot freeze(SuiteRequest suite, UUID key) {
        if (suite.items().stream().anyMatch(i -> i.caseId() == null
                || !i.spec().executable())) {
            throw invalid("日常回归题集只接受已保存且含文本规则或金标的用例");
        }
        validator.checkItems(suite.items(), false);
        var snapshot = new SuiteSnapshot(key.toString(), suite.title().strip(), List.copyOf(suite.items()));
        try {
            snapshots.insert(snapshot);
        } catch (DuplicateKeyException e) {
            if (snapshots.find(key).filter(snapshot::equals).isEmpty()) {
                throw conflict("同一提交编号已用于其他题集");
            }
        }
        return snapshot;
    }
}
