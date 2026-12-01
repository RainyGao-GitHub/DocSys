package com.DocSystem.agent.llm;

import com.DocSystem.agent.learning.entity.UserCustomLlmModel;
import com.DocSystem.agent.learning.repository.UserCustomLlmModelRepository;
import com.DocSystem.common.BaseFunction;
import com.DocSystem.common.entity.LLMConfig;
import com.DocSystem.common.entity.SystemLLMConfig;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 用户自定义 LLM 模型服务 + 模型选择解析器。
 *
 * <p>模型来源三类：
 * <ul>
 *   <li>全局模型：官方云服务（dw.mxsdoc.com）下发，商业版 AgentCloudSupport 提供，selector = {@code global:<key>}</li>
 *   <li>系统模型：DocSystem 后台配置的 {@link BaseFunction#systemLLMConfig}，所有用户可见，selector = {@code sys:<idx>} 或 {@code sys:<name>}</li>
 *   <li>用户自定义模型：本表 user_custom_llm_models，仅本人可见，selector = {@code user:<id>}</li>
 * </ul>
 *
 * <p>默认模型优先级（未显式选择时）：系统模型第 1 个 &gt; 全局模型第 1 个 &gt; 无（报未配置）。</p>
 */
@Service
public class UserLlmModelService {

    private UserCustomLlmModelRepository repository;

    @Autowired(required = false)
    public void setSqlSessionFactory(SqlSessionFactory sqlSessionFactory) {
        // Single-model CRUD needs affected-row counts; the shared BATCH template returns a sentinel.
        repository = new SqlSessionTemplate(sqlSessionFactory, ExecutorType.SIMPLE)
                .getMapper(UserCustomLlmModelRepository.class);
    }

    // ==================== CRUD ====================

    public List<UserCustomLlmModel> listForUser(String userId) {
        if (repository == null || userId == null) return new ArrayList<>();
        List<UserCustomLlmModel> list = repository.findByUserId(userId);
        return list != null ? list : new ArrayList<>();
    }

    public UserCustomLlmModel get(Long id, String userId) {
        if (repository == null || id == null || userId == null) return null;
        return repository.findByIdAndUserId(id, userId);
    }

    public UserCustomLlmModel create(String userId, String tenantId, String name,
            String modelName, String endpoint, String apiKey, String settings) {
        if (repository == null) return null;
        UserCustomLlmModel m = new UserCustomLlmModel();
        m.setUserId(userId);
        m.setTenantId(tenantId);
        m.setName(name);
        m.setModelName(modelName);
        m.setEndpoint(endpoint);
        m.setApiKey(apiKey);
        m.setSettings(settings);
        LocalDateTime now = LocalDateTime.now();
        m.setCreatedAt(now);
        m.setUpdatedAt(now);
        repository.insert(m);
        return m;
    }

    /**
     * 更新自定义模型。apiKey 为 null/空时保留原值（前端编辑时留空 = 不改 Key）。
     * @return 更新后的实体；行不存在或不属于该用户则返回 null。
     */
    public UserCustomLlmModel update(Long id, String userId, String name,
            String modelName, String endpoint, String apiKey, String settings) {
        if (repository == null || id == null || userId == null) return null;
        UserCustomLlmModel existing = repository.findByIdAndUserId(id, userId);
        if (existing == null) return null;
        String candidate = settings == null ? existing.getSettings() : settings;
        if (settings != null || (candidate != null && !candidate.trim().isEmpty())) {
            String error = settings == null
                    ? "已保存的 settings 不是合法的 JSON 对象，请提供新的合法 settings 修复后再保存"
                    : "settings 必须是合法的 JSON 对象，不能为 null 或非对象值";
            Object parsed;
            try {
                parsed = com.alibaba.fastjson.JSON.parse(candidate,
                        com.alibaba.fastjson.parser.Feature.DisableSpecialKeyDetect);
            } catch (com.alibaba.fastjson.JSONException invalid) {
                throw new IllegalArgumentException(error);
            }
            if (!(parsed instanceof com.alibaba.fastjson.JSONObject)) throw new IllegalArgumentException(error);
        }
        existing.setName(name);
        existing.setModelName(modelName);
        existing.setEndpoint(endpoint);
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            existing.setApiKey(apiKey);
        }
        if (settings != null) existing.setSettings(settings);
        existing.setUpdatedAt(LocalDateTime.now());
        repository.updateByIdAndUserId(existing);
        return existing;
    }

    public boolean delete(Long id, String userId) {
        if (repository == null || id == null || userId == null) return false;
        return repository.deleteByIdAndUserId(id, userId) > 0;
    }

    // ==================== 选择解析 ====================

    /** Resolve an explicit model or fail; only an absent selector uses the system default. */
    public ResolvedLlmConfig resolve(String selector, String userId) {
        if (selector == null || selector.trim().isEmpty()) return defaultSystem();
        String selected = selector.trim();
        if (selected.startsWith("user:")) {
            Long id;
            try {
                id = Long.valueOf(selected.substring("user:".length()));
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("模型选择参数无效，请重新选择模型");
            }
            if (id <= 0) throw new IllegalArgumentException("模型选择参数无效，请重新选择模型");
            UserCustomLlmModel model = get(id, userId);
            if (model == null) throw new IllegalArgumentException("所选个人模型不存在或无权限，请重新选择模型");
            return new ResolvedLlmConfig(model.getEndpoint(), model.getModelName(), model.getApiKey(), model.getName(),
                    ResolvedLlmConfig.parseSupportsVisionFromJson(model.getSettings()),
                    ResolvedLlmConfig.parseMaxTokensFromJson(model.getSettings()));
        }
        if (selected.startsWith("global:")) {
            String key = selected.substring("global:".length()).trim();
            if (key.isEmpty()) {
                throw new IllegalArgumentException("模型选择参数无效，请重新选择模型");
            }
            AgentCloudSupport cloud = AgentCloudSupportFactory.getInstance();
            if (cloud == null || !cloud.enabled()) {
                throw new IllegalArgumentException("全局大模型未启用或当前版本不支持");
            }
            ResolvedLlmConfig resolved = cloud.resolve(key);
            if (resolved == null) {
                throw new IllegalArgumentException("所选全局模型不存在或暂不可用，请稍后重试或切换其他模型");
            }
            return resolved;
        }
        if (selected.startsWith("sys:")) {
            String rest = selected.substring("sys:".length());
            if (rest.isEmpty()) throw new IllegalArgumentException("模型选择参数无效，请重新选择模型");
            LLMConfig model;
            try {
                model = resolveSystem(rest);
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("模型选择参数无效，请重新选择模型");
            }
            if (model == null) throw new IllegalArgumentException("所选系统模型不存在或不可用，请重新选择模型");
            return toResolved(model);
        }
        throw new IllegalArgumentException("模型选择参数无效，请重新选择模型");
    }

    /** rest 为纯数字则按 index，否则按 name 匹配。逻辑与 ReposController.getLLMConfigByIndexOrName 一致。 */
    private LLMConfig resolveSystem(String rest) {
        SystemLLMConfig cfg = BaseFunction.systemLLMConfig;
        if (cfg == null || !cfg.enabled || cfg.llmConfigList == null || cfg.llmConfigList.isEmpty()) {
            return null;
        }
        if (rest != null && rest.matches("[0-9]+")) {
            int idx = Integer.parseInt(rest);
            if (idx >= 0 && idx < cfg.llmConfigList.size()) {
                return cfg.llmConfigList.get(idx);
            }
            return null;
        }
        for (LLMConfig c : cfg.llmConfigList) {
            if (c.name != null && c.name.equals(rest)) {
                return c;
            }
        }
        return null;
    }

    /** 默认模型：系统模型第 1 个；系统未配置时回落全局模型第 1 个（官方云服务） */
    private ResolvedLlmConfig defaultSystem() {
        SystemLLMConfig cfg = BaseFunction.systemLLMConfig;
        if (cfg != null && cfg.enabled && cfg.llmConfigList != null && !cfg.llmConfigList.isEmpty()) {
            return toResolved(cfg.llmConfigList.get(0));
        }
        AgentCloudSupport cloud = AgentCloudSupportFactory.getInstance();
        if (cloud != null && cloud.enabled()) {
            String key = cloud.defaultModelKey();
            if (key != null) {
                return cloud.resolve(key);
            }
        }
        return null;
    }

    private ResolvedLlmConfig toResolved(LLMConfig c) {
        return new ResolvedLlmConfig(c.url, c.modelName, c.apikey, c.name,
                ResolvedLlmConfig.parseSupportsVision(c.settings),
                ResolvedLlmConfig.parseMaxTokens(c.settings));
    }
}
