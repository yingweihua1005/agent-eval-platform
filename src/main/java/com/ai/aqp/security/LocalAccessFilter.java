package com.ai.aqp.security;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 校验回环访问、凭据和项目授权。只把账号与授权版本存入会话，每次请求重读成员权限。 */
@Component
@RequiredArgsConstructor
public class LocalAccessFilter extends OncePerRequestFilter {
    private final ProjectAccess access;
    private final org.springframework.core.env.Environment environment;

    /**
     * 保留目标管理与只读清单入口，服务端阻断旧协议任务。
     * @param path 工作台 API 路径
     * @param read 是否只读
     * @return 此路径是否适用于客服部署
     */
    static boolean customerRoute(String path,boolean read) {
        if (path.matches("/aqp/v1/workflow/trials/[^/]+/business.*")
                || path.contains("/issues/") && path.endsWith("/verify")) return false;
        if (path.equals(API+"duels") || path.equals(API+"quality")) return read;
        if (path.startsWith(API+"duels/")) return path.equals(API+"duels/targets") || path.startsWith(API+"duels/targets/");
        return !path.startsWith(API+"quality/") && !path.startsWith(API+"business/")
                && !path.startsWith(API+"experiments/") && !path.equals(API+"workflow/report-reviews");
    }
    private static final String API="/aqp/v1/";
    private static final Set<String> REVIEW=Set.of(API+"console/inspections",API+"workflow/report-reviews",API+"workflow/replacements");

    /**
     * 有显式认证头时不回退到会话身份。
     * @param req 本机请求
     * @return 有效成员，认证失败为空
     */
    private Member resolve(HttpServletRequest req) {
        String header=req.getHeader("Authorization");
        if(header!=null){
            if(!header.startsWith("Basic ")) return null;
            try {
                String pair=new String(Base64.getDecoder().decode(header.substring(6)),StandardCharsets.US_ASCII);
                int split=pair.indexOf(':');
                return split<1?null:access.authenticate(pair.substring(0,split),pair.substring(split+1),null);
            } catch(IllegalArgumentException bad) {return null;}
        }
        HttpSession session=req.getSession(false);
        if(session==null || !(session.getAttribute("revision") instanceof Long version))return null;
        return access.authenticate((String)session.getAttribute("actor"),null,version);
    }

    /**
     * 管理、审批、普通编辑分开授权，送审和批准共用的接口再由业务层逐动作判断。
     * @param user 当前项目成员
     * @param path 已校验的请求路径
     * @param read 是否为读取
     * @return 是否允许进入业务层
     */
    private boolean allowed(Member user,String path,boolean read) {
        if (com.ai.aqp.codec.EvaluationWire.PROTOCOL.equals(environment.getProperty("AQP_AGENT_PROTOCOL"))
                && !customerRoute(path,read)) return false;
        if(path.startsWith(API+"management/") || !read && path.matches("/aqp/v1/duels/targets(/[^/]+)?"))return user.role().equals("admin");
        if(read || path.equals(API+"password"))return true;
        if(REVIEW.contains(path) || path.matches("/aqp/v1/workflow/issues/[a-fA-F0-9-]{36}/correct"))return user.reviewer();
        if(path.matches("/aqp/v1/workflow/issues/[a-fA-F0-9-]{36}/actions"))return user.editor() || user.reviewer();
        if(path.equals(API+"workflow/reviews") || path.equals(API+"console/inspection-actions"))return user.editor() || user.reviewer();
        return user.editor();
    }

    /**
     * 统一登录、会话撤销、写入鉴权和请求级审计；不记录请求正文和原始认证信息。
     * @param req 工作台请求
     * @param res 认证状态及业务响应
     * @param chain 后续过滤链
     * @throws ServletException 下游处理失败
     * @throws IOException 网络写入失败
     */
    @Override
    protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("Cache-Control","no-store");
        res.setHeader("Referrer-Policy","no-referrer");
        res.setHeader("Content-Security-Policy","default-src 'self'; frame-ancestors 'none'; base-uri 'none'; object-src 'none'");
        String path=req.getRequestURI();
        boolean read="GET".equals(req.getMethod());
        if(!"127.0.0.1".equals(req.getRemoteAddr()) || !Set.of("127.0.0.1","localhost").contains(req.getServerName())
                || !path.matches("/[a-zA-Z0-9_./:-]*") || path.contains("//") || path.contains("..") || path.contains("/.")
                || !read && (!"POST".equals(req.getMethod()) || !"1".equals(req.getHeader("X-AQP")))){
            res.setStatus(403);return;
        }
        if(read && Set.of("/login.html","/login.js","/login.css").contains(path)){
            chain.doFilter(req,res);return;
        }
        Member user;
        try {
            user=resolve(req);
        } catch(org.springframework.dao.DataAccessException unavailable) {
            // 授权库不可用时拒绝进入工作台，不能回退到旧会话。
            res.setStatus(503);
            return;
        }
        boolean returned=false;
        try {
            if(!read && "/auth/logout".equals(path)){
                if(req.getSession(false)!=null)req.getSession(false).invalidate();
                res.setStatus(204);return;
            }
            if(user==null){
                if(read && Set.of("/","/index.html","/studio.html").contains(path))
                    req.getRequestDispatcher("/login.html").forward(req,res);
                else res.setStatus(401);
                return;
            }
            // 未指定项目时沿用账号所属项目。重复声明可能使代理和应用选择不同项目，统一拒绝。
            var requested=req.getHeaders("X-AQP-Project");
            if(requested.hasMoreElements() && (!user.project().equals(requested.nextElement()) || requested.hasMoreElements())){
                res.setStatus(403);return;
            }
            if(!read && "/auth/login".equals(path)){
                if(req.getHeader("Authorization")==null){res.setStatus(401);return;}
                if(req.getSession(false)!=null)req.getSession(false).invalidate();
                access.login(user);
                req.getSession(true).setAttribute("actor",user.name());
                req.getSession().setAttribute("revision",user.revision());
                res.setStatus(204);return;
            }
            if(!allowed(user,path,read)){res.setStatus(403);return;}
            req.setAttribute("aqp.actor",user.name());
            req.setAttribute("aqp.member",user);
            chain.doFilter(req,res);
            returned=true;
        } finally {
            int status=!returned && !res.isCommitted() && res.getStatus()==200 ? 500 : res.getStatus();
            if(!read || status>=400){
                String key=req.getHeader("Idempotency-Key");
                String id=key!=null && key.matches("[0-9a-fA-F-]{36}")?key:"";
                // 只记匹配的路由模板。未知路径可能含有用户输入，禁止直接落库。
                Object matched=req.getAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                String action=matched instanceof String pattern?pattern:
                    Set.of("/auth/login","/auth/logout",API+"management/settings",API+"management/users",
                            API+"management/connection",API+"management/project",API+"password",API+"runs",
                            API+"console/handoffs",API+"duels/targets",API+"workflow/reviews").contains(path)
                            || REVIEW.contains(path)?path:"访问被拒绝";
                access.log(user==null?"匿名":user.name(),action.substring(0,Math.min(120,action.length())),id,status,
                        status>=500?"服务异常":status==403?"权限不足":status==401?"认证失败":status>=400?"请求被拒绝":"");
            }
        }
    }
}
