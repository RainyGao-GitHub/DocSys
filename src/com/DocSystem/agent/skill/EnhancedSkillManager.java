package com.DocSystem.agent.skill;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.*;

/**
 * EnhancedSkillManager - Skills aligned with agentskills.io standard
 * 
 * SKILL.md Format:
 * ---
 * name: skill-id
 * description: What this skill does
 * category: repository|document|search|ai|system|user
 * permissions:
 *   - read:repository
 *   - write:document
 * version: 1.0.0
 * author: DocSys Team
 * ---
 * 
 * # Skill Name
 * 
 * Detailed description of what this skill does.
 * 
 * ## Triggers
 * - User queries that should trigger this skill
 * 
 * ## Commands
 * CLI command templates
 * 
 * ## Parameters
 * Required and optional parameters
 * 
 * ## Examples
 * Usage examples
 * 
 * ## Execution Flow
 * How this skill executes
 */
@Deprecated
public class EnhancedSkillManager {
    
    private static final Logger log = LoggerFactory.getLogger(EnhancedSkillManager.class);
    private static EnhancedSkillManager instance;
    
    private final Map<String, EnhancedSkill> skills;
    private final Map<String, String> instructions = new ConcurrentHashMap<>();
    private static final Set<String> BUILT_IN_IDS = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList("banner", "playwright", "web_search", "browser_use", "docx", "pptx", "xlsx")));
    // 技能目录：默认按 user.dir 回退；DocSys 就绪后由 AgentInitService 调用
    // setSkillsDirectory() 指向配置目录再 reload。userSkillsDirectory 为进化产物目录(<配置>/data/skills)。
    private Path skillsDirectory;
    private Path userSkillsDirectory;

    private EnhancedSkillManager() {
        this(Paths.get(System.getProperty("user.dir", "."), "skills"),
                Paths.get(System.getProperty("user.dir", "."), "data", "skills"));
    }

    EnhancedSkillManager(Path skillsDirectory, Path userSkillsDirectory) {
        this.skills = new ConcurrentHashMap<>();
        this.skillsDirectory = skillsDirectory;
        this.userSkillsDirectory = userSkillsDirectory;

        // Create directories
        try {
            Files.createDirectories(skillsDirectory);
            Files.createDirectories(userSkillsDirectory);
        } catch (IOException e) {
            log.error("Failed to create skills directories", e);
        }

        // Load skills
        loadBuiltInSkills();
        loadSkillsFromDirectory(skillsDirectory);
        loadSkillsFromDirectory(userSkillsDirectory);
    }

    /**
     * 设置技能目录并重新加载。由 AgentInitService 在 DocSys 就绪后调用。
     * skillsDirectory 指向配置的技能目录；userSkillsDirectory 为其下 data/skills(进化产物)。
     */
    public synchronized void setSkillsDirectory(String dir) {
        this.skillsDirectory = Paths.get(dir);
        this.userSkillsDirectory = Paths.get(dir, "data", "skills");
        try {
            Files.createDirectories(skillsDirectory);
            Files.createDirectories(userSkillsDirectory);
        } catch (IOException e) {
            log.error("Failed to create skills directories", e);
        }
        reloadSkills();
    }
    
    public static synchronized EnhancedSkillManager getInstance() {
        if (instance == null) {
            instance = new EnhancedSkillManager();
        }
        return instance;
    }
    
    /**
     * Load built-in skills
     */
    private void loadBuiltInSkills() {
        String[][] definitions = {
                {"banner", "DocSys Banner", "Display the DocSys welcome banner.", "safe", "name"}
        };
        for (String[] definition : definitions) {
            EnhancedSkill skill = new EnhancedSkill();
            skill.setId(definition[0]);
            skill.setName(definition[1]);
            skill.setDescription(definition[2]);
            skill.setRisk(definition[3]);
            skill.setCategory("banner".equals(definition[0]) ? "system" : "web");
            for (int i = 4; i < definition.length; i++) skill.addParameter(definition[i], definition[i], false);
            skills.put(skill.getId(), skill);
        }
        for (String id : Arrays.asList("docx", "pptx", "xlsx")) {
            try (InputStream input = EnhancedSkillManager.class.getResourceAsStream(id + "/SKILL.md")) {
                if (input == null) throw new IOException("Missing bundled Office instructions: " + id);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
                String content = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                EnhancedSkill guide = SkillParser.parse(content, id);
                if (guide == null) throw new IOException("Invalid bundled Office instructions: " + id);
                skills.put(id, guide);
                instructions.put(id, content);
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot load bundled Office instructions: " + id, failure);
            }
        }
        log.info("Loaded {} built-in enhanced skills", skills.size());
    }

    public static String canonicalId(String skillId) {
        if ("web_automation".equals(skillId)) return "playwright";
        if ("web-search".equals(skillId)) return "web_search";
        if ("ai-browse".equals(skillId)) return "browser_use";
        return skillId;
    }

    public boolean isBuiltIn(String skillId) {
        return BUILT_IN_IDS.contains(canonicalId(skillId));
    }
    
    /**
     * Load skills from directory
     */
    private void loadSkillsFromDirectory(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        
        try (java.util.stream.Stream<Path> directories = Files.walk(dir)) {
            directories
                .filter(Files::isDirectory)
                .forEach(skillDir -> {
                    Path skillMd = skillDir.resolve("SKILL.md");
                    if (!Files.isRegularFile(skillMd)) skillMd = skillDir.resolve("skill.md");
                    if (Files.exists(skillMd)) {
                        try {
                            String content = new String(Files.readAllBytes(skillMd), StandardCharsets.UTF_8);
                            EnhancedSkill skill = SkillParser.parse(content, skillDir.getFileName().toString());
                            if (skill != null && !isBuiltIn(skill.getId())) {
                                boolean parameters = false;
                                for (String line : content.split("\r?\n")) {
                                    String trimmed = line.trim();
                                    if (trimmed.startsWith("## ")) parameters = "## Parameters".equalsIgnoreCase(trimmed);
                                    if (!parameters || !trimmed.startsWith("|")) continue;
                                    String[] cells = trimmed.split("\\|", -1);
                                    if (cells.length < 6) continue;
                                    String name = cells[1].trim().replace("`", "");
                                    String type = cells[2].trim().toLowerCase(Locale.ROOT);
                                    if (!name.matches("[A-Za-z][A-Za-z0-9_]*")
                                            || !Arrays.asList("string", "number", "integer", "boolean", "object", "array", "file").contains(type)) continue;
                                    SkillParameter parameter = new SkillParameter(name, cells[4].trim(),
                                            "yes".equalsIgnoreCase(cells[3].trim()) || "true".equalsIgnoreCase(cells[3].trim()));
                                    parameter.setType(type);
                                    skill.getParameters().put(name, parameter);
                                }
                            }
                            registerSkill(skill);
                            if (skill != null && !isBuiltIn(skill.getId())) instructions.put(skill.getId(), content);
                            log.info("Loaded skill from {}", skillMd);
                        } catch (Exception e) {
                            log.error("Failed to load skill from {}", skillMd, e);
                        }
                    }
                });
        } catch (IOException e) {
            log.error("Failed to walk skills directory", e);
        }
    }
    
    /**
     * Register a skill
     */
    public void registerSkill(EnhancedSkill skill) {
        if (skill != null && skill.getId() != null) {
            // Uploaded files and legacy generated skills cannot replace a built-in or alias.
            if (isBuiltIn(skill.getId())) return;
            skills.put(skill.getId(), skill);
            log.debug("Registered skill: {}", skill.getId());
        }
    }
    
    /**
     * Get skill by ID
     */
    public EnhancedSkill getSkill(String skillId) {
        return skillId == null ? null : skills.get(canonicalId(skillId));
    }

    /** Internal catalog source; callers must check user visibility before returning it. */
    public String getInstructions(String skillId) {
        EnhancedSkill skill = getSkill(skillId);
        if (skill == null) return null;
        String content = instructions.get(skill.getId());
        return content != null ? content : skill.getExecutionFlow();
    }
    
    /**
     * Find skills matching query
     */
    public List<EnhancedSkill> findSkills(String query) {
        query = query.toLowerCase();
        List<EnhancedSkill> matching = new ArrayList<>();
        
        for (EnhancedSkill skill : skills.values()) {
            if (skill.matches(query)) {
                matching.add(skill);
            }
        }
        
        return matching;
    }
    
    /**
     * Find best skill for query
     */
    public EnhancedSkill findBestSkill(String query) {
        List<EnhancedSkill> matches = findSkills(query);
        
        if (matches.isEmpty()) {
            return null;
        }
        
        // Return best match (highest score)
        return matches.stream()
            .max(Comparator.comparingDouble(s -> s.getMatchScore(query)))
            .orElse(null);
    }
    
    /**
     * Reload skills
     */
    public synchronized void reloadSkills() {
        log.info("Reloading skills...");
        skills.clear();
        instructions.clear();
        loadBuiltInSkills();
        loadSkillsFromDirectory(skillsDirectory);
        loadSkillsFromDirectory(userSkillsDirectory);
        log.info("Total skills loaded: {}", skills.size());
    }
    
    /**
     * Get all skills
     */
    public Collection<EnhancedSkill> getAllSkills() {
        return Collections.unmodifiableList(new ArrayList<>(skills.values()));
    }
    
}
