package com.ai.aqp.repository;

import com.ai.aqp.dto.Duel.*;
import com.ai.aqp.codec.PlanCodec;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import static com.ai.aqp.exception.EvaluationException.*;

/**
 * 保存目标登记、冻结版本及双版本实验与执行批次的关联。
 *
 * <p>实验配置与运行关系。冻结后无修改版本的 SQL，停用目标不影响报告回看。</p>
 */
@Repository
@RequiredArgsConstructor
public class DuelRepository {
    private final JdbcTemplate db;
    // 对外编号和冻结快照继续使用业务 UUID，自增 id 仅标识表内记录。
    /** 将部署目标查询结果映射为目标信息的规则。 */
    private static final RowMapper<Target> TARGET=(r,n)->new Target(r.getString("target_id"),r.getString("name"),
            r.getInt("port"),r.getBoolean("enabled"),r.getInt("generation"));
    /** 将冻结版本查询结果映射为版本信息的规则。 */
    private static final RowMapper<Version> VERSION=(r,n)->new Version(r.getString("version_id"),r.getString("target_id"),
            r.getString("target_name"),r.getInt("port"),r.getString("label"),r.getString("note"),
            r.getString("manifest"),r.getString("actor"),Instant.ofEpochMilli(r.getLong("ms")).toString());
    /** 读取已冻结版本的查询语句。 */
    private static final String VERSIONS="SELECT *,UNIX_TIMESTAMP(created_at)*1000 ms FROM aqp_target_version ";
    /** 关联两侧批次状态的实验查询语句。 */
    private static final String JOBS="""
            SELECT d.*,UNIX_TIMESTAMP(d.created_at)*1000 ms,a.status base_state,b.status next_state
            FROM aqp_duel d JOIN aqp_run a ON a.run_id=d.base_run JOIN aqp_run b ON b.run_id=d.next_run
            """;
    /** 将实验查询结果还原成对比任务的规则。 */
    private static final RowMapper<Job> JOB=(r,n)->new Job(r.getString("duel_id"),
            PlanCodec.decode(r.getString("definition"),Request.class),r.getString("base_run"),
            r.getString("next_run"),r.getString("plan_digest"),r.getString("actor"),
            Instant.ofEpochMilli(r.getLong("ms")).toString(),r.getString("base_state"),r.getString("next_state"));

    /**
     * 组合已授权端口和数据库目录。目标按创建时间正序，版本和实验按创建时间倒序，实验最多取最近 100 个。
     *
     * @param ports 已授权的本机端口
     * @return 端口、目标、版本与历史实验目录
     */
    public Catalog catalog(List<Integer> ports) {
        return new Catalog(ports,db.query("SELECT * FROM aqp_eval_target ORDER BY created_at,target_id",TARGET),
                db.query(VERSIONS+"ORDER BY created_at DESC,version_id",VERSION),
                db.query(JOBS+" ORDER BY d.created_at DESC,d.duel_id LIMIT 100",JOB));
    }

    /**
     * 新增登记后的部署目标。
     *
     * @param input 被测目标登记请求
     * @param actor 执行操作的认证账号
     * @return 登记后的部署目标
     */
    public Target add(Registration input,String actor) {
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO aqp_eval_target(target_id,name,port,actor) VALUES(?,?,?,?)",
                id,input.name().strip(),input.port(),actor);
        return target(id,false);
    }

    /**
     * 读取指定编号的部署目标。
     *
     * <p>提交计划时持有共享锁，阻止并发停用或重命名。</p>
     *
     * @param id 被测目标编号
     * @param lock 是否锁定读取的记录
     * @return 指定编号的部署目标
     */
    public Target target(String id,boolean lock) {
        return db.query("SELECT * FROM aqp_eval_target WHERE target_id=?"+(lock?" FOR SHARE":""),TARGET,id)
                .stream().findFirst().orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
    }

    /**
     * 修改目标并递增版本号。
     *
     * <p>更新目标元数据，已冻结的历史名称与端口原样保留。</p>
     *
     * @param id 被测目标编号
     * @param input 被测目标修改请求
     * @param actor 执行操作的认证账号
     * @return 最新的目标记录
     * @throws com.ai.aqp.exception.EvaluationException 目标记录已被其他操作修改，更新条件不再匹配时
     */
    public Target edit(String id,Edit input,String actor) {
        if(db.update("UPDATE aqp_eval_target SET name=?,enabled=?,actor=?,generation=generation+1 WHERE target_id=? AND generation=?",
                input.name().strip(),input.enabled(),actor,id,input.generation())!=1)
            throw conflict("目标已变更，请刷新后再操作");
        return target(id,false);
    }

    /**
     * 将目标当时的名称、端口和调用方已验签的运行清单一并固化，返回新版本。
     *
     * @param t 待冻结的目标
     * @param input 将目标固化为可复现版本的请求
     * @param manifest 被测服务返回的运行清单
     * @param actor 执行操作的认证账号
     * @return 冻结的部署版本
     */
    public Version freeze(Target t,Freeze input,String manifest,String actor) {
        String id=UUID.randomUUID().toString();
        db.update("""
                INSERT INTO aqp_target_version(version_id,target_id,target_name,port,label,note,manifest,actor)
                VALUES (?,?,?,?,?,?,?,?)
                """,id,t.id(),t.name(),t.port(),input.label().strip(),input.note().strip(),manifest,actor);
        return version(id);
    }

    /**
     * 查询指定的冻结版本。
     *
     * <p>版本读取不依赖目标当前是否启用。</p>
     *
     * @param id 冻结版本编号
     * @return 指定的冻结版本
     */
    public Version version(String id) {
        return db.query(VERSIONS+"WHERE version_id=?",VERSION,id).stream().findFirst()
                .orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
    }

    /**
     * 查询对比实验及两侧状态，未找到时为空。
     *
     * <p>提交重试先查幂等记录，允许原目标离线时取回历史编号。</p>
     *
     * @param id 双版本实验编号
     * @return 对比实验及两侧状态，未找到时为空
     */
    public Optional<Job> find(String id) {
        return db.query(JOBS+" WHERE d.duel_id=?",JOB,id).stream().findFirst();
    }

    /**
     * 保存实验与两侧批次的关联。
     *
     * <p>同一事务中最后写配对关系，任意失败必须回滚两批和试次。</p>
     *
     * @param id 双版本实验编号
     * @param source 附带预检摘要的实验提交请求
     * @param left 基线批次编号
     * @param right 候选批次编号
     * @param actor 执行操作的认证账号
     * @return 已登记的实验记录
     */
    public Job insert(String id,Submission source,String left,String right,String actor) {
        var r=source.request();
        db.update("""
                INSERT INTO aqp_duel(duel_id,title,baseline,candidate,base_run,next_run,plan_digest,definition,actor)
                VALUES (?,?,?,?,?,?,?,?,?)
                """,id,r.title().strip(),r.baseline().toString(),r.candidate().toString(),left,right,
                source.digest(),PlanCodec.encode(r),actor);
        return find(id).orElseThrow();
    }
}
