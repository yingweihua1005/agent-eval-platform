package com.ai.aqp.mapper;

import com.ai.aqp.entity.CaseRevision;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 按用例编号和修订号读写评测题历史版本。
 *
 * <p>复合主键必须同时限定题目和修订，禁止按单个 case_id 覆盖旧版本。</p>
 */
@Mapper
public interface CaseRevisionMapper {

    /**
     * 查询每道题最新的修订记录。
     *
     * <p>每题只显示最新版本，旧版本仍然可由固定题集引用。</p>
     *
     * @return 每道题最新的修订记录
     */
    @Select("""
            SELECT c.* FROM aqp_case_revision c WHERE NOT EXISTS (
                SELECT 1 FROM aqp_case_revision n WHERE n.case_id=c.case_id AND n.revision>c.revision
            ) ORDER BY c.created_at DESC, c.case_id
            """)
    List<CaseRevision> latest();

    /**
     * 查询指定编号和版本的修订记录。
     *
     * <p>精确定位历史版本，同时读出幂等键用于冲突复核。</p>
     *
     * @param id 评测用例编号
     * @param revision 用例修订序号
     * @return 指定编号和版本的修订记录
     */
    @Select("SELECT * FROM aqp_case_revision WHERE case_id=#{id} AND revision=#{revision}")
    CaseRevision find(@Param("id") String id, @Param("revision") int revision);

    /**
     * 写入一条不可变的用例修订。
     *
     * <p>只追加，由联合主键仲裁同时保存的两个编辑。</p>
     *
     * @param revision 待写入的完整修订记录
     */
    @Insert("""
            INSERT INTO aqp_case_revision(case_id,revision,spec,intent_key)
            VALUES (#{caseId},#{revision},#{spec},#{intentKey})
            """)
    void insert(CaseRevision revision);
}
