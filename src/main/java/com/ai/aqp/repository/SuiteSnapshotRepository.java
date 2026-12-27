package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.SuiteSnapshot;
import com.ai.aqp.entity.SuiteSnapshotEntity;
import com.ai.aqp.mapper.SuiteSnapshotMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/** 固定题集一次写入完整有序快照，无需回查最新题库。 */
@Repository
@RequiredArgsConstructor
public class SuiteSnapshotRepository extends BaseRepository<SuiteSnapshotEntity> {

    private final SuiteSnapshotMapper mapper;

    /** 为通用仓储操作提供固定题集映射器。 */
    @Override
    protected SuiteSnapshotMapper mapper() {
        return mapper;
    }

    /** 最近 50 组，创建时间相同时按编号稳定排序。 */
    public List<SuiteSnapshot> recent() {
        return mapper.selectList(new LambdaQueryWrapper<SuiteSnapshotEntity>()
                .orderByDesc(SuiteSnapshotEntity::getCreatedAt)
                .orderByAsc(SuiteSnapshotEntity::getSnapshotId)
                .last("LIMIT 50")).stream().map(this::snapshot).toList();
    }

    /** 即使已不在最近列表中，仍能按编号重跑。 */
    public Optional<SuiteSnapshot> find(UUID id) {
        return Optional.ofNullable(getById(id.toString())).map(this::snapshot);
    }

    /** 使用提交键作为快照主键，防止重试创建重复题集。 */
    public void insert(SuiteSnapshot snapshot) {
        var row = new SuiteSnapshotEntity();
        row.setSnapshotId(snapshot.id());
        row.setTitle(snapshot.title());
        row.setItems(PlanCodec.encode(snapshot.items()));
        save(row);
    }

    /** 按冻结时的顺序还原题目及修订，不查询当前题库。 */
    private SuiteSnapshot snapshot(SuiteSnapshotEntity row) {
        return new SuiteSnapshot(row.getSnapshotId(), row.getTitle(),
                List.of(PlanCodec.decode(row.getItems(), CaseItem[].class)));
    }
}
