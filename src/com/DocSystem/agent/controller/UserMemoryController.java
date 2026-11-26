package com.DocSystem.agent.controller;

import com.DocSystem.agent.memory.UserMemoryEntity;
import com.DocSystem.agent.repository.UserMemoryRepository;
import com.DocSystem.entity.User;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Current-user memory management. Do not log keys, values or repository exception text. */
@RestController
@RequestMapping("/agent/api/memory")
public class UserMemoryController {
    private final UserMemoryRepository repository;

    @Autowired
    public UserMemoryController(UserMemoryRepository repository) { this.repository = repository; }

    @GetMapping
    public Object list(HttpServletRequest request) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (UserMemoryEntity item : repository.selectByUsername(username(request))) result.add(item(item));
        return result;
    }

    @GetMapping("/{key:.+}")
    public Object get(@PathVariable("key") String key, HttpServletRequest request) {
        String username = username(request);
        validateKey(key);
        UserMemoryEntity found = repository.selectByKey(username, key);
        if (found == null) throw new AccessError(HttpStatus.NOT_FOUND, "Memory not found");
        return item(found);
    }

    @PutMapping("/{key:.+}")
    public synchronized Object put(@PathVariable("key") String key, @RequestBody Map<String, Object> body,
                                   HttpServletRequest request) {
        String username = username(request);
        validateKey(key);
        if (!body.keySet().equals(Collections.singleton("value")) || !(body.get("value") instanceof String)) {
            throw new AccessError(HttpStatus.BAD_REQUEST, "Expected only a string value");
        }
        String value = (String) body.get("value");
        if (repository.selectByKey(username, key) == null) repository.insert(username, key, value);
        else repository.update(username, key, value);
        UserMemoryEntity saved = repository.selectByKey(username, key);
        if (saved == null || !value.equals(saved.getMemValue())) throw new IllegalStateException("Memory save was not confirmed");
        return item(saved);
    }

    @DeleteMapping("/{key:.+}")
    public synchronized Object delete(@PathVariable("key") String key, HttpServletRequest request) {
        String username = username(request);
        validateKey(key);
        if (repository.selectByKey(username, key) == null) throw new AccessError(HttpStatus.NOT_FOUND, "Memory not found");
        repository.deleteByKey(username, key);
        if (repository.selectByKey(username, key) != null) throw new IllegalStateException("Memory delete was not confirmed");
        return Collections.singletonMap("deleted", true);
    }

    private static Map<String, Object> item(UserMemoryEntity value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("key", value.getMemKey());
        result.put("value", value.getMemValue());
        result.put("updatedAt", value.getUpdatedAt());
        return result;
    }

    private static String username(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object user = session == null ? null : session.getAttribute("login_user");
        if (!(user instanceof User) || ((User) user).getName() == null || ((User) user).getName().trim().isEmpty()) {
            throw new AccessError(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN");
        }
        return ((User) user).getName();
    }

    private static void validateKey(String key) {
        if (key == null || key.trim().isEmpty() || key.length() > 128) {
            throw new AccessError(HttpStatus.BAD_REQUEST, "Memory key must contain 1..128 characters");
        }
    }

    private static final class AccessError extends RuntimeException {
        final HttpStatus status;
        AccessError(HttpStatus status, String message) { super(message); this.status = status; }
    }

    @ExceptionHandler(AccessError.class)
    public ResponseEntity<Map<String, String>> denied(AccessError error) {
        return ResponseEntity.status(error.status).body(Collections.singletonMap("error", error.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> unavailable(Exception error) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Collections.singletonMap("error", "Memory operation failed"));
    }
}
