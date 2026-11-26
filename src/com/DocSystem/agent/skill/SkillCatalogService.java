package com.DocSystem.agent.skill;

import com.DocSystem.agent.config.AgentConfigEntity;
import com.DocSystem.agent.learning.entity.SkillMetadata;
import com.DocSystem.agent.learning.repository.SkillMetadataRepository;
import com.DocSystem.agent.permission.SkillRiskRegistry;
import com.DocSystem.agent.repository.AgentConfigRepository;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** User-scoped discovery and the authorization check used by skill dispatch. */
@Service
public class SkillCatalogService {
    private final AgentConfigRepository config;
    private final SkillMetadataRepository metadata;
    private final EnhancedSkillManager manager;

    @Autowired
    public SkillCatalogService(AgentConfigRepository config, SkillMetadataRepository metadata) {
        this(config, metadata, EnhancedSkillManager.getInstance());
    }

    SkillCatalogService(AgentConfigRepository config, SkillMetadataRepository metadata, EnhancedSkillManager manager) {
        this.config = config;
        this.metadata = metadata;
        this.manager = manager;
    }

    public static final class AccessError extends RuntimeException {
        public final HttpStatus status;
        public AccessError(HttpStatus status, String message) { super(message); this.status = status; }
    }

    public JSONObject search(User user, String query, int offset, int limit) {
        return search(user, query, offset, limit, false);
    }

    public JSONObject search(User user, String query, int offset, int limit, boolean includeDisabled) {
        String username = username(user);
        if (offset < 0 || limit < 1 || limit > 100) {
            throw new AccessError(HttpStatus.BAD_REQUEST, "offset must be nonnegative and limit must be 1..100");
        }
        JSONObject settings = settings(username);
        String term = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<EnhancedSkill> skills = new ArrayList<>(manager.getAllSkills());
        skills.sort(Comparator.comparing(EnhancedSkill::getId));
        List<JSONObject> matches = new ArrayList<>();
        for (EnhancedSkill skill : skills) {
            SkillMetadata meta = manager.isBuiltIn(skill.getId()) ? null : metadata.findBySkillId(skill.getId());
            if (!visible(username, skill, meta)) continue;
            boolean enabled = enabled(settings, skill.getId());
            if (!enabled && !includeDisabled) continue;
            String text = skill.getId() + " " + skill.getName() + " " + skill.getDescription();
            if (!text.toLowerCase(Locale.ROOT).contains(term)
                    && !skill.getId().equals(EnhancedSkillManager.canonicalId(term))) continue;
            matches.add(item(skill, meta, enabled));
        }
        int start = Math.min(offset, matches.size());
        int end = start + Math.min(limit, matches.size() - start);
        JSONObject result = new JSONObject(true);
        result.put("items", new ArrayList<>(matches.subList(start, end)));
        result.put("total", matches.size());
        result.put("offset", offset);
        result.put("limit", limit);
        result.put("nextOffset", end < matches.size() ? end : null);
        return result;
    }

    public JSONObject describe(User user, String skillId) {
        String username = username(user);
        EnhancedSkill skill = requireVisible(username, skillId);
        SkillMetadata meta = manager.isBuiltIn(skill.getId()) ? null : metadata.findBySkillId(skill.getId());
        // Recheck before returning metadata if another request changed visibility.
        if (!visible(username, skill, meta)) throw missing();
        JSONObject result = item(skill, meta, enabled(settings(username), skill.getId()));
        JSONObject parameters = new JSONObject(true);
        List<String> names = new ArrayList<>(skill.getParameters().keySet());
        names.sort(String::compareTo);
        for (String name : names) {
            SkillParameter parameter = skill.getParameters().get(name);
            JSONObject value = new JSONObject(true);
            value.put("type", parameter.getType());
            value.put("description", parameter.getDescription());
            value.put("required", parameter.isRequired());
            value.put("allowedValues", parameter.getAllowedValues());
            parameters.put(name, value);
        }
        result.put("parameters", parameters);
        result.put("instructions", manager.getInstructions(skill.getId()));
        return result;
    }

    /** Metadata is never returned before the same visibility check used by discovery. */
    public JSONObject metadata(User user, String skillId) {
        JSONObject detail = describe(user, skillId);
        detail.remove("parameters");
        detail.remove("instructions");
        return detail;
    }

    public synchronized JSONObject setEnabled(User user, String skillId, boolean enabled) {
        String username = username(user);
        EnhancedSkill skill = requireVisible(username, skillId);
        JSONObject value = settings(username);
        value.getJSONObject("enabled").put(skill.getId(), enabled);
        String key = configKey(username);
        String json = value.toJSONString();
        if (config.selectByKey("user", key) == null) config.insert(new AgentConfigEntity("user", key, json));
        else config.update("user", key, json);
        AgentConfigEntity saved = config.selectByKey("user", key);
        if (saved == null || !json.equals(saved.getConfigValue())) throw new IllegalStateException("Skill setting was not saved");
        return describe(user, skill.getId());
    }

    /** Authors manage their own external visibility; publishing requires a DocSys administrator. */
    public synchronized JSONObject setVisibility(User user, String skillId, String visibility) {
        String username = username(user);
        EnhancedSkill skill = requireVisible(username, skillId);
        if (manager.isBuiltIn(skill.getId())) throw new AccessError(HttpStatus.CONFLICT, "System skill visibility is fixed");
        SkillMetadata meta = metadata.findBySkillId(skill.getId());
        if (!visible(username, skill, meta)) throw missing();
        if (!username.equals(meta.getCreatorId())) throw new AccessError(HttpStatus.FORBIDDEN, "Only the skill author can change visibility");
        if (!"PRIVATE".equals(visibility) && !"PUBLIC".equals(visibility)) {
            throw new AccessError(HttpStatus.BAD_REQUEST, "Only PRIVATE or PUBLIC is supported without a trusted tenant");
        }
        if ("PUBLIC".equals(visibility) && (user.getType() == null || user.getType() < 1)) {
            throw new AccessError(HttpStatus.FORBIDDEN, "Publishing a skill requires administrator access");
        }
        meta.setVisibility(visibility);
        meta.setTenantId(null);
        meta.setAllowedUserIds(null);
        metadata.updateById(meta);
        SkillMetadata saved = metadata.findBySkillId(skill.getId());
        if (saved == null || !visibility.equals(saved.getVisibility()) || saved.getTenantId() != null || saved.getAllowedUserIds() != null) {
            throw new IllegalStateException("Skill visibility was not saved");
        }
        return describe(user, skill.getId());
    }

    /** Internal dispatch contract: username comes from the authenticated AgentContext. */
    public String requireExecutable(String username, String skillId) {
        if (username == null || username.trim().isEmpty()) throw new AccessError(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN");
        EnhancedSkill skill = requireVisible(username, skillId);
        if (!enabled(settings(username), skill.getId())) throw new AccessError(HttpStatus.CONFLICT, "Skill is disabled");
        if (java.util.Arrays.asList("docx", "pptx", "xlsx").contains(skill.getId())) {
            throw new AccessError(HttpStatus.CONFLICT, "Office guidance is an instruction skill: use describe_skill, then the Office tools");
        }
        return skill.getId();
    }

    private EnhancedSkill requireVisible(String username, String skillId) {
        EnhancedSkill skill = manager.getSkill(skillId);
        if (skill == null) throw missing();
        SkillMetadata meta = manager.isBuiltIn(skill.getId()) ? null : metadata.findBySkillId(skill.getId());
        if (!visible(username, skill, meta)) throw missing();
        return skill;
    }

    private boolean visible(String username, EnhancedSkill skill, SkillMetadata meta) {
        if (manager.isBuiltIn(skill.getId())) return true;
        if (meta == null || !skill.getId().equals(meta.getSkillId()) || meta.getVisibilityEnum() == null) return false;
        if (meta.getVisibilityEnum() == SkillMetadata.Visibility.PUBLIC) return true;
        // No trusted tenant is available. An allow-list cannot override PRIVATE or tenant membership.
        return username.equals(meta.getCreatorId());
    }

    private JSONObject item(EnhancedSkill skill, SkillMetadata meta, boolean enabled) {
        JSONObject result = new JSONObject(true);
        result.put("id", skill.getId());
        result.put("name", skill.getName());
        result.put("description", skill.getDescription());
        result.put("category", skill.getCategory());
        result.put("version", skill.getVersion());
        result.put("risk", SkillRiskRegistry.resolve(skill.getId(), skill.getRisk()).id);
        result.put("declaredRisk", skill.getRisk());
        result.put("builtIn", manager.isBuiltIn(skill.getId()));
        result.put("type", java.util.Arrays.asList("docx", "pptx", "xlsx").contains(skill.getId()) ? "instructions" : "executable");
        result.put("enabled", enabled);
        result.put("visibility", meta == null ? "SYSTEM" : meta.getVisibility());
        return result;
    }

    private JSONObject settings(String username) {
        AgentConfigEntity row = config.selectByKey("user", configKey(username));
        if (row == null) {
            JSONObject result = new JSONObject(true);
            result.put("owner", username);
            result.put("enabled", new JSONObject(true));
            return result;
        }
        JSONObject result = JSON.parseObject(row.getConfigValue());
        if (result == null || !username.equals(result.getString("owner")) || result.getJSONObject("enabled") == null) {
            throw new IllegalStateException("Invalid skill settings");
        }
        for (Object value : result.getJSONObject("enabled").values()) {
            if (!(value instanceof Boolean)) throw new IllegalStateException("Invalid skill setting value");
        }
        return result;
    }

    private static boolean enabled(JSONObject settings, String id) {
        return !Boolean.FALSE.equals(settings.getJSONObject("enabled").get(id));
    }

    private static String username(User user) {
        if (user == null || user.getName() == null || user.getName().trim().isEmpty()) {
            throw new AccessError(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN");
        }
        return user.getName();
    }

    private static AccessError missing() { return new AccessError(HttpStatus.NOT_FOUND, "Skill not found"); }

    private static String configKey(String username) {
        try {
            return "skills:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(username.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
