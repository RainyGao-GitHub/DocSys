package com.DocSystem.agent.skill;

import com.DocSystem.agent.learning.entity.SkillMetadata;
import com.DocSystem.agent.learning.repository.SkillMetadataRepository;
import com.DocSystem.agent.permission.SkillRiskRegistry;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSONObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** New private installations only. Staging, validation and persistence never execute a skill. */
@Service
public class SkillInstallService {
    static final long MAX_UPLOAD_BYTES = 10 * 1024 * 1024;
    static final long MAX_EXPANDED_BYTES = 20 * 1024 * 1024;
    static final long MAX_MARKDOWN_BYTES = 1024 * 1024;
    static final int MAX_ENTRIES = 128;
    private static final Pattern CLI_HEADING = Pattern.compile("(?im)^\\s*#{1,6}\\s+[^\\r\\n]*CLI\\s+Command");
    private final SkillMetadataRepository repository;
    private final Path directory;
    private final EnhancedSkillManager manager;

    @Autowired
    public SkillInstallService(SkillMetadataRepository repository) {
        this(repository, null, null);
    }

    SkillInstallService(SkillMetadataRepository repository, Path directory, EnhancedSkillManager manager) {
        this.repository = repository;
        this.directory = directory;
        this.manager = manager;
    }

    public static final class InstallError extends RuntimeException {
        public final HttpStatus status;
        InstallError(HttpStatus status, String message) { super(message); this.status = status; }
    }

    /** Caller owns the input stream. No caller-supplied target ID, tenant or visibility is accepted. */
    public synchronized JSONObject install(User user, String fileName, InputStream input) {
        if (user == null || user.getName() == null || user.getName().trim().isEmpty()) {
            throw new InstallError(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN");
        }
        boolean admin = user.getType() != null && user.getType() >= 1;
        String extension = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        boolean zip = extension.endsWith(".zip");
        if ((!zip && !extension.endsWith(".md")) || input == null) throw invalid("Upload a Markdown file or ZIP skill package");
        Path staging = null, target = null;
        boolean moved = false, metadataAttempted = false;
        String id = "skill-" + UUID.randomUUID().toString();
        EnhancedSkillManager catalog = null;
        try {
            Path root = directory;
            if (root == null) {
                String configured = com.DocSystem.common.Path.getAgentSkillStorePath(com.DocSystem.common.BaseFunction.OSType);
                if (configured == null || configured.trim().isEmpty()) throw new IllegalStateException("Skill store is not configured");
                root = Paths.get(configured);
            }
            Files.createDirectories(root);
            root = root.toRealPath();
            if (root.getParent() == null) throw new IllegalStateException("Invalid skill store root");
            catalog = manager == null ? EnhancedSkillManager.getInstance() : manager;
            target = root.resolve(id);
            if (Files.exists(target) || repository.findBySkillId(id) != null || catalog.isBuiltIn(id)) {
                throw new InstallError(HttpStatus.CONFLICT, "Generated skill ID already exists");
            }
            // A sibling staging directory is on the same filesystem, outside the catalog scan.
            staging = Files.createTempDirectory(root.getParent(), ".skill-install-");
            Path payload = staging.resolve("payload");
            Files.createDirectory(payload);
            if (zip) {
                Path archive = staging.resolve("upload.zip");
                copy(input, archive, MAX_UPLOAD_BYTES);
                extract(archive, payload);
            } else {
                copy(input, payload.resolve("skill.md"), MAX_MARKDOWN_BYTES);
            }
            List<Path> files = files(payload);
            List<Path> manifests = new ArrayList<>();
            for (Path file : files) if ("skill.md".equalsIgnoreCase(file.getFileName().toString())) manifests.add(file);
            if (manifests.size() != 1) throw invalid("A package must contain exactly one SKILL.md or skill.md");
            Path manifest = manifests.get(0);
            Path packageRoot = manifest.getParent();
            for (Path file : files) if (!file.startsWith(packageRoot)) throw invalid("All assets must be inside the skill directory");
            String content = markdown(manifest);
            Map<String, String> declarations = declarations(content);
            String name = declarations.get("name"), description = declarations.get("description");
            if (name == null || name.isEmpty() || name.length() > 256 || description == null || description.isEmpty()) {
                throw invalid("Skill name and description must be nonempty single-line declarations");
            }
            if (catalog.isBuiltIn(name) || catalog.isBuiltIn(packageRoot.getFileName().toString())) {
                throw new InstallError(HttpStatus.CONFLICT, "Built-in skill IDs and aliases cannot be installed over");
            }
            if (declarations.containsKey("visibility") && !"PRIVATE".equals(declarations.get("visibility"))) {
                throw invalid("New installations must be PRIVATE");
            }
            for (String authority : Arrays.asList("creatorId", "userId", "tenantId", "allowedUserIds", "isAdminSkill")) {
                if (declarations.containsKey(authority)) throw invalid("Identity and sharing declarations are server controlled");
            }
            String risk = declarations.get("risk");
            if (risk != null && !Arrays.asList("safe", "write", "dangerous", "absolute", "normal", "destructive", "permission").contains(risk)) {
                throw invalid("Unsupported skill risk declaration");
            }
            boolean scripted = false;
            Path agent = null;
            for (Path file : files) {
                String asset = file.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!asset.endsWith(".md")) {
                    scripted = true;
                    if (!admin) throw new InstallError(HttpStatus.FORBIDDEN, "Only administrators may install executable or non-Markdown assets");
                } else if (CLI_HEADING.matcher(markdown(file)).find()) {
                    scripted = true;
                    if (!admin) throw new InstallError(HttpStatus.FORBIDDEN, "Only administrators may install CLI declarations");
                }
                if ("agent.md".equals(asset) && file.getParent().equals(packageRoot)) agent = file;
            }
            if (scripted && risk != null && !"absolute".equals(risk)) {
                throw invalid("Executable skill packages must declare risk absolute or leave it unspecified");
            }
            if ((declarations.containsKey("category") && declarations.get("category").length() > 64)
                    || (declarations.containsKey("version") && declarations.get("version").length() > 32)) {
                throw invalid("Skill category or version exceeds the storage limit");
            }
            // Normalize only the installation copy, including on case-sensitive filesystems.
            Files.delete(manifest);
            Files.write(packageRoot.resolve("skill.md"), content.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            if (agent == null) {
                Files.write(packageRoot.resolve("agent.md"), content.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            } else if (!"agent.md".equals(agent.getFileName().toString())) {
                String agentContent = markdown(agent);
                Files.delete(agent);
                Files.write(packageRoot.resolve("agent.md"), agentContent.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            }
            EnhancedSkill parsed = SkillParser.parse(content, id);
            if (parsed == null) throw invalid("Invalid skill manifest");
            SkillMetadata metadata = SkillMetadata.builder().skillId(id).creatorId(user.getName()).creatorName(user.getName())
                    .visibility("PRIVATE").tenantId(null).isAdminSkill(admin).name(parsed.getName()).category(parsed.getCategory())
                    .version(parsed.getVersion()).filePath(target.toString()).build();
            Files.move(packageRoot, target, StandardCopyOption.ATOMIC_MOVE);
            moved = true;
            metadataAttempted = true;
            repository.insert(metadata);
            SkillMetadata saved = repository.findBySkillId(id);
            if (saved == null || !user.getName().equals(saved.getCreatorId()) || !"PRIVATE".equals(saved.getVisibility())
                    || !target.toString().equals(saved.getFilePath()) || saved.getTenantId() != null
                    || saved.getAllowedUserIds() != null || !Boolean.valueOf(admin).equals(saved.getIsAdminSkill())) {
                throw new IllegalStateException("Skill metadata save was not confirmed");
            }
            deleteTree(staging);
            staging = null;
            catalog.setSkillsDirectory(root.toString());
            if (catalog.getSkill(id) == null) throw new IllegalStateException("Installed skill was not loaded");
            JSONObject result = new JSONObject(true);
            result.put("id", id);
            result.put("name", parsed.getName());
            result.put("description", parsed.getDescription());
            result.put("visibility", "PRIVATE");
            result.put("kind", scripted ? "script" : "prompt");
            result.put("risk", SkillRiskRegistry.resolve(id, parsed.getRisk()).id);
            result.put("enabled", true);
            return result;
        } catch (Exception failure) {
            boolean clean = true;
            if (moved) {
                try { deleteTree(target); } catch (Exception cleanup) { clean = false; }
            }
            if (metadataAttempted) {
                try {
                    SkillMetadata saved = repository.findBySkillId(id);
                    if (saved != null && user.getName().equals(saved.getCreatorId())) repository.deleteBySkillId(id);
                    if (repository.findBySkillId(id) != null) clean = false;
                } catch (Exception cleanup) { clean = false; }
            }
            if (staging != null) {
                try { deleteTree(staging); } catch (Exception cleanup) { clean = false; }
            }
            if (moved && catalog != null) catalog.reloadSkills();
            if (!clean) throw new InstallError(HttpStatus.INTERNAL_SERVER_ERROR, "Installation failed; cleanup could not be confirmed");
            if (failure instanceof InstallError) throw (InstallError) failure;
            throw new InstallError(HttpStatus.INTERNAL_SERVER_ERROR, "Skill installation failed");
        }
    }

    private static void extract(Path archive, Path destination) throws IOException {
        int entries = 0;
        long expanded = 0;
        Set<String> names = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<ZipArchiveEntry> iterator = zip.getEntries();
            while (iterator.hasMoreElements()) {
                ZipArchiveEntry entry = iterator.nextElement();
                if (++entries > MAX_ENTRIES) throw invalid("Skill package has too many entries");
                String name = entry.getName();
                if (name == null || name.isEmpty() || name.startsWith("/") || name.contains("\\") || name.contains(":")) {
                    throw invalid("Invalid ZIP entry path");
                }
                for (String part : name.split("/")) if (part.isEmpty() || part.equals(".") || part.equals("..")) throw invalid("Invalid ZIP entry path");
                String unique = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
                if (!names.add(unique.toLowerCase(Locale.ROOT))) throw invalid("Duplicate ZIP entry");
                int kind = entry.getUnixMode() & 0170000;
                if (entry.isUnixSymlink() || (kind != 0 && kind != 0100000 && kind != 0040000) || !zip.canReadEntryData(entry)) {
                    throw invalid("Links, special files and unsupported ZIP entries are not allowed");
                }
                Path target = destination.resolve(name).normalize();
                if (!target.startsWith(destination)) throw invalid("ZIP entry escapes the skill directory");
                if (entry.isDirectory()) Files.createDirectories(target);
                else {
                    if (entry.getSize() < 0 || entry.getSize() > MAX_EXPANDED_BYTES - expanded) throw invalid("Expanded skill package is too large");
                    Files.createDirectories(target.getParent());
                    try (InputStream input = zip.getInputStream(entry)) { expanded += copy(input, target, MAX_EXPANDED_BYTES - expanded); }
                }
            }
        }
    }

    private static long copy(InputStream input, Path target, long limit) throws IOException {
        long total = 0;
        byte[] buffer = new byte[8192];
        try (OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > limit) throw invalid("Skill upload exceeds its size limit");
                output.write(buffer, 0, count);
            }
        }
        return total;
    }

    private static String markdown(Path file) throws IOException {
        if (Files.size(file) > MAX_MARKDOWN_BYTES) throw invalid("Markdown asset exceeds its size limit");
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(Files.readAllBytes(file))).toString();
    }

    private static Map<String, String> declarations(String content) {
        String normalized = content.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) throw invalid("Skill frontmatter is required");
        int end = normalized.indexOf("\n---", 4);
        if (end < 0) throw invalid("Skill frontmatter is not closed");
        Map<String, String> result = new LinkedHashMap<>();
        for (String line : normalized.substring(4, end).split("\n")) {
            // Match SkillParser's trimming so indented or duplicate authority/risk keys cannot disagree.
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int colon = line.indexOf(':');
            if (colon < 1) continue;
            String key = line.substring(0, colon).trim(), value = line.substring(colon + 1).trim();
            if (result.put(key, value) != null) throw invalid("Duplicate frontmatter declaration");
        }
        return result;
    }

    private static List<Path> files(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            List<Path> result = new ArrayList<>();
            paths.filter(Files::isRegularFile).forEach(result::add);
            return result;
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
        }
    }

    private static InstallError invalid(String message) { return new InstallError(HttpStatus.BAD_REQUEST, message); }
}
