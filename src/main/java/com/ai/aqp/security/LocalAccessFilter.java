package com.ai.aqp.security;

import com.ai.aqp.config.AqpProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 两个互斥的本机主体。审核人只能读取与审批，禁止从其他写入口成为修订作者。 */
@Component
public class LocalAccessFilter extends OncePerRequestFilter {

    private final byte[] credentials;

    private final byte[] reviewer;

    /** 初始化评测员和可选审核人，拒绝使用相同口令。 */
    public LocalAccessFilter(AqpProperties properties,
            @org.springframework.beans.factory.annotation.Value("${AQP_REVIEWER_PASSWORD:}") String secret) {
        if (!secret.isEmpty() && (secret.isBlank() || secret.length() < 16 || secret.equals(properties.password())
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(secret))) {
            throw new IllegalArgumentException("审核口令必须独立，至少 16 个 ASCII 字符");
        }
        reviewer = secret.isEmpty() ? null : ("Basic " + Base64.getEncoder().encodeToString(
                ("reviewer:" + secret).getBytes(StandardCharsets.US_ASCII))).getBytes(StandardCharsets.US_ASCII);
        String password = properties.password();
        credentials = ("Basic " + Base64.getEncoder().encodeToString(
                ("evaluator:" + password).getBytes(StandardCharsets.US_ASCII))).getBytes(StandardCharsets.US_ASCII);
    }

    /** 先检查本机访问条件，再解析身份并限制审核人的写操作。 */
    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Content-Security-Policy",
                "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; object-src 'none'");
        // 所有页面和健康检查共用本机边界，写请求额外要求专用请求头。
        if (!"127.0.0.1".equals(req.getRemoteAddr()) ||
                !("127.0.0.1".equals(req.getServerName()) || "localhost".equals(req.getServerName())) ||
                (!"GET".equals(req.getMethod()) && !"1".equals(req.getHeader("X-AQP")))) {
            res.setStatus(403);
            return;
        }
        // 保留脚本 Basic 认证，页面改用独立会话。拒绝时不触发浏览器原生挑战框。
        String path = req.getRequestURI();
        if ("GET".equals(req.getMethod()) && java.util.Set.of("/login.html","/login.js","/login.css").contains(path)) {
            chain.doFilter(req, res);
            return;
        }
        if ("POST".equals(req.getMethod()) && "/auth/logout".equals(path)) {
            if (req.getSession(false) != null) req.getSession(false).invalidate();
            res.setStatus(204);
            return;
        }
        String auth = req.getHeader("Authorization");
        boolean basic = auth != null && MessageDigest.isEqual(credentials, auth.getBytes(StandardCharsets.US_ASCII));
        String actor = basic ? "evaluator" : null;
        if (auth != null && reviewer != null && MessageDigest.isEqual(reviewer, auth.getBytes(StandardCharsets.US_ASCII))) {
            actor = "reviewer";
        }
        if ("POST".equals(req.getMethod()) && "/auth/login".equals(path)) {
            if (actor == null) {
                res.setStatus(401);
                return;
            }
            if (req.getSession(false) != null) req.getSession(false).invalidate();
            req.getSession(true).setAttribute("actor", actor);
            res.setStatus(204);
            return;
        }
        var session = req.getSession(false);
        // 只有未提供认证头时才沿用登录会话，显式提交的错误凭据不能回退到已有身份。
        if (actor == null && auth == null && session != null) actor = (String) session.getAttribute("actor");
        if (actor == null) {
            if ("GET".equals(req.getMethod()) && ("/".equals(path) || "/index.html".equals(path) || "/studio.html".equals(path))) {
                req.getRequestDispatcher("/login.html").forward(req,res);
                return;
            }
            res.setStatus(401);
            return;
        }
        if ("reviewer".equals(actor) && !"GET".equals(req.getMethod())
                && !("POST".equals(req.getMethod()) && path.matches("/aqp/v1/workflow/issues/[a-fA-F0-9-]{36}/correct"))
                && !java.util.Set.of(
                "/aqp/v1/workflow/reviews","/aqp/v1/workflow/report-reviews","/aqp/v1/workflow/replacements").contains(path)) {
            res.setStatus(403);
            return;
        }
        req.setAttribute("aqp.actor", actor);
        chain.doFilter(req, res);
    }
}
