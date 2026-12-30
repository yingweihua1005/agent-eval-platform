package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.entity.CaseRevision;
import com.ai.aqp.mapper.CaseRevisionMapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/** 保存用例修订，按业务编号读取历史内容并核对重复提交。 */
@Repository
@RequiredArgsConstructor
public class CaseRevisionRepository {

    private final CaseRevisionMapper mapper;

    /**
     * 查询每道题的最新用例内容。
     *
     * <p>列表只返回题目内容，不暴露幂等键。</p>
     *
     * @return 每道题的最新用例内容
     */
    public List<CaseItem> latest() {
        return mapper.latest().stream().map(this::item).toList();
    }

    /**
     * 查询指定修订的用例，未找到时为空。
     *
     * <p>校验历史修订时读取指定版本。</p>
     *
     * @param id 评测用例编号
     * @param revision 用例修订序号
     * @return 指定修订的用例，未找到时为空
     */
    public Optional<CaseItem> find(UUID id, int revision) {
        return Optional.ofNullable(mapper.find(id.toString(), revision)).map(this::item);
    }

    /**
     * 核对提交键对应的修订是否与预期一致。
     *
     * <p>重试命中时同时核对修订、幂等键和规则正文。</p>
     *
     * @param expected 提交时预期的用例修订
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 提交键对应的修订是否与预期一致
     */
    public boolean matches(CaseItem expected, UUID key) {
        var row = mapper.find(expected.caseId().toString(), expected.revision());
        return row != null && key.toString().equals(row.getIntentKey()) && expected.equals(item(row));
    }

    /**
     * 追加用例修订并记录提交键。
     *
     * <p>追加修订，保留所有历史版本。</p>
     *
     * @param item 评测用例及其修订信息
     * @param key 提交幂等键，用于识别同一次操作的重试
     */
    public void append(CaseItem item, UUID key) {
        var row = new CaseRevision();
        row.setCreatedBy(com.ai.aqp.security.Member.creator());
        row.setCaseId(item.caseId().toString());
        row.setRevision(item.revision());
        row.setSpec(PlanCodec.encode(item.spec()));
        row.setIntentKey(key.toString());
        mapper.insert(row);
    }

    /**
     * 将数据库记录转换为可供运行的用例快照。
     *
     * @param row 待转换的数据库记录
     * @return 可供运行的用例快照
     */
    private CaseItem item(CaseRevision row) {
        return new CaseItem(UUID.fromString(row.getCaseId()), row.getRevision(),
                PlanCodec.decode(row.getSpec(), CaseSpec.class));
    }
}
