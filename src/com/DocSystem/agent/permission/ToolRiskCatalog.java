package com.DocSystem.agent.permission;

import com.DocSystem.agent.tool.ToolDefinition;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * 工具风险**显式登记表**（单一事实来源，P1）。
 *
 * <p>为什么集中在一张表：12 个写工具的 {@code isWrite(true).needsConfirm(true)} 声明完全一样，
 * 逐个改容易漏；集中登记 + 护栏强制"**每个 needsConfirm 工具都必须有登记项**"更安全
 * （新增写工具忘了登记 → 护栏直接红，而不是静默按 NORMAL 放行）。</p>
 *
 * <p>优先级：{@link ToolDefinition#riskClass}（工具自己显式声明）> 本表登记 > **fail-safe
 * {@link ToolRisk#ABSOLUTE}**（两边都没有 = 未知写工具，一律要求确认）。</p>
 *
 * <p>用户 2026-09-23 定稿的归类见计划 §3.2；{@code delete_repos} 为硬编码绝对保护（不可移除）。</p>
 */
public final class ToolRiskCatalog {

    /** 用户明确要求"永远例外"的工具（硬编码，不随配置移除） */
    public static final Set<String> ABSOLUTE_GUARDED = Collections.singleton("delete_repos");

    /** P3：管理员**追加**的绝对保护工具（不包含内置项；为空 → 无追加） */
    private static volatile Set<String> extraGuarded = Collections.emptySet();

    private static final Map<String, ToolRisk> TABLE = new HashMap<>();

    static {
        // 绝对保护：删仓库（风险过大，任何档位/规则都不能豁免）
        TABLE.put("delete_repos", ToolRisk.ABSOLUTE);

        // 破坏性：删除 / 仓库更新
        TABLE.put("delete_doc", ToolRisk.DESTRUCTIVE);
        TABLE.put("restore_doc_version", ToolRisk.DESTRUCTIVE);
        TABLE.put("update_repos", ToolRisk.DESTRUCTIVE);

        // 权限/共享变更
        TABLE.put("create_doc_share", ToolRisk.PERMISSION);

        // 常规写
        TABLE.put("create_repos", ToolRisk.NORMAL);
        TABLE.put("create_folder", ToolRisk.NORMAL);
        TABLE.put("write_file", ToolRisk.NORMAL);
        TABLE.put("write_office", ToolRisk.NORMAL);
        TABLE.put("office_edit", ToolRisk.NORMAL);
        TABLE.put("write_note", ToolRisk.NORMAL);
        TABLE.put("copy_doc", ToolRisk.NORMAL);
        TABLE.put("backup_repos", ToolRisk.NORMAL);
        // 移动 / 改名（2026-10-10 用户裁定 D8：由 DESTRUCTIVE 降为 NORMAL）——
        // 理由：整理目录时大量 move/rename 属"可逆且高频"，对齐 Claude Code `acceptEdits`
        // （其自动通过 `mv`/`cp`）；已知代价：自动档会静默移动/改名，且可能破坏外部引用
        // （分享链接 / 历史 / 他人书签），故**删除/权限变更/仓库更新仍是硬清单**。
        TABLE.put("move_doc", ToolRisk.NORMAL);
        TABLE.put("rename_doc", ToolRisk.NORMAL);

        // 技能调用：按被调技能的声明判定（见 SkillRiskRegistry）→ 这里给保守默认
        TABLE.put("run_skill", ToolRisk.ABSOLUTE);
    }

    private ToolRiskCatalog() {
    }

    /** 表里登记的风险类别；未登记 → null */
    public static ToolRisk registered(String toolName) {
        return toolName == null ? null : TABLE.get(toolName);
    }

    /** 登记的工具名集合（护栏用） */
    public static Set<String> registeredNames() {
        return Collections.unmodifiableSet(TABLE.keySet());
    }

    /**
     * 解析某工具的风险类别：工具显式声明 > 登记表 > **fail-safe ABSOLUTE**。
     *
     * <p>注意：{@code run_skill} 的真实风险由 {@link SkillRiskRegistry} 按 skillId 再细化，
     * 调用方（ToolRegistry）对 {@code run_skill} 走技能解析分支。</p>
     */
    public static ToolRisk resolve(ToolDefinition def) {
        if (def == null) {
            return ToolRisk.ABSOLUTE;
        }
        // P3：管理员追加的绝对保护优先（仅对确实需要确认的写工具生效）
        if (def.needsConfirm && isExtraGuarded(def.name)) {
            return ToolRisk.ABSOLUTE;
        }
        if (def.riskClass != null) {
            return def.riskClass;
        }
        ToolRisk r = registered(def.name);
        return r != null ? r : ToolRisk.ABSOLUTE;
    }

    /** P3：设置管理员追加的绝对保护工具（null/空 → 清空） */
    public static void setExtraGuarded(java.util.Collection<String> names) {
        if (names == null || names.isEmpty()) {
            extraGuarded = Collections.emptySet();
            return;
        }
        Set<String> s = new java.util.HashSet<>();
        for (String n : names) {
            if (n != null && !n.trim().isEmpty()) {
                s.add(n.trim());
            }
        }
        extraGuarded = Collections.unmodifiableSet(s);
    }

    /** 当前追加的绝对保护项 */
    public static Set<String> extraGuarded() {
        return extraGuarded;
    }

    /** 是否被追加为绝对保护（不含内置项） */
    public static boolean isExtraGuarded(String toolName) {
        return toolName != null && extraGuarded.contains(toolName);
    }

    /** 是否已登记（护栏：needsConfirm 工具必须已登记） */
    public static boolean isRegistered(String toolName) {
        return registered(toolName) != null;
    }
}
