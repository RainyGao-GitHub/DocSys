package com.DocSystem.agent.llm;

import java.util.List;
import java.util.Map;

import org.apache.ibatis.session.SqlSessionFactory;

import com.DocSystem.service.SystemSettingService;
import com.alibaba.fastjson.JSONObject;

/**
 * 全局大模型（官方云服务）支持接口 —— 开源侧唯一依赖点。
 *
 * <p><b>实现位于商业版代码</b>（websocket 包的 {@code AgentCloudSupportImpl}，不开源），
 * 由 {@link AgentCloudSupportFactory} 以 {@code Class.forName} 软加载：
 * 开源构建缺少实现类时本功能整体优雅降级（全局模型/额度不可用，系统/用户自定义模型不受影响），
 * 开源代码不产生任何编译期引用。</p>
 *
 * <p>职责（实现类）：站点注册（serverSN ↔ siteId/siteSecret）、云端模型列表拉取与
 * AES 解密（明文 Key 仅内存，TTL 12h + 401 强制重取）、本地额度计量（免费日额 + 付费授予，
 * 积分 = tokens × 模型倍率）、充值码兑换、管理端授予。</p>
 */
public interface AgentCloudSupport {

    /** 全局模型功能开关（system_setting: llm.global.enabled，默认开） */
    boolean enabled();

    /** 云端配置当前是否可用（有已解密的内存缓存且非空） */
    boolean available();

    /** 模型元数据列表（selector 所需字段 + 倍率；不含 endpoint/apiKey）。无可用配置 → 空列表 */
    List<Map<String, Object>> listModels();

    /** 按 key 解析全局模型（必要时同步刷新缓存）。不可用 → null */
    ResolvedLlmConfig resolve(String key);

    /** 默认全局模型 key（列表第一个启用项）；无 → null */
    String defaultModelKey();

    /** 强制立即刷新云端配置（管理后台手动刷新按钮；普通 TTL 到期的后台刷新由实现自理） */
    JSONObject refreshNow();

    /** 管理后台状态信息：注册状态/siteId/keyEpoch/模型数/上次刷新时间/错误信息 */
    JSONObject adminStatus();

    /**
     * 当前用户额度与用量概况：freeQuota/usedToday/freeRemaining/paidRemaining/
     * tokensToday/callsToday/todayModels（分模型明细）等 —— 供 Agent 页用户自查看。
     */
    JSONObject quotaOverview(String userId);

    /**
     * 用量前置校验（软限额）。
     * @return null = 放行；否则为可直接展示给用户的拒绝文案（含充值引导）
     */
    String checkQuota(String userId, String modelKey);

    /** 用量后置计量与扣减（tokens 估算由调用方完成；中断/异常时也应尽力调用） */
    void recordUsage(String userId, String modelKey, long tokensIn, long tokensOut);

    /** 充值码兑换。返回 {ok, message, credits?, expireTime?} */
    JSONObject redeem(String userId, String code);

    /**
     * 在线领取已购积分（自动到账）：拉取云端该站点+用户的未领取积分证书，逐张走与兑换相同的
     * 验签/绑定/入账路径后回执。内部带节流（60s/用户）。
     * 返回 {ok, credited(本次到账积分), count}
     */
    JSONObject syncEntitlements(String userId);

    /**
     * 依赖注入入口（由开源侧 {@code AgentCloudSupportBootstrap} 在 Spring 起动时调用一次）。
     */
    void wire(SqlSessionFactory sqlSessionFactory, SystemSettingService systemSettingService);
}
