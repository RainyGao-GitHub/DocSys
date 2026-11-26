package com.DocSystem.agent.controller;

import com.DocSystem.agent.skill.PrivateWorkflow;
import com.DocSystem.agent.skill.PrivateWorkflowService;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSONObject;
import java.util.Collections;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Management only: run capture and tool execution are server-side service calls. */
@RestController
@RequestMapping("/agent/api/workflows")
public class PrivateWorkflowController {
    private final PrivateWorkflowService workflows;

    @Autowired
    public PrivateWorkflowController(PrivateWorkflowService workflows) {
        this.workflows = workflows;
    }

    @GetMapping
    public Object list(HttpServletRequest request) {
        return workflows.list(owner(request));
    }

    @GetMapping("/stats")
    public Object stats(HttpServletRequest request) {
        return workflows.stats(owner(request));
    }

    @GetMapping("/recommendations")
    public Object recommendations(HttpServletRequest request) {
        return workflows.recommendations(owner(request));
    }

    @GetMapping("/{id}")
    public Object get(@PathVariable("id") String id, HttpServletRequest request) {
        return workflows.get(owner(request), id);
    }

    @PostMapping("/{id}/approve")
    public Object approve(@PathVariable("id") String id, HttpServletRequest request) {
        return workflows.approve(owner(request), id);
    }

    @PutMapping("/{id}/enabled")
    public Object enabled(@PathVariable("id") String id, @RequestBody Map<String, Object> body,
                          HttpServletRequest request) {
        String owner = owner(request);
        if (!body.keySet().equals(Collections.singleton("enabled")) || !(body.get("enabled") instanceof Boolean)) {
            throw new PrivateWorkflow.Failure(HttpStatus.UNPROCESSABLE_ENTITY, "Expected only a boolean enabled field");
        }
        return workflows.setEnabled(owner, id, (Boolean) body.get("enabled"));
    }

    @DeleteMapping("/{id}")
    public Object delete(@PathVariable("id") String id, HttpServletRequest request) {
        workflows.delete(owner(request), id);
        return Collections.singletonMap("deleted", true);
    }

    @PostMapping("/{id}/preview")
    public Object preview(@PathVariable("id") String id, @RequestBody Map<String, Object> body,
                          HttpServletRequest request) {
        String owner = owner(request);
        if (!body.keySet().equals(Collections.singleton("inputs")) || !(body.get("inputs") instanceof Map)) {
            throw new PrivateWorkflow.Failure(HttpStatus.UNPROCESSABLE_ENTITY, "Expected only an inputs object");
        }
        JSONObject inputs = (JSONObject) com.alibaba.fastjson.JSON.toJSON(body.get("inputs"));
        return workflows.preview(owner, id, inputs);
    }

    @PutMapping("/runs/{runId}/feedback")
    public Object feedback(@PathVariable("runId") String runId, @RequestBody Map<String, Object> body,
                           HttpServletRequest request) {
        String owner = owner(request);
        if (!body.keySet().equals(Collections.singleton("helpful")) || !(body.get("helpful") instanceof Boolean)) {
            throw new PrivateWorkflow.Failure(HttpStatus.UNPROCESSABLE_ENTITY, "Expected only a boolean helpful field");
        }
        return workflows.feedback(owner, runId, (Boolean) body.get("helpful"));
    }

    private String owner(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object login = session == null ? null : session.getAttribute("login_user");
        if (!(login instanceof User) || ((User) login).getName() == null || ((User) login).getName().trim().isEmpty()) {
            throw new PrivateWorkflow.Failure(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN");
        }
        return ((User) login).getName();
    }

    @ExceptionHandler(PrivateWorkflow.Failure.class)
    public ResponseEntity<Map<String, String>> failure(PrivateWorkflow.Failure failure) {
        return ResponseEntity.status(failure.status).body(Collections.singletonMap("error", failure.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> unavailable(Exception failure) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Collections.singletonMap("error", "Private workflow operation failed"));
    }
}
