package com.ai.aqp.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.io.Serializable;

/** 与主工程一致的单主键仓储基类，子类提供强类型 Mapper。 */
public abstract class BaseRepository<T> {

    /** 由具体仓储选择表，避免泛型擦除引起错误注入。 */
    protected abstract BaseMapper<T> mapper();

    /** 按主键读取，找不到时返回 null。 */
    public T getById(Serializable id) {
        return mapper().selectById(id);
    }

    /** 插入一条记录，约束冲突交由业务层核对幂等性。 */
    public boolean save(T entity) {
        return mapper().insert(entity) == 1;
    }
}
