package com.DocSystem.agent.controller;

import com.DocSystem.agent.monitoring.AgentMetrics;
import com.DocSystem.entity.User;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Administrator-only snapshot of process-local, bounded Agent meters. */
@RestController
public class AgentMetricsController {
    private final AgentMetrics metrics;

    @Autowired
    public AgentMetricsController(AgentMetrics metrics) { this.metrics = metrics; }

    @GetMapping("/agent/metrics")
    public ResponseEntity<Map<String, Object>> snapshot(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        HttpSession session = request.getSession(false);
        Object value = session == null ? null : session.getAttribute("login_user");
        if (!(value instanceof User) || ((User) value).getName() == null || ((User) value).getName().trim().isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Collections.<String, Object>singletonMap("error", "NOT_LOGGED_IN"));
        }
        User user = (User) value;
        if (user.getType() == null || user.getType() < 1) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Collections.<String, Object>singletonMap("error", "Administrator access required"));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scope", "current_process_since_start");
        result.put("timeUnit", "seconds");
        result.put("llmRequestTiming", "HTTP attempt until response headers or failure; excludes body reads, first token and full generation");
        result.put("llmRequestOutcome", "success means HTTP 2xx headers; later body or generation failures are not included");
        result.put("meters", metrics.snapshot());
        return ResponseEntity.ok(result);
    }
}
