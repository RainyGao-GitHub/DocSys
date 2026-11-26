package com.DocSystem.agent.controller;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.focus.AgentFocusSupport;
import com.DocSystem.common.ErrorCode;
import com.DocSystem.entity.User;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Validate an original product locator with current document permissions; never infer a redirect. */
@RestController
@RequestMapping("/agent/products")
public class ProductController {
    private final DocSysClient client;

    @Autowired
    public ProductController(DocSysClient client) {
        this.client = client;
    }

    @PostMapping("/resolve")
    public AgentResponse resolve(@RequestBody Map<String, Object> body,
                                 HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        HttpSession session = request.getSession(false);
        Object login = session == null ? null : session.getAttribute("login_user");
        if (!(login instanceof User) || ((User) login).getName() == null || ((User) login).getName().trim().isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return AgentResponse.error("NOT_LOGGED_IN", ErrorCode.NOT_LOGIN);
        }
        Object id = body == null ? null : body.get("vid");
        if (body == null || body.size() != 3 || !(id instanceof Integer || id instanceof Long)
                || ((Number) id).longValue() <= 0 || ((Number) id).longValue() > Integer.MAX_VALUE
                || !(body.get("path") instanceof String) || !(body.get("name") instanceof String)) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return AgentResponse.error("需要 vid（正整数）、path（根目录为空串）和 name；不接受其他字段", ErrorCode.INVALID_PARAM);
        }
        Integer vid = ((Number) id).intValue();
        String path = (String) body.get("path");
        String name = (String) body.get("name");
        if (name.trim().isEmpty() || ".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0
                || (path + name).indexOf('\\') >= 0 || (path + name).matches("(?s).*[\\x00-\\x1f\\x7f].*")) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return AgentResponse.error("文件名或目录路径无效", ErrorCode.INVALID_PARAM);
        }
        path = AgentFocusSupport.normalizePath(path);
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                return AgentResponse.error("目录路径不能包含 ..", ErrorCode.INVALID_PARAM);
            }
        }
        try {
            DocSysClient requestClient = client.copyWithSession(session.getId(), ((User) login).getName());
            Map<String, Object> result = requestClient.getDoc(vid, null, path, name);
            if (result == null) {
                response.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
                return AgentResponse.error("产物校验失败，服务端未返回结果，请重试", ErrorCode.INTERNAL);
            }
            if (!"ok".equals(result.get("status"))) {
                Object rawCode = result.get("errorCode");
                String code = rawCode instanceof String && !((String) rawCode).isEmpty() ? (String) rawCode : ErrorCode.INTERNAL;
                if (ErrorCode.DOC_NOT_FOUND.equals(code)) {
                    return AgentResponse.error("该历史产物已移动或删除，原位置已失效，无法从此链接定位；请重新搜索。", code);
                }
                String message = ErrorCode.NOT_LOGIN.equals(code) ? "登录已失效，请重新登录"
                        : ErrorCode.NO_PERMISSION.equals(code) ? "当前没有访问该产物的权限" : "产物校验失败，请根据错误码处理或重试";
                return AgentResponse.error(message, code);
            }
            if (!(result.get("data") instanceof Map)) {
                response.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
                return AgentResponse.error("产物校验响应缺少文档信息", ErrorCode.INTERNAL);
            }
            Map<?, ?> doc = (Map<?, ?>) result.get("data");
            if (!vid.equals(doc.get("vid")) || !(doc.get("path") instanceof String)
                    || !path.equals(AgentFocusSupport.normalizePath((String) doc.get("path")))
                    || !name.equals(doc.get("name"))
                    || !(Integer.valueOf(1).equals(doc.get("type")) || Integer.valueOf(2).equals(doc.get("type")))
                    || (doc.get("docId") != null && !(doc.get("docId") instanceof Integer || doc.get("docId") instanceof Long))) {
                response.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
                return AgentResponse.error("产物校验响应与原始定位不一致，请重新搜索", ErrorCode.INTERNAL);
            }
            // Only locator fields leave the server; getDoc also contains text and internal paths.
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("vid", vid);
            target.put("path", path);
            target.put("name", name);
            if (doc.get("docId") != null) target.put("docId", ((Number) doc.get("docId")).longValue());
            return AgentResponse.ok(target);
        } catch (Exception failure) {
            response.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
            return AgentResponse.error("产物校验服务不可用，请稍后重试", ErrorCode.INTERNAL);
        }
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public AgentResponse invalidBody(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        response.setHeader("Cache-Control", "private, no-store");
        return AgentResponse.error("请求体必须是包含 vid、path、name 的 JSON 对象", ErrorCode.INVALID_PARAM);
    }
}
