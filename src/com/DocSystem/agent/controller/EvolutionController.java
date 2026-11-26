package com.DocSystem.agent.controller;

import com.DocSystem.agent.evolution.ExperienceMemory;
import com.DocSystem.agent.evolution.SelfDiagnostics;
import com.DocSystem.entity.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import java.util.HashMap;
import java.util.Map;

/**
 * Evolution API - 自主进化系统接口
 *
 * 提供 Soul 达尔文进化系统的监控和管理接口
 */
@RestController
@RequestMapping("/agent/api/evolution")
public class EvolutionController {

    private final ExperienceMemory experienceMemory;
    private final SelfDiagnostics selfDiagnostics;

    @Autowired
    public EvolutionController(ExperienceMemory experienceMemory, SelfDiagnostics selfDiagnostics) {
        this.experienceMemory = experienceMemory;
        this.selfDiagnostics = selfDiagnostics;
    }

    private User currentUser(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object value = session == null ? null : session.getAttribute("login_user");
        if (!(value instanceof User)) return null;
        User user = (User) value;
        return user.getName() == null || user.getName().trim().isEmpty() ? null : user;
    }

    private ResponseEntity<Map<String, Object>> accessError(User user, boolean adminRequired) {
        HttpStatus status;
        String message;
        if (user == null) {
            status = HttpStatus.UNAUTHORIZED;
            message = "NOT_LOGGED_IN";
        } else if (adminRequired && (user.getType() == null || user.getType() < 1)) {
            status = HttpStatus.FORBIDDEN;
            message = "Administrator access required";
        } else {
            return null;
        }
        Map<String, Object> response = new HashMap<>();
        response.put("status", "error");
        response.put("message", message);
        return ResponseEntity.status(status).body(response);
    }

    /**
     * 获取完整学习统计（主接口）
     * 返回经验系统和诊断系统的综合数据
     */
    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getStats(HttpServletRequest request) {
        User user = currentUser(request);
        ResponseEntity<Map<String, Object>> denied = accessError(user, false);
        if (denied != null) return denied;
        Map<String, Object> stats = new HashMap<>();

        // 经验系统统计
        Map<String, Object> expStats = experienceMemory.getStats();

        // 诊断系统状态
        Map<String, Object> diagStats = selfDiagnostics.getHealthStatus();
        if (user.getType() != null && user.getType() >= 1) {
            stats.put("experience", expStats);
            stats.put("diagnostics", diagStats);
        } else {
            // Only these aggregate fields are used by the existing evolution panel.
            Map<String, Object> publicExperience = new HashMap<>();
            publicExperience.put("intentPatterns", expStats.get("intentPatterns"));
            publicExperience.put("totalExecutions", expStats.get("totalExecutions"));
            publicExperience.put("recentSuccessRate", expStats.get("recentSuccessRate"));
            stats.put("experience", publicExperience);
            Map<String, Object> publicDiagnostics = new HashMap<>();
            publicDiagnostics.put("health", diagStats.get("health"));
            publicDiagnostics.put("healthScore", diagStats.get("healthScore"));
            stats.put("diagnostics", publicDiagnostics);
        }

        // 计算进化等级 (基于模式数量)
        int patterns = (int) expStats.getOrDefault("intentPatterns", 0);
        int level = Math.min(10, patterns / 3 + 1);
        stats.put("evolutionLevel", level);

        // 计算进化进度 (0-100%)
        int progress = Math.min(100, patterns * 5);
        stats.put("evolutionProgress", progress);

        return ResponseEntity.ok(stats);
    }

    /**
     * 获取意图模式列表
     */
    @GetMapping("/patterns")
    public ResponseEntity<Map<String, Object>> getPatterns(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = accessError(currentUser(request), true);
        if (denied != null) return denied;
        Map<String, Object> result = new HashMap<>();
        result.put("patterns", experienceMemory.getAllPatterns());
        return ResponseEntity.ok(result);
    }

    /**
     * 获取特定意图详情
     */
    @GetMapping("/patterns/{intent}")
    public ResponseEntity<Map<String, Object>> getPattern(
            @PathVariable("intent") String intent, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = accessError(currentUser(request), true);
        if (denied != null) return denied;
        ExperienceMemory.IntentPattern pattern = experienceMemory.getPattern(intent);
        if (pattern == null) {
            Map<String, Object> errData = new HashMap<>();
            errData.put("error", "Pattern not found for intent: " + intent);
            return ResponseEntity.ok(errData);
        }
        Map<String, Object> result = new HashMap<>();
        result.put("intent", pattern.intent);
        result.put("pattern", pattern.pattern);
        result.put("successCount", pattern.successCount);
        result.put("lastSeen", pattern.lastSeen);
        result.put("sampleQueries", pattern.sampleQueries.size());
        result.put("keywords", pattern.keywords);
        return ResponseEntity.ok(result);
    }

    /**
     * 获取性能报告
     */
    @GetMapping("/performance")
    public ResponseEntity<Map<String, Object>> getPerformance(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = accessError(currentUser(request), true);
        if (denied != null) return denied;
        Map<String, Object> report = selfDiagnostics.getPerformanceReport();
        report.put("recommendations", selfDiagnostics.getRecommendations());
        return ResponseEntity.ok(report);
    }

    /**
     * 获取健康状态
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> getHealth(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = accessError(currentUser(request), true);
        if (denied != null) return denied;
        Map<String, Object> health = selfDiagnostics.getHealthStatus();
        health.put("recommendations", selfDiagnostics.getRecommendations());
        health.put("timestamp", System.currentTimeMillis());
        return ResponseEntity.ok(health);
    }

    /**
     * 获取失败分析
     */
    @GetMapping("/failures")
    public ResponseEntity<Map<String, Object>> getFailures(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = accessError(currentUser(request), true);
        if (denied != null) return denied;
        return ResponseEntity.ok(experienceMemory.analyzeFailures());
    }

    /**
     * 清除告警
     */
    @PostMapping("/alerts/clear")
    public ResponseEntity<Map<String, Object>> clearAlerts(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = accessError(currentUser(request), true);
        if (denied != null) return denied;
        selfDiagnostics.clearAlerts();
        Map<String, Object> result = new HashMap<>();
        result.put("success", true);
        result.put("message", "Alerts cleared");
        result.put("timestamp", System.currentTimeMillis());
        return ResponseEntity.ok(result);
    }
}
