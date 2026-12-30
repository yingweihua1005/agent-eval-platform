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

/** 保存和还原发布时的有序用例快照。 */
@Repository
@RequiredArgsConstructor
public class SuiteSnapshotRepository extends BaseRepository<SuiteSnapshotEntity> {

    private final SuiteSnapshotMapper mapper;

    /**
     * 获取题集快照映射器。
     *
     * @return 题集快照映射器
     */
    @Override
    protected SuiteSnapshotMapper mapper() {
        return mapper;
    }

    /**
     * 列出最近发布的题集快照。
     *
     * <p>最近 50 组，创建时间相同时按编号稳定排序。</p>
     *
     * @return 最近发布的题集快照
     */
    public List<SuiteSnapshot> recent() {
        return mapper.selectList(new LambdaQueryWrapper<SuiteSnapshotEntity>()
                .orderByDesc(SuiteSnapshotEntity::getCreatedAt)
                .orderByAsc(SuiteSnapshotEntity::getSnapshotId)
                .last("LIMIT 50")).stream().map(this::snapshot).toList();
    }

    /**
     * 查询指定的题集快照，未找到时为空。
     *
     * <p>即使已不在最近列表中，仍能按编号重跑。</p>
     *
     * @param id 题集快照编号
     * @return 指定的题集快照，未找到时为空
     */
    public Optional<SuiteSnapshot> find(UUID id) {
        return Optional.ofNullable(getById(id.toString())).map(this::snapshot);
    }

    /**
     * 保存调用方指定的快照编号、标题和有序用例，主键冲突由调用方处理。
     *
     * @param snapshot 待写入的题集快照
     */
    public void insert(SuiteSnapshot snapshot) {
        var row = new SuiteSnapshotEntity();
        row.setSnapshotId(snapshot.id());
        row.setTitle(snapshot.title());
        row.setItems(PlanCodec.encode(snapshot.items()));
        save(row);
    }

    /**
     * 还原数据库记录中的有序题集快照。
     *
     * <p>按冻结时的顺序还原题目及修订，不查询当前题库。</p>
     *
     * @param row 待转换的数据库记录
     * @return 数据库记录中的有序题集快照
     */
    private SuiteSnapshot snapshot(SuiteSnapshotEntity row) {
        return new SuiteSnapshot(row.getSnapshotId(), row.getTitle(),
                List.of(PlanCodec.decode(row.getItems(), CaseItem[].class)));
    }
}
