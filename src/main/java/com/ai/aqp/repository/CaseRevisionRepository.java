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

/** 将复合主键和规则 JSON 封装在题库仓储内。 */
@Repository
@RequiredArgsConstructor
public class CaseRevisionRepository {

    private final CaseRevisionMapper mapper;

    /** 列表只返回题目内容，不暴露幂等键。 */
    public List<CaseItem> latest() {
        return mapper.latest().stream().map(this::item).toList();
    }

    /** 校验历史修订时读取指定版本。 */
    public Optional<CaseItem> find(UUID id, int revision) {
        return Optional.ofNullable(mapper.find(id.toString(), revision)).map(this::item);
    }

    /** 重试命中时同时核对修订、幂等键和规则正文。 */
    public boolean matches(CaseItem expected, UUID key) {
        var row = mapper.find(expected.caseId().toString(), expected.revision());
        return row != null && key.toString().equals(row.getIntentKey()) && expected.equals(item(row));
    }

    /** 追加修订，保留所有历史版本。 */
    public void append(CaseItem item, UUID key) {
        var row = new CaseRevision();
        row.setCaseId(item.caseId().toString());
        row.setRevision(item.revision());
        row.setSpec(PlanCodec.encode(item.spec()));
        row.setIntentKey(key.toString());
        mapper.insert(row);
    }

    /** 将存储的规则快照恢复为带题号及修订号的用例。 */
    private CaseItem item(CaseRevision row) {
        return new CaseItem(UUID.fromString(row.getCaseId()), row.getRevision(),
                PlanCodec.decode(row.getSpec(), CaseSpec.class));
    }
}
