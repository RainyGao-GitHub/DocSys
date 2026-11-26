package com.DocSystem.agent.config;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.nio.file.Files;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import com.alibaba.fastjson.JSONObject;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.DocSystem.common.BaseFunction;
import com.DocSystem.common.FileUtil;
import com.DocSystem.common.Path;
import com.DocSystem.agent.skill.SkillManager;
import com.DocSystem.agent.skill.EnhancedSkillManager;

/**
 * Agent 初始化协调器 —— 合并部署后的统一入口。
 *
 * <p>DocSysAgent 原先各组件用 {@code @PostConstruct} 在 Spring 容器启动阶段
 * 各自抢跑初始化（建表、LLM 同步、环境探测、任务恢复）。合并进 DocSys 后，
 * 这与 DocSys 的初始化模型冲突：DocSys 采用延迟 + force 分级的 {@code docSysInit}
 * —— 系统启动时若数据库不存在只写标记、不创建，真正的建库发生在用户经安装页
 * 触发的 {@code docSysInit(true)}。Agent 若在容器 refresh 阶段就抢着建自己的表 /
 * 同步配置，会在数据库尚不存在或类型不匹配（如 SQLite）时报错并阻塞启动。
 *
 * <p>因此所有 Agent 侧的重初始化都改由 DocSys 的 {@code docSysInit} 成功路径
 * 统一、同步地调用本类的 {@link #initAfterDocSysReady()}，与 DocSys 同节奏：
 * 只有在 DocSys 确认数据库就绪（force=true 建库成功，或库已存在正常启动）后才执行。
 *
 * <p>本类只协调两件事，均幂等：
 * <ol>
 *   <li>{@link DatabaseInitializer#init()} —— CREATE TABLE IF NOT EXISTS 建 agent_* 表</li>
 *   <li>{@link LlmConfigSyncService#syncLlmConfigFromDocSys()} —— 从 DocSys 内存配置同步 LLM</li>
 * </ol>
 * Task execution is request-scoped; startup does not replay interrupted tasks.
 */
@Component
public class AgentInitService {

    private static final Logger log = LoggerFactory.getLogger(AgentInitService.class);

    /** 保证只初始化一次（docSysInit 在某些路径下可能被多次调用）。 */
    private volatile boolean initialized = false;
    private volatile JSONObject status = initialStatus();

    @Autowired(required = false)
    private DatabaseInitializer databaseInitializer;

    @Autowired(required = false)
    private LlmConfigSyncService llmConfigSyncService;

    /** AI接入设置：系统级模型列表（agent_config.llm_models 为权威源，启动时覆盖 docSys.ini 的引导值） */
    @Autowired(required = false)
    private AgentLlmConfigStore agentLlmConfigStore;

    private static JSONObject initialStatus() {
        JSONObject value = new JSONObject(true);
        value.put("ready", false);
        value.put("readyScope", "DATABASE_SKILLS_CONFIG");
        value.put("modelReadiness", "SEPARATE_CHECK_REQUIRED");
        value.put("state", "NOT_STARTED");
        value.put("reason", "INITIALIZATION_NOT_STARTED");
        return value;
    }

    /** Initialization readiness only; model connectivity has its own health check. */
    public boolean isReady() {
        return status.getBooleanValue("ready");
    }

    /** A detached snapshot containing fixed stage codes, never configuration or exception text. */
    public JSONObject getStatus() {
        return new JSONObject(new LinkedHashMap<String, Object>(status));
    }

    /**
     * 在 DocSys 确认数据库就绪后触发 Agent 初始化。
     * 由 {@code BaseController.docSysInit(...)} 的成功路径调用。
     * 全程 try/catch 兜底：Agent 初始化失败不得影响 DocSys 主流程启动。
     */
    public synchronized void initAfterDocSysReady() {
        if (initialized) {
            log.debug("AgentInitService 已初始化，跳过重复调用");
            return;
        }
        log.info("=== DocSysAgent 初始化开始（由 docSysInit 触发）===");
        JSONObject attempt = new JSONObject(true);
        attempt.put("ready", false);
        attempt.put("readyScope", "DATABASE_SKILLS_CONFIG");
        attempt.put("modelReadiness", "SEPARATE_CHECK_REQUIRED");
        attempt.put("state", "INITIALIZING");
        status = attempt;
        String stage = "DATABASE";
        try {
            if (databaseInitializer == null) throw new IllegalStateException("Missing database initializer");
            databaseInitializer.init();
            attempt = new JSONObject(new LinkedHashMap<String, Object>(attempt));
            attempt.put("database", "READY");
            status = attempt;

            stage = "SKILLS";
            purgeRetiredSkills();
            copyDefaultSkillsIfAbsent();
            attempt = new JSONObject(new LinkedHashMap<String, Object>(attempt));
            attempt.put("skills", "READY");
            status = attempt;

            stage = "CONFIG";
            if (agentLlmConfigStore == null) throw new IllegalStateException("Missing model config store");
            boolean applied = agentLlmConfigStore.applyToRuntime();
            attempt = new JSONObject(new LinkedHashMap<String, Object>(attempt));
            // false means no stored override, not a failed write, under the existing store contract.
            attempt.put("config", applied ? "APPLIED" : "UNCHANGED");
            status = attempt;

            stage = "LLM_SYNC";
            if (llmConfigSyncService == null) throw new IllegalStateException("Missing model sync service");
            llmConfigSyncService.syncLlmConfigFromDocSys();
            attempt = new JSONObject(new LinkedHashMap<String, Object>(attempt));
            // The legacy void API does not report internal sync failure or model availability.
            attempt.put("llmSync", "INVOKED");
            attempt.put("state", "READY");
            attempt.put("ready", true);
            status = attempt;
            initialized = true;
            log.info("Agent initialization completed");
        } catch (Exception failure) {
            initialized = false;
            attempt = new JSONObject(new LinkedHashMap<String, Object>(attempt));
            attempt.put("state", "FAILED");
            attempt.put("ready", false);
            attempt.put("reason", stage + "_INITIALIZATION_FAILED");
            status = attempt;
            log.warn("Agent initialization failed at {}; DocSys remains available and initialization may be retried", stage);
        }
    }

    /**
     * 已下线技能 id 黑名单（维护约定：下线一个技能时，把 id 加到这里）。
     *
     * <p>为什么需要：{@link #copyDefaultSkillsIfAbsent()} 是<b>单向</b>拷贝（目标已存在则跳过，
     * 以保护进化产物），所以从源码 {@code WEB-INF/skills} 删掉技能后，<b>老部署</b>的运行期
     * store 里那份旧技能会永久留着，升级后用户仍能在技能列表/帮助里看到已下线的能力。
     * 启动时按本名单清掉 store 同名目录即可一次性覆盖。
     *
     * <p>只按 id 精确匹配目录名，不动其它目录（进化/用户自建技能不受影响）。
     */
    static final String[] RETIRED_SKILL_IDS = {
            // P1（2026-09-19）
            "darwin-eval", "backup_repo", "test-skill",
            // P2：下载/上传/对话（改由工具承担）
            "download_doc", "upload_doc", "ai_chat",
            // P3a：登录态（技能通道无身份，已删除）
            "user_login", "user_logout", "status",
            // P3b-读：只读 DocSys 能力（改由工具承担）
            "list_repos", "repos_info", "list_docs", "get_doc", "doc_history",
            "list_models", "search_doc", "search_in_repo", "rag_chat", "whoami", "system_config",
            // P3b-写：写 DocSys 能力（改由工具承担）
            "add_doc", "create_repos", "delete_repos", "delete_doc", "rename_doc", "move_doc",
            "copy_doc", "backup_repos", "lock_doc", "unlock_doc", "share_doc"
    };

    /**
     * 清理运行期技能目录里已下线的技能（黑名单精确匹配目录名，递归删除）。
     *
     * <p>幂等：目录不存在则跳过；失败只记日志，不影响启动。
     */
    private void purgeRetiredSkills() {
        String dstSkillsDir = Path.getAgentSkillStorePath(BaseFunction.OSType);
        if (dstSkillsDir == null || dstSkillsDir.trim().isEmpty()) {
            throw new IllegalStateException("Skill destination is unavailable");
        }
        File dstRoot = new File(dstSkillsDir);
        if (!dstRoot.exists() || !dstRoot.isDirectory()) {
            return; // store 还没建立，无需清理
        }
        int purged = 0;
        for (String id : RETIRED_SKILL_IDS) {
            File retired = new File(dstRoot, id);
            if (!retired.exists()) {
                continue;
            }
            boolean ok = retired.isDirectory()
                    ? FileUtil.delDir(retired.getAbsolutePath())
                    : retired.delete();
            if (ok) {
                purged++;
                log.info("已下线技能清理: {}{}", dstSkillsDir, id);
            } else {
                throw new IllegalStateException("Retired skill cleanup failed");
            }
        }
        if (purged > 0) {
            log.info("已下线技能清理完成: 共删除 {} 个", purged);
        }
    }

    /**
     * 把打包在 WEB-INF/skills 下的默认技能拷贝到配置的技能目录。
     *
     * <p>逐技能子目录判断：目标下同名技能<b>不存在</b>才拷贝，<b>已存在则跳过绝不覆盖</b>
     * ——因为已存在的技能可能已被自主进化(SkillCrystallizer)优化过，不能被默认版还原。
     *
     * <p>注意：不能对整个 skills 根目录用一次 {@code FileUtil.copyDir(src,dst,false)}——
     * 当目标根已存在且 cover=false 时该方法会整体 return false 什么都不拷。必须逐技能拷。
     *
     * <p>拷贝完成后 reload 两个技能单例(SkillManager/EnhancedSkillManager)——它们在
     * Spring 容器构造期就已加载技能(早于本方法)，需重新加载才能读到刚拷入的默认技能。
     */
    protected void copyDefaultSkillsIfAbsent() throws IOException {
        int OSType = BaseFunction.OSType;
        String srcSkillsDir = Path.getWebPath(OSType) + "WEB-INF/skills/";
        String dstSkillsDir = Path.getAgentSkillStorePath(OSType);

        File srcDir = new File(srcSkillsDir);
        if (!srcDir.exists() || !srcDir.isDirectory()) {
            throw new IOException("Default skill source is unavailable");
        }
        if (dstSkillsDir == null || dstSkillsDir.trim().isEmpty()) throw new IOException("Skill destination is unavailable");
        Files.createDirectories(new File(dstSkillsDir).toPath());
        log.info("默认技能拷贝: src={}, dst={}", srcSkillsDir, dstSkillsDir);

        File[] skillDirs = srcDir.listFiles();
        if (skillDirs == null) throw new IOException("Default skill source cannot be listed");
        int copied = 0, skipped = 0;
        if (skillDirs != null) {
            for (File skill : skillDirs) {
                if (!skill.isDirectory()) {
                    continue; //只处理技能子目录
                }
                String skillId = skill.getName();
                File dstSkill = new File(dstSkillsDir + skillId);
                if (dstSkill.exists()) {
                    if (!dstSkill.isDirectory()) throw new IOException("Existing skill target is not a directory");
                    skipped++;
                    log.debug("技能已存在，跳过(保护进化产物): {}", skillId);
                    continue;
                }
                // Publish only a fully copied skill so a failed attempt cannot be skipped on retry.
                java.nio.file.Path staged = Files.createTempDirectory(new File(dstSkillsDir).toPath(), ".init-");
                try {
                    final java.nio.file.Path source = skill.toPath();
                    Files.walkFileTree(source, new SimpleFileVisitor<java.nio.file.Path>() {
                        @Override public FileVisitResult preVisitDirectory(java.nio.file.Path dir, BasicFileAttributes attrs) throws IOException {
                            Files.createDirectories(staged.resolve(source.relativize(dir)));
                            return FileVisitResult.CONTINUE;
                        }
                        @Override public FileVisitResult visitFile(java.nio.file.Path file, BasicFileAttributes attrs) throws IOException {
                            Files.copy(file, staged.resolve(source.relativize(file)), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
                            return FileVisitResult.CONTINUE;
                        }
                    });
                    Files.move(staged, dstSkill.toPath());
                    copied++;
                } finally {
                    if (Files.exists(staged)) {
                        Files.walkFileTree(staged, new SimpleFileVisitor<java.nio.file.Path>() {
                            @Override public FileVisitResult visitFile(java.nio.file.Path file, BasicFileAttributes attrs) throws IOException {
                                Files.delete(file);
                                return FileVisitResult.CONTINUE;
                            }
                            @Override public FileVisitResult postVisitDirectory(java.nio.file.Path dir, IOException failure) throws IOException {
                                if (failure != null) throw failure;
                                Files.delete(dir);
                                return FileVisitResult.CONTINUE;
                            }
                        });
                    }
                }
            }
        }
        log.info("默认技能拷贝完成: 新增={}, 跳过(已存在)={}", copied, skipped);

        // 拷贝后把两个技能单例指向配置目录并 reload——它们在容器构造期用 user.dir 加载过一次(早于本方法)，
        // 需重新指向配置目录才能读到刚拷入的默认技能，脱离 user.dir 隐式依赖。
        SkillManager.getInstance().setSkillsDirectory(dstSkillsDir);
        EnhancedSkillManager.getInstance().setSkillsDirectory(dstSkillsDir);
        log.info("技能单例已指向配置目录并 reload: {}", dstSkillsDir);
    }

    /**
     * 强制重建 Agent 数据库表(CREATE TABLE IF NOT EXISTS，幂等)。
     * 供 DocSys 管理后台 resetDatabase 在删表后调用 —— 重置会 DROP 掉 Agent 表,
     * 需立即按当前 schema 重建,避免用户重置后不重启就使用 Agent 时表不存在报错。
     * 不受 initAfterDocSysReady 的一次性标志约束。
     */
    public synchronized void rebuildTables() {
        boolean wasReady = initialized;
        initialized = false;
        JSONObject rebuilding = new JSONObject(new LinkedHashMap<String, Object>(status));
        rebuilding.put("ready", false);
        rebuilding.put("state", "INITIALIZING");
        rebuilding.put("database", "INITIALIZING");
        rebuilding.remove("reason");
        status = rebuilding;
        if (databaseInitializer == null) {
            rebuilding = new JSONObject(new LinkedHashMap<String, Object>(rebuilding));
            rebuilding.put("state", "FAILED");
            rebuilding.put("database", "FAILED");
            rebuilding.put("reason", "DATABASE_INITIALIZATION_FAILED");
            status = rebuilding;
            return;
        }
        try {
            log.info("=== DocSysAgent 重建数据库表（由 resetDatabase 触发）===");
            databaseInitializer.init();
            rebuilding = new JSONObject(new LinkedHashMap<String, Object>(rebuilding));
            rebuilding.put("database", "READY");
            rebuilding.put("ready", wasReady);
            rebuilding.put("state", wasReady ? "READY" : "NOT_STARTED");
            if (wasReady) rebuilding.remove("reason");
            else rebuilding.put("reason", "FULL_INITIALIZATION_REQUIRED");
            status = rebuilding;
            initialized = wasReady;
        } catch (Exception e) {
            rebuilding = new JSONObject(new LinkedHashMap<String, Object>(rebuilding));
            rebuilding.put("state", "FAILED");
            rebuilding.put("database", "FAILED");
            rebuilding.put("reason", "DATABASE_INITIALIZATION_FAILED");
            status = rebuilding;
            log.warn("Agent database rebuild failed; DocSys remains available and initialization may be retried");
        }
    }
}
