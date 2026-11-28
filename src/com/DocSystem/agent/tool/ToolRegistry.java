package com.DocSystem.agent.tool;

import com.DocSystem.agent.office.OfficeFormat;
import com.DocSystem.agent.run.RunCancellation;

import com.DocSystem.agent.audit.AuditLogSanitizer;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具注册表 —— 管理所有可被 LLM 调用的 {@link ToolDefinition}。
 *
 * <p>线程安全（内部 {@link ConcurrentHashMap}，工具定义不可变），单例即可被多请求并发读取。
 * 执行时按需创建 per-request 工具集（{@link #forUser(boolean)} 按管理员过滤）。</p>
 *
 * <p>对应开发计划 T1.3。</p>
 */
public class ToolRegistry {

    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);

    /** 计划模式下写工具被拒绝时的用户可见文案（模型据此改出计划） */
    public static final String PLAN_MODE_DENY_MESSAGE =
            "当前为计划模式：本次写操作未执行。请先只做调研，并输出一份可执行计划"
            + "（步骤 / 目标对象 / 具体操作），等用户点击「批准并执行」后再动手。";

    /** 工具名 → 定义（有序 LinkedHashMap 保证提示词渲染顺序稳定） */
    private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();

    /** 写操作确认门（needsConfirm 工具执行前调用；默认放行） */
    private volatile WriteConfirmGate confirmGate = WriteConfirmGate.NOOP;

    /** 权限策略上下文（P1）：null = 未接入权限模式，行为与改造前完全一致（每次都问） */
    private volatile com.DocSystem.agent.permission.PermissionContext permissionContext = null;

    /**
     * 权限上下文供应器（2026-10-10 用户裁定 D1）：**非 null 时每次工具调用都取最新上下文**，
     * 使"运行中改档 / 弹窗里批准并记住"在同一请求内**立即生效**
     * （对齐 Claude Code："applies starting with Claude's next tool call in the same turn"）。
     *
     * <p>null → 回落到上面的 {@link #permissionContext} 快照（旧行为，护栏与非 SSE 路径不受影响）。</p>
     */
    private volatile java.util.function.Supplier<com.DocSystem.agent.permission.PermissionContext>
            permissionContextSupplier = null;

    /**
     * 实时读取失败时的保守回落：**标准档 + 无规则 = 该问还问**。
     * 方向必须是"更严"，绝不回落成放行。
     */
    private static final com.DocSystem.agent.permission.PermissionContext CONSERVATIVE_CONTEXT =
            new com.DocSystem.agent.permission.PermissionContext(
                    com.DocSystem.agent.permission.PermissionMode.MANUAL, null);

    /** 执行监听器（每次工具执行后调用；用于审计/指标，默认 no-op） */
    private volatile ToolExecutionListener executionListener = (tool, args, result, durationMs) -> {};

    /**
     * 工具执行监听器 —— 每次 execute() 完成后回调（T4.2 审计 / T4.3 指标）。
     */
    @FunctionalInterface
    public interface ToolExecutionListener {
        /**
         * @param tool        工具定义
         * @param args        实际参数
         * @param result      执行结果（成功/失败）
         * @param durationMs  耗时
         */
        void onExecuted(ToolDefinition tool, JSONObject args, ToolResult result, long durationMs);
    }

    /** Request-local business dependencies; a null return permits normal authorization. */
    @FunctionalInterface
    public interface WriteDependencyCheck {
        ToolResult blockedResult(String tool, JSONObject args);
    }

    private WriteDependencyCheck writeDependencyCheck;

    public void setWriteDependencyCheck(WriteDependencyCheck check) {
        this.writeDependencyCheck = check;
    }

    /** 全局默认实例（可在 Spring 装配时替换为按需构造） */
    private static final ToolRegistry INSTANCE = new ToolRegistry();

    public static ToolRegistry getInstance() {
        return INSTANCE;
    }

    /** 注册工具（同名覆盖，返回旧定义或 null） */
    public synchronized ToolDefinition register(ToolDefinition tool) {
        if (tool == null) {
            throw new IllegalArgumentException("ToolDefinition must not be null");
        }
        if (tools.containsKey(tool.name)) {
            log.warn("Overriding existing tool: {}", tool.name);
        }
        return tools.put(tool.name, tool);
    }

    /** 批量注册 */
    public synchronized void registerAll(Collection<ToolDefinition> defs) {
        for (ToolDefinition t : defs) {
            register(t);
        }
    }

    /** Deferred tool groups: hidden from the model until it loads the group (see {@link ToolGroups}). */
    private final Map<String, String> deferredGroupOf = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> loadedGroups = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Writable Office formats mentioned in this request. */
    private final java.util.Set<String> officeFormats = new java.util.concurrent.ConcurrentSkipListSet<>();
    private static final java.util.regex.Pattern OFFICE_FILE =
            OfficeFormat.writableMentionPattern();

    /** Hides the given registered tools from the model until {@link #loadGroup} is called for their group. */
    public void deferGroup(String group, Collection<String> toolNames) {
        for (String name : toolNames) if (tools.containsKey(name)) deferredGroupOf.put(name, group);
    }

    /** Group name → currently deferred (unloaded, registered) tool names, in registration order. */
    public Map<String, List<String>> unloadedGroups() {
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String name : tools.keySet()) {
            String group = deferredGroupOf.get(name);
            if (group != null && !loadedGroups.contains(group)) result.computeIfAbsent(group, key -> new ArrayList<>()).add(name);
        }
        return result;
    }

    public boolean loadGroup(String group) {
        return deferredGroupOf.containsValue(group) && loadedGroups.add(group);
    }

    /** Tools sent to the model: visible to the user, excluding deferred groups not yet loaded. */
    public List<ToolDefinition> listForModel(boolean isAdmin) {
        List<ToolDefinition> result = new ArrayList<>();
        for (ToolDefinition t : listForUser(isAdmin)) {
            String group = deferredGroupOf.get(t.name);
            if (group == null || loadedGroups.contains(group)) result.add(t);
        }
        return result;
    }

    /** Notes every Office file extension mentioned in {@code text}. Returns true when a new format was added. */
    public boolean noteOfficeFormats(String text) {
        if (text == null || text.isEmpty()) return false;
        boolean added = false;
        java.util.regex.Matcher matcher = OFFICE_FILE.matcher(text);
        while (matcher.find()) added |= officeFormats.add(matcher.group(1).toLowerCase(java.util.Locale.ROOT));
        return added;
    }

    public java.util.Set<String> officeFormats() {
        return java.util.Collections.unmodifiableSet(officeFormats);
    }

    /** 按名查找（不区分调用者，返回定义本身） */
    public ToolDefinition find(String name) {
        return tools.get(name);
    }

    /** 全部工具（稳定顺序） */
    public List<ToolDefinition> list() {
        return new ArrayList<>(tools.values());
    }

    /** 全部工具名 */
    public List<String> names() {
        return new ArrayList<>(tools.keySet());
    }

    /**
     * 按可见性过滤后的工具列表。
     *
     * @param isAdmin 是否为管理员（决定 adminOnly 工具是否可见）
     */
    public List<ToolDefinition> listForUser(boolean isAdmin) {
        return listForUser(isAdmin, false);
    }

    /**
     * 按角色过滤后的工具列表（T3.5 可见性白名单）。
     *
     * @param isAdmin   是否为管理员（adminOnly 工具过滤）
     * @param readOnly  是否只读角色（true 时隐藏全部写工具）
     */
    public List<ToolDefinition> listForUser(boolean isAdmin, boolean readOnly) {
        List<ToolDefinition> result = new ArrayList<>();
        for (ToolDefinition t : tools.values()) {
            if (t.adminOnly && !isAdmin) {
                continue;
            }
            if (readOnly && t.isWrite) {
                continue;
            }
            result.add(t);
        }
        return result;
    }

    /** 设置写操作确认门（null → 重置为放行） */
    public void setConfirmGate(WriteConfirmGate gate) {
        this.confirmGate = gate != null ? gate : WriteConfirmGate.NOOP;
    }

    /** 当前确认门（测试/诊断用） */
    public WriteConfirmGate getConfirmGate() {
        return confirmGate;
    }

    /** 设置执行监听器（null → 重置为 no-op） */
    public void setExecutionListener(ToolExecutionListener listener) {
        this.executionListener = listener != null ? listener : (tool, args, result, durationMs) -> {};
    }

    /**
     * 设置权限策略上下文（P1）。
     *
     * <p>null → **退化为改造前行为**（所有 needsConfirm 工具直接走确认门），
     * 这样既有测试/非 SSE 路径无需任何改动即可保持原状。</p>
     */
    public void setPermissionContext(com.DocSystem.agent.permission.PermissionContext ctx) {
        this.permissionContext = ctx;
    }

    /** 当前权限上下文（测试/诊断用） */
    public com.DocSystem.agent.permission.PermissionContext getPermissionContext() {
        return permissionContext;
    }

    /**
     * 设置**实时**权限上下文供应器（D1）：每次工具调用都从它取最新上下文，
     * 让运行中的模式/规则变更立即生效；传 null → 退回 {@link #setPermissionContext} 的快照路径。
     */
    public void setPermissionContextSupplier(
            java.util.function.Supplier<com.DocSystem.agent.permission.PermissionContext> supplier) {
        this.permissionContextSupplier = supplier;
    }

    /**
     * 取本次判定用的权限上下文：优先实时供应器（D1）；供应器缺失 → 快照；
     * 供应器返回 null 或抛异常 → {@link #CONSERVATIVE_CONTEXT}（更严，不放行）。
     */
    private com.DocSystem.agent.permission.PermissionContext resolvePermissionContext() {
        java.util.function.Supplier<com.DocSystem.agent.permission.PermissionContext> supplier =
                this.permissionContextSupplier;
        if (supplier == null) {
            return this.permissionContext;
        }
        try {
            com.DocSystem.agent.permission.PermissionContext fresh = supplier.get();
            return fresh != null ? fresh : CONSERVATIVE_CONTEXT;
        } catch (Exception e) {
            log.warn("permission context refresh failed — falling back to conservative context (manual, no rules): {}", AuditLogSanitizer.failure(e));
            return CONSERVATIVE_CONTEXT;
        }
    }

    /** 当前执行监听器（测试/诊断用） */
    public ToolExecutionListener getExecutionListener() {
        return executionListener;
    }

    /**
     * 执行工具（核心入口）。
     *
     * @param name  工具名
     * @param args  JSON 参数（可为 null → 空对象）
     * @param isAdmin 当前用户是否管理员（adminOnly 校验）
     * @return 执行结果；未知工具/参数错误/执行异常均返回 {@link ToolResult#error}
     */
    public ToolResult execute(String name, JSONObject args, boolean isAdmin) {
        RunCancellation.checkCurrent();
        RunCancellation cancellationAtEntry = RunCancellation.current();
        if (cancellationAtEntry != null) cancellationAtEntry.checkSteer();
        ToolDefinition def = tools.get(name);
        if (def == null) {
            return ToolResult.error("Unknown tool: " + name + " (available: " + names() + ")");
        }
        if (def.adminOnly && !isAdmin) {
            return ToolResult.error("Tool '" + name + "' requires admin privileges");
        }
        // A deferred tool called by name is loaded with its group, so its schema accompanies later turns.
        String deferredGroup = deferredGroupOf.get(name);
        if (deferredGroup != null) loadedGroups.add(deferredGroup);

        JSONObject resolvedArgs = args != null ? args : new JSONObject();
        OfficeToolFactory.normalizeEditArguments(name, resolvedArgs);

        // 参数 Schema 校验（仅做基础类型检查，缺失必填项报错）
        String validationError = validateParams(def, resolvedArgs);
        if (validationError != null) {
            return ToolResult.error("Invalid arguments for tool '" + name + "': " + validationError);
        }
        if ("office_edit".equals(name)) {
            OfficeFormat format = OfficeFormat.ofFile(resolvedArgs.getString("name"));
            if (format.readable && !format.writable) return OfficeToolFactory.readOnlyFormat();
        }
        boolean outsideSelection = false;
        if (def.isWrite) {
            com.alibaba.fastjson.JSONArray officeScope =
                    com.DocSystem.agent.run.AgentRunService.officeSelections();
            outsideSelection = com.DocSystem.agent.office.OfficeTaskScope.outsideSelection(
                    officeScope, name, resolvedArgs);
            if (outsideSelection) {
                resolvedArgs.put(com.DocSystem.agent.office.OfficeTaskScope.OUTSIDE_SELECTION_CONFIRMATION, true);
            }
            ToolResult receipt = com.DocSystem.agent.run.AgentRunService.previousWrite(name, resolvedArgs);
            if (receipt != null) return receipt;
            if (writeDependencyCheck != null) {
                ToolResult decisionBlock = writeDependencyCheck.blockedResult(name, resolvedArgs);
                if (decisionBlock != null) return decisionBlock;
            }
        }

        // 写操作权限判定（P1）：needsConfirm 工具先问策略 → DENY / ASK / ALLOW
        // D1：上下文可**每次调用**重新取（运行时改档/记住授权当场生效）；无供应器时用快照
        if (def.needsConfirm || outsideSelection) {
            com.DocSystem.agent.permission.PermissionContext ctx = resolvePermissionContext();
            com.DocSystem.agent.permission.PermissionDecision decision;
            if (ctx == null) {
                // 未接入权限模式（旧路径/测试）→ 保持改造前行为：直接走确认门
                decision = com.DocSystem.agent.permission.PermissionDecision.ask("legacy(no-policy)");
            } else if (outsideSelection && (ctx.mode == com.DocSystem.agent.permission.PermissionMode.MANUAL
                    || ctx.mode == com.DocSystem.agent.permission.PermissionMode.AUTO)) {
                decision = com.DocSystem.agent.permission.PermissionDecision.ask("office-selection");
            } else {
                decision = ctx.decide(def, resolvedArgs);
                com.DocSystem.common.Log.info("[Permission] mode=" + ctx.mode.id
                        + " tool=" + name + " risk=" + ctx.riskOf(def, resolvedArgs).id
                        + " decision=" + decision.verdict + " reason=" + decision.reason);
            }
            // P2：记录本次批准来源（供 SSE 的 tool_result 标注“手动/规则(目录)/自动档”），
            // 同线程使用（工具在同请求线程执行）
            com.DocSystem.agent.permission.PermissionTrace.set(
                    ctx == null ? "manual" : decision.verdict + ":" + decision.reason);
            if (decision.isDeny()) {
                log.info("Tool '{}' denied by permission policy ({})", name, decision.reason);
                return ToolResult.error(PLAN_MODE_DENY_MESSAGE);
            }
            if (decision.isAsk()) {
                String detail = null;
                if (def.confirmDetail != null) {
                    // 预览只是辅助信息：生成失败不影响确认本身
                    try {
                        detail = def.confirmDetail.render(resolvedArgs);
                    } catch (Exception e) {
                        if (RunCancellation.current() != null) RunCancellation.current().checkSteer();
                        log.warn("Tool '{}' confirm preview failed: {}", name, AuditLogSanitizer.failure(e));
                    }
                }
                try {
                    if (!confirmGate.confirm(def.name, resolvedArgs, detail)) {
                        RunCancellation.checkCurrent();
                        if (RunCancellation.current() != null) RunCancellation.current().checkSteer();
                        log.warn("Tool '{}' rejected by user confirm gate", name);
                        return outsideSelection
                                ? ToolResult.rejectedByUser("用户拒绝了超出选区的修改，未执行。不要重试，也不要换个方式绕过。")
                                : ToolResult.rejectedByUser();
                    }
                } catch (RunCancellation.SteeredException steered) {
                    throw steered;
                } catch (ConfirmGateBusyException busy) {
                    // D10：待确认已达全局上限 → 明确告知用户先处理已有待确认（不排队、不自动放行）
                    log.warn("Tool '{}' not started (confirm gate busy): {}", name, AuditLogSanitizer.failure(busy));
                    return ToolResult.error(busy.getMessage());
                } catch (Exception e) {
                    RunCancellation.checkCurrent();
                    if (RunCancellation.current() != null) RunCancellation.current().checkSteer();
                    log.error("Tool '{}' confirm gate threw exception: {}", name, AuditLogSanitizer.failure(e));
                    return ToolResult.error("确认流程异常: " + e.getMessage());
                }
            }
            // ALLOW：跳过确认门（审计仍在下方 executionListener 里落库，附批准来源）
        }

        RunCancellation cancellationBeforeExecution = RunCancellation.current();
        if (cancellationBeforeExecution != null) cancellationBeforeExecution.checkSteer();
        try {
            resolvedArgs.remove(com.DocSystem.agent.office.OfficeTaskScope.OUTSIDE_SELECTION_CONFIRMATION);
            RunCancellation.checkCurrent();
            com.DocSystem.agent.run.AgentRunService.toolStarted();
            long start = System.currentTimeMillis();
            ToolResult result = def.executor.execute(resolvedArgs);
            RunCancellation.checkCurrent();
            if (def.isWrite) com.DocSystem.agent.run.AgentRunService.rememberWrite(name, resolvedArgs, result);
            RunCancellation cancellation = RunCancellation.current();
            if (def.isWrite && cancellation != null && cancellation.hasUnconfirmedWrite() && !result.success) {
                if (result.verification == null) {
                    result = ToolResult.error("写请求已发出，但未取得完整回执。操作可能已生效；请先只读核对，不要重试写入。", result.data);
                    com.alibaba.fastjson.JSONObject verification = new com.alibaba.fastjson.JSONObject();
                    verification.put("status", "UNVERIFIED");
                    verification.put("reason", "WRITE_RECEIPT_UNKNOWN");
                    result.verification = verification;
                }
                com.DocSystem.agent.run.AgentRunService.rememberUncertainWrite(name, resolvedArgs);
            }
            long cost = System.currentTimeMillis() - start;
            if (!result.success) {
                log.warn("Tool '{}' failed in {}ms: {}", name, cost, AuditLogSanitizer.summary(result.error));
            } else {
                log.info("Tool '{}' executed in {}ms (write={}, confirm={})",
                        name, cost, def.isWrite, def.needsConfirm);
            }
            try {
                executionListener.onExecuted(def, resolvedArgs, result, cost);
            } catch (Exception le) {
                log.warn("Tool execution listener failed for '{}': {}", name, AuditLogSanitizer.failure(le));
            }
            return result;
        } catch (RunCancellation.SteeredException steered) {
            throw steered;
        } catch (Exception e) {
            RunCancellation.checkCurrent();
            log.error("Tool '{}' threw exception: {}", name, AuditLogSanitizer.failure(e));
            ToolResult err = ToolResult.error("Tool '" + name + "' failed: " + e.getMessage());
            try {
                executionListener.onExecuted(def, resolvedArgs, err, -1L);
            } catch (Exception le) {
                log.warn("Tool execution listener failed for '{}': {}", name, AuditLogSanitizer.failure(le));
            }
            return err;
        }
    }

    /** 便捷重载：非管理员 */
    public ToolResult execute(String name, JSONObject args) {
        return execute(name, args, false);
    }

    /**
     * 校验参数是否符合 ToolDefinition.parameters（JSON Schema 子集）。
     * 当前只校验 required 必填项是否缺失，类型不严格校验（交由 executor/底层 API）。
     */
    private String validateParams(ToolDefinition def, JSONObject args) {
        JSONObject schema = def.parameters;
        if (schema == null) {
            return null;
        }
        Object requiredObj = schema.get("required");
        Iterable<?> required = null;
        if (requiredObj instanceof Iterable) {
            // JSONArray/String[]/List 都实现 Iterable —— 不再只认 List，避免调用方
            // 塞了 String[] 就静默丢掉全部必填校验（2026-09-20 体检发现）
            required = (Iterable<?>) requiredObj;
        } else if (requiredObj instanceof Object[]) {
            required = java.util.Arrays.asList((Object[]) requiredObj);
        }
        if (required != null) {
            for (Object o : required) {
                String field = String.valueOf(o);
                if (!args.containsKey(field) || args.get(field) == null) {
                    return "missing required parameter '" + field + "'"
                            + "（参数确实为空时请显式传空串 \"\"；若不需要该参数请换用其他工具）";
                }
            }
        }
        return null;
    }

    /** 清空（测试用） */
    public synchronized void clear() {
        tools.clear();
    }

    /** 工具总数 */
    public int size() {
        return tools.size();
    }

    /**
     * 构造一个只有只读工具的 registry 副本的便捷方法（供测试/独立场景）。
     * @deprecated 测试直接 new ToolRegistry() 更简单
     */
    @Deprecated
    public ToolRegistry readOnlyCopy() {
        ToolRegistry copy = new ToolRegistry();
        for (ToolDefinition t : tools.values()) {
            if (!t.isWrite) {
                copy.register(t);
            }
        }
        return copy;
    }

    /** 测试辅助：构造参数 JSON */
    public static JSONObject args(String json) {
        return JSON.parseObject(json);
    }
}
