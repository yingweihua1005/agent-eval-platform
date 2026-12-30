package com.ai.aqp.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.io.Serializable;

/**
 * 为使用单一主键的实体提供按键查询和保存操作。
 *
 * @param <T> 仓储管理的实体类型
 */
public abstract class BaseRepository<T> {

    /**
     * 获取当前实体的数据映射器。
     *
     * <p>由具体仓储选择表，避免泛型擦除引起错误注入。</p>
     *
     * @return 当前实体的数据映射器
     */
    protected abstract BaseMapper<T> mapper();

    /**
     * 按主键查询对应的实体记录。
     *
     * <p>按主键读取，找不到时返回 null。</p>
     *
     * @param id 记录主键
     * @return 主键对应的实体，记录不存在时返回 null
     */
    public T getById(Serializable id) {
        return mapper().selectById(id);
    }

    /**
     * 向当前仓储对应的表插入一条新记录。
     *
     * <p>插入一条记录，约束冲突交由业务层核对幂等性。</p>
     *
     * @param entity 待保存的实体
     * @return 仅插入一行时返回 true
     */
    public boolean save(T entity) {
        return mapper().insert(entity) == 1;
    }
}
