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

/** 实验配置与运行关系。冻结后无修改版本的 SQL，停用目标不影响报告回看。 */
@Repository
@RequiredArgsConstructor
public class DuelRepository {
    private final JdbcTemplate db;
    private static final RowMapper<Target> TARGET=(r,n)->new Target(r.getString("id"),r.getString("name"),
            r.getInt("port"),r.getBoolean("enabled"),r.getInt("generation"));
    private static final RowMapper<Version> VERSION=(r,n)->new Version(r.getString("id"),r.getString("target_id"),
            r.getString("target_name"),r.getInt("port"),r.getString("label"),r.getString("note"),
            r.getString("manifest"),r.getString("actor"),Instant.ofEpochMilli(r.getLong("ms")).toString());
    private static final String VERSIONS="SELECT *,UNIX_TIMESTAMP(created_at)*1000 ms FROM aqp_target_version ";
    private static final String JOBS="""
            SELECT d.*,UNIX_TIMESTAMP(d.created_at)*1000 ms,a.status base_state,b.status next_state
            FROM aqp_duel d JOIN aqp_run a ON a.run_id=d.base_run JOIN aqp_run b ON b.run_id=d.next_run
            """;
    private static final RowMapper<Job> JOB=(r,n)->new Job(r.getString("id"),
            PlanCodec.decode(r.getString("definition"),Request.class),r.getString("base_run"),
            r.getString("next_run"),r.getString("plan_digest"),r.getString("actor"),
            Instant.ofEpochMilli(r.getLong("ms")).toString(),r.getString("base_state"),r.getString("next_state"));

    /** 目录按时间倒序，所有编号可直接访问。 */
    public Catalog catalog(List<Integer> ports) {
        return new Catalog(ports,db.query("SELECT * FROM aqp_eval_target ORDER BY created_at,id",TARGET),
                db.query(VERSIONS+"ORDER BY created_at DESC,id",VERSION),
                db.query(JOBS+" ORDER BY d.created_at DESC,d.id LIMIT 100",JOB));
    }

    /** 登记成功后返回数据库实际保存的状态。 */
    public Target add(Registration input,String actor) {
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO aqp_eval_target(id,name,port,actor) VALUES(?,?,?,?)",
                id,input.name().strip(),input.port(),actor);
        return target(id,false);
    }

    /** 提交计划时持有共享锁，阻止并发停用或重命名。 */
    public Target target(String id,boolean lock) {
        return db.query("SELECT * FROM aqp_eval_target WHERE id=?"+(lock?" FOR SHARE":""),TARGET,id)
                .stream().findFirst().orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
    }

    /** 更新目标元数据，已冻结的历史名称与端口原样保留。 */
    public Target edit(String id,Edit input,String actor) {
        if(db.update("UPDATE aqp_eval_target SET name=?,enabled=?,actor=?,generation=generation+1 WHERE id=? AND generation=?",
                input.name().strip(),input.enabled(),actor,id,input.generation())!=1)
            throw conflict("目标已变更，请刷新后再操作");
        return target(id,false);
    }

    /** 只接受服务端实际读取并验签的清单。 */
    public Version freeze(Target t,Freeze input,String manifest,String actor) {
        String id=UUID.randomUUID().toString();
        db.update("""
                INSERT INTO aqp_target_version(id,target_id,target_name,port,label,note,manifest,actor)
                VALUES (?,?,?,?,?,?,?,?)
                """,id,t.id(),t.name(),t.port(),input.label().strip(),input.note().strip(),manifest,actor);
        return version(id);
    }

    /** 版本读取不依赖目标当前是否启用。 */
    public Version version(String id) {
        return db.query(VERSIONS+"WHERE id=?",VERSION,id).stream().findFirst()
                .orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
    }

    /** 提交重试先查幂等记录，允许原目标离线时取回历史编号。 */
    public Optional<Job> find(String id) {
        return db.query(JOBS+" WHERE d.id=?",JOB,id).stream().findFirst();
    }

    /** 同一事务中最后写配对关系，任意失败必须回滚两批和试次。 */
    public Job insert(String id,Submission source,String left,String right,String actor) {
        var r=source.request();
        db.update("""
                INSERT INTO aqp_duel(id,title,baseline,candidate,base_run,next_run,plan_digest,definition,actor)
                VALUES (?,?,?,?,?,?,?,?,?)
                """,id,r.title().strip(),r.baseline().toString(),r.candidate().toString(),left,right,
                source.digest(),PlanCodec.encode(r),actor);
        return find(id).orElseThrow();
    }
}
