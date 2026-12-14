package com.DocSystem.agent.controller;

import com.DocSystem.agent.monitoring.RateLimitService;
import com.DocSystem.entity.User;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.UrlPathHelper;

/**
 * Authenticates Agent requests with the shared DocSys session and limits execution.
 * API keys and origin headers do not identify a DocSys user.
 */
@Component
public class ApiAuthInterceptor implements HandlerInterceptor {

    private static final String RATE_LIMIT_CHECKED = ApiAuthInterceptor.class.getName() + ".rateLimitChecked";
    private final RateLimitService rateLimitService;
    private final UrlPathHelper pathHelper = new UrlPathHelper();

    @Autowired
    public ApiAuthInterceptor(RateLimitService rateLimitService) {
        this.rateLimitService = rateLimitService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String path = pathHelper.getPathWithinApplication(request);
        String method = request.getMethod();
        if (("GET".equals(method) || "HEAD".equals(method))
                && ("/agent/health".equals(path) || "/agent/".equals(path))) {
            return true;
        }

        // 智能体总开关查询（AI 图标显示依赖，免登录：仅返回布尔开关无敏感信息，
        // 个人版本地文件编辑等免登录场景也要能取到；写接口仍要求管理员登录）
        if (("GET".equals(method) || "HEAD".equals(method))
                && "/agent/config/agent-enabled".equals(path)) {
            return true;
        }

        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute("login_user") instanceof User)) {
            //个人版本地文件编辑（免登录）：请求带authCode（localFileEdit用途，绑定localFileUser）时放行，
            //controller侧currentUser同样会解析该身份；权限边界=authCode绑定的个人版仓库
            User localFileEditUser = com.DocSystem.common.BaseFunction.getUserForLocalFileEditAuthCode(request.getParameter("authCode"));
            if (localFileEditUser == null) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write(
                    "{\"success\":false,\"message\":\"NOT_LOGGED_IN\",\"data\":null}");
                return false;
            }
        }

        // Spring 4 also maps suffixes and trailing slashes to these execution handlers.
        // Confirmation, cancellation and other control requests do not consume tokens.
        if (!path.matches("/agent/(execute|executeSmart|stream)(\\.[^/]+)?/?")
                || Boolean.TRUE.equals(request.getAttribute(RATE_LIMIT_CHECKED))) {
            return true;
        }

        String clientIp = request.getRemoteAddr();
        if (!rateLimitService.tryConsume(clientIp, null)) {
            long retryAfter = Math.max(1, rateLimitService.getSecondsUntilNextAvailable(clientIp, null));
            response.setStatus(429);
            response.setContentType("application/json;charset=UTF-8");
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            response.getWriter().write(
                "{\"success\":false,\"message\":\"Rate limit exceeded. Try again in " + retryAfter + " seconds.\",\"data\":null}");
            return false;
        }
        request.setAttribute(RATE_LIMIT_CHECKED, Boolean.TRUE);
        return true;
    }

    @Override
    public void postHandle(HttpServletRequest request, HttpServletResponse response,
            Object handler, ModelAndView modelAndView) throws Exception {
        // No post-processing required.
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
            Object handler, Exception ex) throws Exception {
        // Also releases a slot when the handler fails before async processing starts.
        rateLimitService.releaseSseSlot(request);
    }
}
