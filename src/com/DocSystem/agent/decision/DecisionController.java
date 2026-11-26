package com.DocSystem.agent.decision;

import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import java.util.Collections;
import java.util.Map;

@RestController
@RequestMapping("/agent/decisions")
public class DecisionController {
    private final DecisionService decisions;

    @Autowired
    public DecisionController(DecisionService decisions) {
        this.decisions = decisions;
    }

    @RequestMapping(method = RequestMethod.GET)
    public ResponseEntity<Map<String, Object>> list(@RequestParam("sessionId") String sessionId,
            HttpServletRequest request) {
        String username = username(request);
        if (username == null) return reply(HttpStatus.UNAUTHORIZED, "message", "NOT_LOGGED_IN");
        try {
            return reply(HttpStatus.OK, "decisions", decisions.list(sessionId, username));
        } catch (SecurityException denied) {
            return reply(HttpStatus.FORBIDDEN, "message", denied.getMessage());
        }
    }

    @RequestMapping(path = "/answer", method = RequestMethod.POST, consumes = "application/json")
    public ResponseEntity<Map<String, Object>> answer(@RequestBody JSONObject input, HttpServletRequest request) {
        String username = username(request);
        if (username == null) return reply(HttpStatus.UNAUTHORIZED, "message", "NOT_LOGGED_IN");
        try {
            return reply(HttpStatus.OK, "decision", decisions.answer(text(input, "sessionId"), username,
                    text(input, "decisionId"), text(input, "answer")));
        } catch (SecurityException denied) {
            return reply(HttpStatus.FORBIDDEN, "message", denied.getMessage());
        } catch (IllegalArgumentException invalid) {
            return reply(HttpStatus.BAD_REQUEST, "message", invalid.getMessage());
        } catch (IllegalStateException conflict) {
            return reply(HttpStatus.CONFLICT, "message", conflict.getMessage());
        }
    }

    private static String text(JSONObject input, String field) {
        Object value = input.get(field);
        if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
            throw new IllegalArgumentException(field + " 必须为非空字符串");
        }
        return (String) value;
    }

    private static String username(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object user = session == null ? null : session.getAttribute("login_user");
        return user instanceof User ? ((User) user).getName() : null;
    }

    private static ResponseEntity<Map<String, Object>> reply(HttpStatus status, String key, Object value) {
        return new ResponseEntity<>(Collections.singletonMap(key, value), status);
    }
}
