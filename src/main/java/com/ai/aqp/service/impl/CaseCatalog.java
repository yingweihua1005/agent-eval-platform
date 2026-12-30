package com.ai.aqp.service.impl;

import static com.ai.aqp.exception.EvaluationException.*;
import com.ai.aqp.dto.CaseSpec;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 当前控制库只绑定一个项目，统一提供真实成员、修订编号和分类，避免依赖可编辑的展示名。 */
@Service
@RequiredArgsConstructor
public class CaseCatalog {
    private final JdbcTemplate db;

    /** @return 有执行和维护权限的在职账号，不把只读或审核账号当作修复人员 */
    public List<String> owners(){
        return db.queryForList("""
            SELECT u.username FROM aqp_user u JOIN aqp_project_member m ON m.user_id=u.id
            JOIN aqp_project p ON p.id=m.project_id WHERE u.enabled=1 AND m.role_code IN ('admin','evaluator')
            ORDER BY u.username
            """,String.class);
    }

    /** @return 当前项目成员、分类和稳定题号，题号取首版自增编号 */
    public Map<String,Object> lookup(){
        return Map.of("owners",owners(),"categories",db.queryForList("SELECT name,enabled FROM aqp_category ORDER BY name"),
            "numbers",db.queryForList("""
                SELECT r.case_id,r.id,r.created_by,IF(p.source_id IS NOT NULL,'线上质检',
                    IF(r.spec->>'$.context.external' IS NOT NULL AND r.spec->>'$.context.external'<>'','外部引用','平台录入')) AS origin
                FROM aqp_case_revision r LEFT JOIN aqp_promotion p ON p.case_id=r.case_id AND p.origin='online'
                WHERE r.revision=1
                """));
    }

    /** 保存新修订前验证业务责任和分类。历史版本不依赖当前账号状态。
     * @param p 新修订的业务属性
     * @throws com.ai.aqp.exception.EvaluationException 非有效成员、已停用分类或已过期
     */
    public void validate(CaseSpec.Profile p){
        if(!owners().contains(p.owner()))throw invalid("请选择有效的项目负责人");
        if(p.category()!=null && !p.category().isBlank() && db.queryForObject(
            "SELECT COUNT(*) FROM aqp_category WHERE name=? AND enabled=1",Integer.class,p.category())!=1)
            throw invalid("请选择已启用的业务分类");
        if(p.expiresAt()!=null && p.expiresAt()<=System.currentTimeMillis())throw invalid("有效期必须在未来");
    }
}
