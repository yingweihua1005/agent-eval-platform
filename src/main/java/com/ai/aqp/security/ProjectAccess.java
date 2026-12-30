package com.ai.aqp.security;

import static com.ai.aqp.exception.EvaluationException.*;
import com.ai.aqp.config.AqpProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 按控制库隔离项目，维护成员、密码与版本。部署账号继续沿用原来的凭据，不赋予管理权限。 */
@Service
@RequiredArgsConstructor
public class ProjectAccess implements ApplicationRunner {
    private final JdbcTemplate db;
    private final AqpProperties settings;
    private final Pbkdf2PasswordEncoder encoder=Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    /** 兼容部署脚本的审核凭据，未设置时该部署账号不能登录。 */
    @Value("${AQP_REVIEWER_PASSWORD:}") private String reviewerPassword;
    /** 只检索当前控制库的成员关系；未授权用户与不存在的用户一律拒绝。 */
    private static final String MEMBERS="""
        FROM aqp_user u JOIN aqp_project_member m ON m.user_id=u.id
        JOIN aqp_project p ON p.id=m.project_id
        """;

    /**
     * 首次启动生成随机管理口令，仅写入本机所有者可读文件，重启不重置任何已有账号。
     * @param args 应用启动参数，不接受命令行明文口令
     * @throws IOException 无法安全创建初始凭据时终止启动
     */
    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        if (!reviewerPassword.isEmpty() && (reviewerPassword.isBlank()
                || reviewerPassword.equals(settings.password()) || !StandardCharsets.US_ASCII.newEncoder().canEncode(reviewerPassword)))
            throw new IllegalArgumentException("审核口令须为非空白的 ASCII 字符，且与评测口令不同");
        lock();
        if (db.queryForObject("SELECT COUNT(*) FROM aqp_project_member WHERE role_code='admin'",Integer.class)>0) return;
        Path dir=Files.createDirectories(Path.of("local"));
        byte[] random=new byte[24];
        new SecureRandom().nextBytes(random);
        String password=Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Path file=Files.createTempFile(dir,"initial-admin-",".txt",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(file,password+"\n");
        insert("admin","项目管理员","admin",password);
        log("system","初始化管理员","admin",201,"首次部署");
    }

    /** 锁定唯一项目，串行化成员授权，禁止在同一控制库中混用多个项目。 */
    private void lock() {
        db.queryForObject("SELECT id FROM aqp_project FOR UPDATE",Long.class);
    }

    /**
     * 校验脚本或网页登录凭据，旧会话只核对授权版本，绝不缓存密码。
     * @param name 登录名
     * @param password 明文只在本次认证时使用，恢复会话时为空
     * @param revision 会话的授权版本，凭据登录时为空
     * @return 有效项目成员或空值
     */
    public Member authenticate(String name,String password,Long revision) {
        if(name==null || !name.matches("[a-z][a-z0-9_.-]{2,39}")) return null;
        return db.query("SELECT username,role_code,u.revision,project_key,p.name,password_hash "+MEMBERS+
                " WHERE username=? AND u.enabled=1",rs->{
            if (!rs.next()) return null;
            String hash=rs.getString(6);
            var user=new Member(rs.getString(1),rs.getString(2),rs.getLong(3),rs.getString(4),rs.getString(5),hash==null);
            if (revision!=null) return revision==user.revision()?user:null;
            // 未配置审核口令时预期值为空，必须先拒绝空密码，避免启用已关闭的部署账号。
            if (password==null || password.isEmpty()) return null;
            if(hash!=null) return encoder.matches(password,hash)?user:null;
            String expected=switch(name) {
                case "evaluator" -> settings.password();
                case "reviewer" -> reviewerPassword;
                default -> "";
            };
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),password.getBytes(StandardCharsets.UTF_8))?user:null;
        },name);
    }

    /**
     * 记录登录时间，遇到并发撤权不更新旧版本。
     * @param member 刚通过凭据校验的成员
     */
    public void login(Member member) {
        db.update("UPDATE aqp_user SET last_login=NOW(3) WHERE username=? AND revision=?",member.name(),member.revision());
    }

    /**
     * 读取系统设置，显式列出可返回的非敏感字段。
     * @return 用户、项目、目标和操作日志
     */
    public Map<String,Object> overview() {
        return Map.of("project",db.queryForMap("SELECT project_key,name,description,revision FROM aqp_project"),
            "users",db.queryForList("SELECT username,display_name,enabled,role_code,u.revision,last_login,password_hash IS NULL AS managed "+
                    MEMBERS+" ORDER BY u.id"),
            "agents",db.queryForList("SELECT target_id,name,port,enabled,generation,environment_name,timeout_seconds FROM aqp_eval_target ORDER BY port"),
            "logs",db.queryForList("SELECT actor,action,object_key,status_code,summary,created_at FROM aqp_operation_log ORDER BY id DESC LIMIT 100"));
    }

    /**
     * 创建项目成员，用户名永久保留，避免历史审批记录指向新身份。
     * @param name 登录名
     * @param label 成员姓名
     * @param role 角色
     * @param password 初始口令
     */
    private void insert(String name,String label,String role,String password) {
        db.update("INSERT INTO aqp_user(username,display_name,password_hash) VALUES(?,?,?)",name,label,encode(password));
        db.update("INSERT INTO aqp_project_member(project_id,user_id,role_code) SELECT p.id,u.id,? FROM aqp_project p CROSS JOIN aqp_user u WHERE username=?",role,name);
    }

    /**
     * 校验个人账号的新密码并加盐编码，供新增成员、管理员重置和个人改密共用。
     * @param password 非空的可见 ASCII 字符串，不含空格
     * @return 密码散列
     * @throws com.ai.aqp.exception.EvaluationException 密码为空或包含不支持的字符时
     */
    private String encode(String password) {
        if(password==null || !password.matches("[!-~]+")) throw invalid("密码不能为空，只能使用可见 ASCII 字符，不含空格");
        return encoder.encode(password);
    }

    /**
     * 保存成员，角色变化、停用和重置密码均撤销已有会话。禁止管理员撤销自己的权限。
     * @param input 成员编辑内容，版本零表示新建
     * @param actor 实际操作人
     * @throws com.ai.aqp.exception.EvaluationException 修改自身、部署账号、密码不合规或授权已变更
     */
    @Transactional
    public void save(UserChange input,String actor) {
        lock();
        String name=input.username(),label=input.displayName().strip(),role=input.role();
        if (name.equals(actor)) throw invalid("不能修改自己的授权，请使用个人修改密码入口");
        if (input.revision()==0) {
            if (!input.enabled()) throw invalid("新账号须启用");
            insert(name,label,role,input.password());
            log(actor,"新增成员",name,201,role);
            return;
        }
        var old=db.queryForMap("SELECT u.id AS account_id,role_code,enabled "+MEMBERS+
            " WHERE username=? AND u.revision=? FOR UPDATE",name,input.revision());
        boolean reset=input.password()!=null && !input.password().isEmpty();
        if (Set.of("evaluator","reviewer").contains(name))
            throw invalid("部署账号仅由部署配置维护");
        // MySQL 多表 UPDATE 的影响行数包含账号和角色，不能用它判断单个账号是否匹配。
        // 在同一事务内分别校验账号版本和授权，任一写入失败均回滚。
        int count=db.update("""
            UPDATE aqp_user SET display_name=?,enabled=?,password_hash=COALESCE(?,password_hash),revision=revision+1
            WHERE id=? AND revision=?
            """,label,input.enabled(),reset?encode(input.password()):null,old.get("account_id"),input.revision());
        if(count!=1) throw conflict("成员已更新，请刷新");
        if(!role.equals(old.get("role_code")) && db.update(
                "UPDATE aqp_project_member SET role_code=? WHERE user_id=? AND role_code=?",
                role,old.get("account_id"),old.get("role_code"))!=1)
            throw conflict("项目授权已变化，请刷新");
        log(actor,"修改成员",name,200,old.get("role_code")+" / "+old.get("enabled")+" → "+role+" / "+input.enabled()+(reset?"，重置密码":""));
    }

    /**
     * 校验当前密码后变更个人密码，旧登录会话全部失效。
     * @param member 已登录成员
     * @param old 当前口令
     * @param next 新口令
     * @throws com.ai.aqp.exception.EvaluationException 部署账号、密码不匹配或会话已失效
     */
    @Transactional
    public void password(Member member,String old,String next) {
        if(member.managed() || !member.equals(authenticate(member.name(),old,null)) || Objects.equals(old,next))
            throw invalid("原密码错误、新旧密码相同或为部署账号");
        if(db.update("UPDATE aqp_user SET password_hash=?,revision=revision+1 WHERE username=? AND revision=?",
                encode(next),member.name(),member.revision())!=1) throw conflict("账号已变更，请重新登录");
        log(member.name(),"修改密码",member.name(),200,"撤销旧会话");
    }

    /**
     * 保存项目说明，不能改变底层数据源和历史资产归属。
     * @param project 项目信息
     * @throws com.ai.aqp.exception.EvaluationException 项目编号或版本不匹配
     * @param actor 管理员
     */
    @Transactional
    public void project(ProjectChange project,String actor) {
        var before=db.queryForObject("SELECT name FROM aqp_project FOR UPDATE",String.class);
        if(db.update("UPDATE aqp_project SET name=?,description=?,revision=revision+1 WHERE project_key=? AND revision=?",
                project.name().strip(),project.description().strip(),project.key(),project.revision())!=1)
            throw conflict("当前项目不匹配或信息已更新");
        log(actor,"修改项目",project.key(),200,before+" → "+project.name());
    }

    /**
     * 维护已授权的目标参数，沿用目标原有的并发版本。
     * @param port 受控端口
     * @param label 环境显示名
     * @param timeout 读取超时秒数
     * @param generation 页面加载时版本
     * @throws com.ai.aqp.exception.EvaluationException 目标已被其他人修改
     * @param actor 管理员
     */
    @Transactional
    public void connection(int port,String label,int timeout,int generation,String actor) {
        var prior=db.queryForMap("SELECT environment_name,timeout_seconds FROM aqp_eval_target WHERE port=? AND generation=? FOR UPDATE",port,generation);
        if(db.update("""
            UPDATE aqp_eval_target SET environment_name=?,timeout_seconds=?,actor=?,generation=generation+1
            WHERE port=? AND generation=?
            """,label,timeout,actor,port,generation)!=1) throw conflict("目标已变更，请刷新");
        log(actor,"修改连接",String.valueOf(port),200,prior.get("environment_name")+" / "+prior.get("timeout_seconds")+"s → "+label+" / "+timeout+"s");
    }

    /**
     * 仅记录明确列出的对象和状态，不读取请求体、口令、问答与查询参数。
     * @param actor 操作者
     * @param action 操作名称
     * @param object 对象或请求标识
     * @param status 响应状态
     * @param summary 安全摘要
     */
    public void log(String actor,String action,String object,int status,String summary) {
        db.update("INSERT INTO aqp_operation_log(actor,action,object_key,status_code,summary) VALUES(?,?,?,?,?)",
            actor,action,object,status,summary);
    }
}
