package com.ai.aqp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/**
 * 保存发布时按题目顺序固定的完整用例，供后续批次复用。
 *
 * <p>固定题集，保存后不受题目后续修订影响。</p>
 */
@Getter
@Setter
@TableName("aqp_suite_snapshot")
public class SuiteSnapshotEntity {

    /** 题集编号兼幂等键。 */
    @TableId(value = "snapshot_id", type = IdType.INPUT)
    private String snapshotId;

    /** 题集标题。 */
    private String title;

    /** 有序修订快照。 */
    private String items;

    /** 由数据库生成的创建时间。 */
    private LocalDateTime createdAt;
}
