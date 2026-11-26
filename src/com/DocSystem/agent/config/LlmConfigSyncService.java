package com.DocSystem.agent.config;

import com.DocSystem.agent.llm.LLMService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Synchronizes the default LLM configuration from DocSystem's in-memory settings.
 * Invoked by AgentInitService after DocSystem initialization, with the existing
 * environment configuration fallback.
 */
@Component
public class LlmConfigSyncService {

    private static final Logger log = LoggerFactory.getLogger(LlmConfigSyncService.class);

    @Value("${llm.endpoint:}")
    private String envEndpoint;

    @Value("${llm.model:}")
    private String envModel;

    @Value("${llm.api-key:}")
    private String envApiKey;

    @Autowired(required = false)
    private LLMService llmService;

    /**
     * 从 DocSystem 同步 AI 模型配置。
     * 合并部署后由 DocSys 的 docSysInit 成功路径统一触发（见 AgentInitService），
     * 不再使用 @PostConstruct 在容器启动时抢跑。
     */
    public void syncLlmConfigFromDocSys() {
        log.info("=== LLM 配置同步（由 docSysInit 触发）===");
        doSyncConfig();
    }

    /**
     * 执行配置同步（内部方法）。
     *
     * 合并部署后 Agent 与 DocSys 同进程，直接读取 DocSys 已加载到内存的
     * {@code BaseFunction.systemLLMConfig}（由 DocSys 在类加载静态块 / docSysInit
     * 中从 docSysConfig.properties 解析），不再通过 HTTP 登录 DocSystem +
     * getAiModelList，从根本上消除启动时的网络阻塞。
     *
     * @return true if sync successful, false otherwise
     */
    private boolean doSyncConfig() {
        try {
            log.info("从 DocSys 内存配置同步 LLM（BaseFunction.systemLLMConfig）...");

            com.DocSystem.common.entity.SystemLLMConfig cfg =
                com.DocSystem.common.BaseFunction.systemLLMConfig;

            if (cfg == null || !cfg.enabled
                    || cfg.llmConfigList == null || cfg.llmConfigList.isEmpty()) {
                log.warn("DocSys 未配置可用 LLM（systemLLMConfig 为空/未启用），使用环境变量配置");
                applyEnvConfig();
                return false;
            }

            // 取第一个可用模型（与原 getAiModelList 取 index 0 语义一致）
            com.DocSystem.common.entity.LLMConfig model = cfg.llmConfigList.get(0);
            String endpoint = model.url;
            String modelName = model.modelName;
            String apiKey = model.apikey;

            log.info("从 DocSys 获取到 LLM 配置: endpoint={}, model={}, apiKey={}",
                    endpoint, modelName, apiKey != null ? maskApiKey(apiKey) : "未设置");

            if (llmService != null) {
                applyConfig(endpoint, modelName, apiKey);
                log.info("✅ LLM 配置已从 DocSys 内存同步成功");
                return true;
            } else {
                log.warn("LLMService 未注入，无法应用配置");
                return false;
            }

        } catch (Exception e) {
            log.error("同步 DocSys LLM 配置时发生异常: {}，使用环境变量配置", e.getMessage());
            log.debug("异常详情:", e);
            applyEnvConfig();
            return false;
        }
    }

    /**
     * 应用 DocSystem 配置到 LLMService
     */
    private void applyConfig(String endpoint, String model, String apiKey) {
        if (llmService == null) {
            log.warn("LLMService 未注入，无法应用配置");
            return;
        }

        // 使用 DocSystem 配置，如果为空则回退到环境变量
        String finalEndpoint = (endpoint != null && !endpoint.isEmpty()) ? endpoint : envEndpoint;
        String finalModel = (model != null && !model.isEmpty()) ? model : envModel;
        String finalApiKey = (apiKey != null && !apiKey.isEmpty()) ? apiKey : envApiKey;

        // 检查是否所有必要配置都为空
        if ((finalEndpoint == null || finalEndpoint.isEmpty()) &&
            (envEndpoint == null || envEndpoint.isEmpty())) {
            log.warn("DocSystem 和环境变量都没有配置 LLM endpoint，使用默认配置");
            return; // 使用 application.yml 中的默认值
        }

        llmService.applyConfig(finalEndpoint, finalModel, finalApiKey);
        log.info("应用配置: endpoint={}, model={}, apiKey={}",
                finalEndpoint, finalModel, finalApiKey != null ? maskApiKey(finalApiKey) : "未设置");
    }

    /**
     * 应用环境变量配置
     */
    private void applyEnvConfig() {
        if (llmService == null) {
            return;
        }

        if (envEndpoint != null && !envEndpoint.isEmpty()) {
            log.info("使用环境变量配置: endpoint={}, model={}", envEndpoint, envModel);
            llmService.applyConfig(envEndpoint, envModel, envApiKey);
        } else {
            log.info("环境变量未设置，使用 application.yml 默认配置");
        }
    }

    /**
     * 遮蔽 API Key 用于日志输出
     */
    private String maskApiKey(String apiKey) {
        if (apiKey == null || apiKey.isEmpty()) {
            return "未设置";
        }
        if (apiKey.length() <= 8) {
            return "***";
        }
        return apiKey.substring(0, 4) + "***" + apiKey.substring(apiKey.length() - 4);
    }
}
