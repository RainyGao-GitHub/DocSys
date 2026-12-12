package com.DocSystem.agent.office;

import com.DocSystem.agent.browser.BrowserRuntime;
import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.run.AgentRunService;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONException;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import javax.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** One AI editor per repository document, including workers still saving on exit. */
@Service
public class OfficeCoEditService {
    private static final int MAX_WORKERS = 4;
    private static final int MAX_PNG_BYTES = 10 * 1024 * 1024;
    private static final long IDLE_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(120);
    private static final long STOP_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(8);
    private static final long ARTIFACT_RETENTION_MILLIS = TimeUnit.DAYS.toMillis(7);
    private final SessionService sessions;
    private final Path home;
    private final Path artifacts;
    private final ProcessFactory processes;
    private final LongSupplier idleClock;
    private final Map<String, Worker> workers = new HashMap<>();
    private final Map<AtomicBoolean, String> activeCalls = new HashMap<>();
    @Autowired private AgentRunService runs;
    private static final String VERSIONS = "officeRoundVersions";
    private final Map<String, DocSysClient> roundClients = new java.util.concurrent.ConcurrentHashMap<>();
    private boolean shuttingDown;

    @FunctionalInterface
    interface ProcessFactory {
        Process start(ProcessBuilder builder) throws IOException;
    }

    @Autowired
    public OfficeCoEditService(SessionService sessions,
            @Value("${docsys.browser.home:}") String homePath) {
        this(sessions, homePath, ProcessBuilder::start, System::nanoTime);
    }

    OfficeCoEditService(SessionService sessions, String homePath,
            ProcessFactory processes, LongSupplier idleClock) {
        this.sessions = sessions;
        this.home = homePath.trim().isEmpty() ? BrowserRuntime.home(null) : Paths.get(homePath).toAbsolutePath().normalize();
        this.artifacts = home.resolve("office-artifacts");
        this.processes = processes;
        this.idleClock = idleClock;
    }

    /** Preserve worker envelopes, including operation errors and conflict receipts. */
    public JSONObject execute(String username, String chatSessionId, DocSysClient client,
            String action, JSONObject args) throws Exception {
        requireOwner(username, chatSessionId);
        RunCancellation.checkCurrent();
        if (!("read".equals(action) || "exec".equals(action) || "screenshot".equals(action)
                || "close".equals(action))) {
            throw new IllegalArgumentException("不支持的 Office 操作");
        }
        if (client == null || args == null) throw new IllegalArgumentException("缺少 Office 文档参数");
        URI base;
        try {
            base = new URI(client.getBaseUrl());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Office 服务地址无效");
        }
        String scheme = base.getScheme() == null ? "" : base.getScheme().toLowerCase(Locale.ROOT);
        String host = base.getHost() == null ? "" : base.getHost().toLowerCase(Locale.ROOT);
        String basePath = base.getRawPath();
        int port = base.getPort();
        if (!("http".equals(scheme) || "https".equals(scheme))
                || !("127.0.0.1".equals(host) || "[::1]".equals(host) || "localhost".equals(host))
                || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null
                || port > 65535 || basePath == null || !basePath.matches("(?:/[A-Za-z0-9_/-]*)?")) {
            throw new IllegalArgumentException("Office 服务地址必须是本机 HTTP/HTTPS 地址");
        }
        if (("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443)) port = -1;
        String baseUrl = scheme + "://" + host + (port == -1 ? "" : ":" + port) + basePath.replaceAll("/+$", "");
        Integer vid;
        try {
            String value = String.valueOf(args.get("vid"));
            if (!value.matches("[0-9]+")) throw new NumberFormatException();
            vid = Integer.valueOf(value);
            if (vid <= 0) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("仓库 ID 无效");
        }
        if (!(args.get("path") instanceof String) || !(args.get("name") instanceof String)) {
            throw new IllegalArgumentException("文档路径和文件名必须是字符串");
        }
        String path = args.getString("path");
        String name = args.getString("name");
        if (path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0
                || path.matches("(?s).*[\\p{Cntrl}].*") || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.matches("(?s).*[\\p{Cntrl}].*")) {
            throw new IllegalArgumentException("需要仓库内的 Office 文件相对路径");
        }
        OfficeFormat format = OfficeFormat.ofFile(name);
        if (!format.readable) throw new IllegalArgumentException("不支持此 Office 文件格式");
        if (!format.writable) return failure(OfficeFormat.READ_ONLY_CODE, OfficeFormat.READ_ONLY_MESSAGE);
        StringBuilder normalized = new StringBuilder();
        for (String part : path.split("/")) {
            if ("..".equals(part)) throw new IllegalArgumentException("文档路径不能包含上级目录");
            if (!part.isEmpty() && !".".equals(part)) normalized.append(part).append('/');
        }
        path = normalized.toString();
        if ("exec".equals(action) && !(args.get("ops") instanceof JSONArray)) {
            throw new IllegalArgumentException("ops 必须是 JSON 数组");
        }
        if ("screenshot".equals(action) && args.containsKey("page")
                && (!(args.get("page") instanceof Number) || args.getDoubleValue("page") != args.getIntValue("page")
                    || args.getIntValue("page") < 1)) {
            throw new IllegalArgumentException("page 必须是从 1 起的页码整数");
        }
        String owner = ownerKey(username, chatSessionId);
        String editDocument = baseUrl + "|" + vid + ":" + path + name;
        AtomicBoolean cancelled = new AtomicBoolean();
        synchronized (workers) {
            if (shuttingDown) return failure("SERVICE_STOPPED", "Office 服务已停止");
            activeCalls.put(cancelled, owner);
        }
        Worker worker = null;
        boolean locked = false;
        try {
            JSONObject access = client.getOfficeAccess(vid, path, name);
            checkCancellation(cancelled);
            requireOwner(username, chatSessionId);
            boolean readable = access.getBooleanValue("success");
            boolean editable = readable && access.getJSONObject("data").getBooleanValue("editable");
            String viewDocument = editDocument + "|view:" + username;
            if (!editable) {
                synchronized (workers) {
                    worker = workers.get(editDocument);
                    if (worker != null && !owner.equals(worker.owner)) worker = null;
                    if (worker != null) worker.closing = true;
                }
                if (worker != null) stopWorkers(Collections.singletonList(worker));
                worker = null;
            }
            if (!readable) {
                synchronized (workers) {
                    worker = workers.get(viewDocument);
                    if (worker != null) worker.closing = true;
                }
                if (worker != null) stopWorkers(Collections.singletonList(worker));
                return failure(access.getString("errorCode"), access.getString("message"));
            }
            if (!editable && "exec".equals(action))
                return failure("NO_EDIT_PERMISSION", "没有该文件的编辑权限");
            String document = editable ? editDocument : viewDocument;
            Worker previous;
            String previousOwner, previousChat;
            synchronized (workers) {
                previous = workers.get(document);
                previousOwner = previous == null ? null : previous.owner;
                previousChat = previous == null ? null : previous.chatSessionId;
            }
            // Acquire the old chat's run lock before the worker monitor, as undo does.
            if (previous != null && !owner.equals(previousOwner) && username.equals(previous.username)
                    && runs != null && ("read".equals(action) || "screenshot".equals(action))) {
                runs.handoffOfficeIfIdle(previousChat, username, () -> {
                    synchronized (workers) {
                        if (shuttingDown || cancelled.get() || workers.get(document) != previous
                                || !previousOwner.equals(previous.owner) || previous.closing || !previous.process.isAlive()
                                || activeCalls.containsValue(previousOwner) || !previous.lock.tryLock()) return false;
                        try {
                            if (previous.lock.hasQueuedThreads()) return false;
                            previous.owner = owner;
                            previous.chatSessionId = chatSessionId;
                            previous.lastUsedNanos = idleClock.getAsLong();
                            return true;
                        } finally { previous.lock.unlock(); }
                    }
                });
            }
            synchronized (workers) {
                checkCancellation(cancelled);
                if (shuttingDown) return failure("SERVICE_STOPPED", "Office 服务已停止");
                workers.values().removeIf(existing -> !existing.process.isAlive());
                worker = workers.get(document);
                if (worker != null && !owner.equals(worker.owner)) {
                    worker = null;
                    return failure("DOCUMENT_BUSY", "文档正由其他聊天使用或正在保存关闭");
                }
                if (worker != null && worker.closing) {
                    worker = null;
                    return failure("WORKER_CLOSING", "Office 正在保存关闭，请稍后读取状态");
                }
                if (worker == null) {
                    if ("close".equals(action)) {
                        JSONObject result = new JSONObject();
                        result.put("success", true);
                        JSONObject data = new JSONObject();
                        data.put("closed", true);
                        result.put("data", data);
                        return result;
                    }
                    if (workers.size() >= MAX_WORKERS) return failure("WORKER_LIMIT", "Office 并发已达 4 个文档");
                    String unavailable = BrowserRuntime.missing(home);
                    if (unavailable == null) unavailable = BrowserRuntime.chromiumMissing(home);
                    if (unavailable != null) {
                        unavailable = BrowserRuntime.installChromium(home);
                        if (unavailable != null) throw new IllegalStateException(unavailable);
                    }
                    worker = startWorker(owner, username, chatSessionId, baseUrl, vid, path, name);
                    workers.put(document, worker);
                }
                worker.lastUsedNanos = idleClock.getAsLong();
            }
            while (!worker.lock.tryLock(100, TimeUnit.MILLISECONDS)) {
                checkCancellation(cancelled);
                if (worker.closing) throw new CancellationException("Office 正在关闭");
            }
            locked = true;
            checkCancellation(cancelled);
            requireOwner(username, chatSessionId);
            if (worker.closing) throw new CancellationException("Office 正在关闭");
            worker.lastUsedNanos = idleClock.getAsLong();
            AgentRunService.Run run = "exec".equals(action) ? AgentRunService.current() : null;
            if (run != null) {
                try {
                    rememberBefore(run, client, worker.target);
                } catch (CancellationException | SecurityException propagate) {
                    throw propagate;
                } catch (Exception tracking) {
                    // 轮前基线是撤销依据，拿不到就不派发编辑。此刻未执行任何修改：
                    // 报告真实原因并保留 worker（2026-12-12 前误报“连接已中断”并强杀健康 worker）。
                    checkCancellation(cancelled);
                    return failure("OFFICE_ROUND_TRACK_FAILED",
                            "记录撤销基线失败，本次未执行任何修改：" + boundedReason(tracking));
                }
            }
            if (worker.openParams != null) {
                JSONObject opened;
                try {
                    if (editable) {
                        JSONObject authorization = new JSONObject(client.getAIOfficeTicket(vid, path, name));
                        if (!"ok".equals(authorization.getString("status"))) {
                            stopWorkers(Collections.singletonList(worker));
                            return failure(authorization.getString("errorCode"), authorization.getString("msgInfo"));
                        }
                        worker.openParams.put("ticket", authorization.getJSONObject("data").getString("ticket"));
                    } else {
                        JSONObject authorization = client.getOfficeViewLink(vid, path, name);
                        if (!"ok".equals(authorization.getString("status"))) {
                            stopWorkers(Collections.singletonList(worker));
                            return failure(authorization.getString("errorCode"), authorization.getString("msgInfo"));
                        }
                        worker.openParams.put("viewLink", authorization.getJSONObject("data"));
                    }
                    opened = worker.call("open", worker.openParams, cancelled);
                } finally {
                    worker.openParams = null;
                }
                if (!opened.getBooleanValue("success")) {
                    stopWorkers(Collections.singletonList(worker));
                    return opened;
                }
                worker.participantId = opened.getJSONObject("data").getString("participantId");
            }
            JSONObject params = new JSONObject();
            if ("read".equals(action)) for (String field : new String[]{"sheet", "sheetId", "range", "slide", "find", "bodyRange"}) {
                if (args.containsKey(field)) params.put(field, args.get(field));
            }
            if ("exec".equals(action)) {
                if (run != null) rememberParticipant(run, worker);
                params.put("ops", args.get("ops"));
                if (args.get("targets") instanceof JSONArray) params.put("targets", args.get("targets"));
            }
            if ("screenshot".equals(action)) for (String field : new String[]{"page", "sheet", "sheetId", "range"}) {
                if (args.containsKey(field)) params.put(field, args.get(field));
            }
            if ("close".equals(action)) worker.closing = true;
            JSONObject reply = worker.call(action, params, cancelled);
            if (run != null && "exec".equals(action) && reply.getBooleanValue("success")) {
                JSONObject undoBatch = OfficeUndoRecords.capture(reply.getJSONObject("data"));
                if (undoBatch != null) rememberUndo(run, worker.target, undoBatch);
            }
            if (!reply.getBooleanValue("success") && ("COMMAND_TIMEOUT".equals(reply.getString("code"))
                    || "ACTION_TIMEOUT".equals(reply.getString("code"))
                    || "COMMAND_NO_RESULT".equals(reply.getString("code")))) {
                stopWorkers(Collections.singletonList(worker));
            }
            if (reply.getBooleanValue("success")) worker.conflictStrikes = 0;
            else if ("exec".equals(action) && "CONFLICT_OR_BUSY".equals(reply.getString("code"))) {
                // A wedged editor session answers every exec with CONFLICT_OR_BUSY forever while
                // reads still succeed on the local model, so the worker never recycles on its own.
                // Two consecutive strikes means stuck, not momentarily busy; reopen a fresh editor.
                worker.conflictStrikes++;
                if (worker.conflictStrikes >= 2) stopWorkers(Collections.singletonList(worker));
            }
            if ("close".equals(action)) {
                stopWorkers(Collections.singletonList(worker));
                if (reply.getBooleanValue("success") && worker.process.isAlive()) {
                    reply.put("success", false);
                    reply.put("code", "WORKER_CLOSE_TIMEOUT");
                    reply.put("message", "Office 进程仍在关闭，文档名额已保留");
                }
            } else if ("screenshot".equals(action) && reply.getBooleanValue("success")) {
                checkCancellation(cancelled);
                storeScreenshot(username, chatSessionId, reply.getJSONObject("data"));
            }
            return reply;
        } catch (InterruptedException e) {
            if (worker != null) stopWorkers(Collections.singletonList(worker));
            Thread.currentThread().interrupt();
            throw new CancellationException("Office 操作已停止，请核对已接受的修改");
        } catch (CancellationException | SecurityException e) {
            if (worker != null) stopWorkers(Collections.singletonList(worker));
            throw e;
        } catch (IOException e) {
            if (worker != null) stopWorkers(Collections.singletonList(worker));
            checkCancellation(cancelled);
            throw new IOException("Office 连接已中断；未自动重试，请核对已执行修改", e);
        } finally {
            if (locked) {
                worker.lastUsedNanos = idleClock.getAsLong();
                worker.lock.unlock();
            }
            synchronized (workers) {
                activeCalls.remove(cancelled);
            }
        }
    }

    private Worker startWorker(String owner, String username, String chatSessionId, String baseUrl,
            Integer vid, String path, String name) throws IOException {
        ProcessBuilder builder = BrowserRuntime.worker(home, BrowserRuntime.OFFICE_WORKER);
        Worker worker = new Worker(owner, username, chatSessionId, processes.start(builder), idleClock.getAsLong());
        worker.openParams = new JSONObject();
        worker.openParams.put("baseUrl", baseUrl);
        worker.openParams.put("reposId", vid);
        worker.openParams.put("path", path);
        worker.openParams.put("name", name);
        worker.target = new JSONObject(true);
        worker.target.put("vid", vid); worker.target.put("path", path); worker.target.put("name", name);
        return worker;
    }

    private JSONObject versions(String chat) {
        String stored = SessionService.metaValueOf(sessions.findBySessionId(chat).getMetadata(), VERSIONS);
        return stored == null ? new JSONObject(true) : JSON.parseObject(stored);
    }

    private void saveVersions(String chat, JSONObject versions) throws IOException {
        if (!sessions.putMetaJson(chat, VERSIONS, versions)) throw new IOException("无法保存 Office 轮次版本");
    }

    private void rememberBefore(AgentRunService.Run run, DocSysClient client, JSONObject target) throws Exception {
        JSONObject versions = versions(run.sessionId);
        JSONObject round = versions.getJSONObject(run.id);
        if (round == null) {
            round = new JSONObject(true);
            round.put("createdAt", System.currentTimeMillis());
            round.put("status", "pending");
            round.put("files", new JSONArray());
            versions.put(run.id, round);
        }
        JSONArray files = round.getJSONArray("files");
        for (Object file : files) if (target.equals(((JSONObject) file).getJSONObject("target"))) return;
        JSONObject before = version(client, target, "before", null);
        JSONObject file = new JSONObject(true);
        file.put("target", target);
        // 引用式快照：只记录 docId + dockey + changesIndex，不拷贝/转换任何文件
        JSONObject reference = before.getJSONObject("reference");
        if (reference != null) {
            file.put("docId", reference.getLongValue("docId"));
            file.put("dockey", reference.getString("dockey"));
            file.put("changesIndex", reference.getIntValue("changesIndex"));
        }
        file.put("start", before.getJSONObject("position"));
        file.put("participants", new JSONArray());
        files.add(file);
        saveVersions(run.sessionId, versions);
        roundClients.put(run.id, client);
    }

    private void rememberParticipant(AgentRunService.Run run, Worker worker) throws IOException {
        JSONObject versions = versions(run.sessionId);
        for (Object value : versions.getJSONObject(run.id).getJSONArray("files")) {
            JSONObject file = (JSONObject) value;
            if (!worker.target.equals(file.getJSONObject("target"))) continue;
            JSONArray participants = file.getJSONArray("participants");
            if (!participants.contains(worker.participantId)) {
                participants.add(worker.participantId);
                saveVersions(run.sessionId, versions);
            }
            return;
        }
    }

    /** One undo batch per exec call, appended in call order; the budget is enforced per file. */
    private void rememberUndo(AgentRunService.Run run, JSONObject target, JSONObject batch) throws IOException {
        JSONObject versions = versions(run.sessionId);
        JSONObject round = versions.getJSONObject(run.id);
        if (round == null) return;
        for (Object value : round.getJSONArray("files")) {
            JSONObject file = (JSONObject) value;
            if (!target.equals(file.getJSONObject("target"))) continue;
            OfficeUndoRecords.append(file, batch);
            saveVersions(run.sessionId, versions);
            return;
        }
    }

    /** Finalize before publishing the terminal run state. The editor flush only acknowledges increments. */
    public void finishRound(AgentRunService.Run run) throws Exception {
        DocSysClient client = roundClients.remove(run.id);
        if (client == null) return;
        JSONObject versions = versions(run.sessionId), round = versions.getJSONObject(run.id);
        JSONArray files = round.getJSONArray("files");
        boolean finalized = false;
        try {
            for (int i = files.size() - 1; i >= 0; i--) {
                JSONObject file = files.getJSONObject(i), target = file.getJSONObject("target");
                Worker active;
                synchronized (workers) {
                    active = workers.values().stream().filter(w -> w.process.isAlive() && w.target.equals(target)
                            && run.sessionId.equals(w.chatSessionId)).findFirst().orElse(null);
                }
                JSONObject recorded;
                if (active != null) active.lock.lock();
                try {
                    if (active != null && active.process.isAlive() && !active.closing) {
                        JSONObject receipt = active.call("flush", new JSONObject(), new AtomicBoolean());
                        if (!receipt.getBooleanValue("success")) throw new IOException("Office 协同增量未确认：" + receipt.getString("code"));
                    }
                    recorded = version(client, target, "after", file);
                } finally {
                    if (active != null) {
                        try { stopWorkers(Collections.singletonList(active)); }
                        finally { active.lock.unlock(); }
                    }
                }
                if (recorded.getBooleanValue("changed")) {
                    file.put("after", recorded.getJSONObject("position"));
                    file.put("duringEdits", recorded.getJSONArray("duringEdits"));
                    file.remove("start");
                    file.remove("participants");
                } else {
                    files.remove(i);
                }
            }
            finalized = true;
        } finally {
            round.put("status", finalized ? "ready" : "unknown");
            if (files.isEmpty()) versions.remove(run.id);
            saveVersions(run.sessionId, versions);
        }
    }

    private static JSONObject version(DocSysClient client, JSONObject target, String action, JSONObject before) throws Exception {
        Map<String, Object> reply = client.officeRoundVersion(target, action, before);
        if (!Boolean.TRUE.equals(reply.get("success"))) throw new IOException(String.valueOf(reply.get("message")));
        return (JSONObject) reply.get("data");
    }

    public JSONArray undoRounds(String username, String chat) {
        requireOwner(username, chat);
        JSONArray result = new JSONArray();
        versions(chat).forEach((runId, value) -> {
            JSONObject round = (JSONObject) value;
            if ("pending".equals(round.getString("status"))) return;
            JSONObject item = new JSONObject(true);
            item.put("runId", runId); item.put("status", round.getString("status"));
            item.put("createdAt", round.getLongValue("createdAt"));
            JSONArray files = new JSONArray(), undoFiles = new JSONArray();
            for (Object file : round.getJSONArray("files")) {
                JSONObject entry = (JSONObject) file;
                files.add(entry.getJSONObject("target").getString("name"));
                undoFiles.add(OfficeUndoRecords.fileSummary(entry));
            }
            item.put("files", files);
            item.put("undoFiles", undoFiles);
            result.add(item);
        });
        return result;
    }

    public JSONObject roundToRestore(String username, String chat, String runId) throws IOException {
        requireOwner(username, chat);
        JSONObject round = versions(chat).getJSONObject(runId);
        if (round == null || !"ready".equals(round.getString("status"))) return round;
        // 引用式快照：返回引用元数据（docId/dockey/changesIndex），由控制器负责转换
        return round;
    }

    private static JSONObject errorEnvelope(String code, String message, JSONObject data) {
        JSONObject result = new JSONObject();
        result.put("success", false);
        result.put("code", code);
        result.put("message", message);
        if (data != null) result.put("data", data);
        return result;
    }

    private static final class Acquired {
        Worker worker;
        JSONObject failure;
    }

    /**
     * 撤销 AI 本轮修改：AI 以协同参与者身份重新加入编辑会话，把记录的撤销批次倒序回放。
     * 冲突默认整轮拒绝；force 跳过冲突位置、恢复其余并在结果中报告。
     */
    public JSONObject undoRound(String username, String chat, String runId, boolean force, DocSysClient client)
            throws Exception {
        requireOwner(username, chat);
        JSONObject round = roundToRestore(username, chat, runId);
        if (round == null) return failure("UNDO_NOT_FOUND", "本轮没有可恢复的 Office 文件");
        List<JSONObject> replay = new ArrayList<>();
        JSONArray unsupported = new JSONArray();
        for (Object value : round.getJSONArray("files")) {
            JSONObject file = (JSONObject) value;
            JSONObject summary = OfficeUndoRecords.fileSummary(file);
            if (summary.getBooleanValue("undoable")) replay.add(file);
            else unsupported.add(summary);
        }
        if (replay.isEmpty()) {
            JSONObject data = new JSONObject(true);
            data.put("files", unsupported);
            String reason = unsupported.isEmpty() ? "本轮没有撤销记录" : unsupported.getJSONObject(0).getString("reason");
            return errorEnvelope("UNDO_NO_RECORD", "无法撤销：" + reason, data);
        }
        int restored = 0;
        JSONArray skippedAll = new JSONArray(), blockersAll = new JSONArray();
        for (JSONObject file : replay) {
            JSONObject target = file.getJSONObject("target");
            Acquired acquired = acquireUndoWorker(username, chat, client, target);
            if (acquired.failure != null) return acquired.failure;
            Worker worker = acquired.worker;
            boolean locked = false;
            try {
                worker.lock.lockInterruptibly();
                locked = true;
                worker.lastUsedNanos = idleClock.getAsLong();
                if (worker.openParams != null) {
                    JSONObject authorization = new JSONObject(client.getAIOfficeTicket(
                            target.getIntValue("vid"), target.getString("path"), target.getString("name")));
                    if (!"ok".equals(authorization.getString("status"))) {
                        stopWorkers(Collections.singletonList(worker));
                        return errorEnvelope(authorization.getString("errorCode"), authorization.getString("msgInfo"), null);
                    }
                    worker.openParams.put("ticket", authorization.getJSONObject("data").getString("ticket"));
                    JSONObject opened;
                    try {
                        opened = worker.call("open", worker.openParams, new AtomicBoolean());
                    } finally {
                        worker.openParams = null;
                    }
                    if (!opened.getBooleanValue("success")) {
                        stopWorkers(Collections.singletonList(worker));
                        return opened;
                    }
                    worker.participantId = opened.getJSONObject("data").getString("participantId");
                }
                JSONArray batches = file.getJSONArray("undoBatches");
                JSONArray reversed = new JSONArray();
                for (int i = batches.size() - 1; i >= 0; i--) reversed.add(batches.get(i));
                JSONObject params = new JSONObject();
                params.put("batches", reversed);
                params.put("force", force);
                JSONObject reply = worker.call("undo", params, new AtomicBoolean());
                if (!reply.getBooleanValue("success")) {
                    if ("UNDO_CONFLICT".equals(reply.getString("code"))) {
                        JSONObject data = new JSONObject(true);
                        String message = reply.getString("message");
                        // Worker 只回填位置明细单行（不带错误码前缀），整行即为明细。
                        String detail = message == null ? "" : message.contains("\n")
                                ? message.substring(message.indexOf('\n') + 1) : message;
                        JSONArray conflicts = new JSONArray();
                        if (!detail.isEmpty()) {
                            JSONObject item = new JSONObject(true);
                            item.put("label", detail);
                            conflicts.add(item);
                        }
                        data.put("conflicts", conflicts);
                        data.put("message", "以下位置在 AI 修改后又被编辑，未做任何撤销：" + detail);
                        return errorEnvelope("CONFLICT", "以下位置在 AI 修改后又被编辑，是否跳过这些位置强制撤销？", data);
                    }
                    stopWorkers(Collections.singletonList(worker));
                    return reply;
                }
                JSONObject data = reply.getJSONObject("data");
                restored += data.getIntValue("restored");
                JSONArray skipped = data.getJSONArray("skipped");
                if (skipped != null) for (Object entry : skipped) {
                    JSONObject item = (JSONObject) entry;
                    item.put("file", target.getString("name"));
                    skippedAll.add(item);
                }
                JSONArray blockers = data.getJSONArray("blockers");
                if (blockers != null) for (Object entry : blockers) {
                    JSONObject item = (JSONObject) entry;
                    item.put("file", target.getString("name"));
                    blockersAll.add(item);
                }
                JSONObject flushed = worker.call("flush", new JSONObject(), new AtomicBoolean());
                if (!flushed.getBooleanValue("success")) {
                    return errorEnvelope("RESTORE_NOT_VERIFIED", "撤销已执行但协同保存未确认，请先核对文档", null);
                }
            } finally {
                try { stopWorkers(Collections.singletonList(worker)); }
                finally { if (locked) worker.lock.unlock(); }
            }
        }
        JSONObject data = new JSONObject(true);
        data.put("message", undoMessage(restored, skippedAll, blockersAll, unsupported));
        data.put("restored", restored);
        data.put("skipped", skippedAll);
        data.put("blockers", blockersAll);
        data.put("files", unsupported);
        JSONObject result = new JSONObject();
        result.put("success", true);
        result.put("data", data);
        return result;
    }

    /** Acquires (or reuses) the AI edit worker for an undo replay of one round file. */
    private Acquired acquireUndoWorker(String username, String chat, DocSysClient client, JSONObject target)
            throws Exception {
        Acquired acquired = new Acquired();
        Integer vid;
        try {
            int value = target.getIntValue("vid");
            if (value <= 0) throw new NumberFormatException();
            vid = value;
        } catch (NumberFormatException invalid) {
            acquired.failure = failure("UNDO_TARGET_INVALID", "撤销目标的仓库 ID 无效");
            return acquired;
        }
        String path = target.getString("path"), name = target.getString("name");
        URI base;
        try {
            base = new URI(client.getBaseUrl());
        } catch (URISyntaxException invalid) {
            acquired.failure = failure("UNDO_TARGET_INVALID", "Office 服务地址无效");
            return acquired;
        }
        String scheme = base.getScheme() == null ? "" : base.getScheme().toLowerCase(Locale.ROOT);
        String host = base.getHost() == null ? "" : base.getHost().toLowerCase(Locale.ROOT);
        String basePath = base.getRawPath();
        int port = base.getPort();
        if (!("http".equals(scheme) || "https".equals(scheme))
                || !("127.0.0.1".equals(host) || "[::1]".equals(host) || "localhost".equals(host))
                || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null
                || port > 65535 || basePath == null || !basePath.matches("(?:/[A-Za-z0-9_/-]*)?")) {
            acquired.failure = failure("UNDO_TARGET_INVALID", "Office 服务地址必须是本机 HTTP/HTTPS 地址");
            return acquired;
        }
        if (("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443)) port = -1;
        String baseUrl = scheme + "://" + host + (port == -1 ? "" : ":" + port) + basePath.replaceAll("/+$", "");
        JSONObject access = client.getOfficeAccess(vid, path, name);
        if (!access.getBooleanValue("success")) {
            acquired.failure = failure(access.getString("errorCode"), access.getString("message"));
            return acquired;
        }
        if (!access.getJSONObject("data").getBooleanValue("editable")) {
            acquired.failure = failure("NO_EDIT_PERMISSION", "没有该文件的编辑权限");
            return acquired;
        }
        String owner = ownerKey(username, chat);
        String document = baseUrl + "|" + vid + ":" + path + name;
        synchronized (workers) {
            if (shuttingDown) {
                acquired.failure = failure("SERVICE_STOPPED", "Office 服务已停止");
                return acquired;
            }
            workers.values().removeIf(existing -> !existing.process.isAlive());
            Worker worker = workers.get(document);
            if (worker != null && !owner.equals(worker.owner)) {
                acquired.failure = failure("DOCUMENT_BUSY", "文档正由其他聊天使用或正在保存关闭");
                return acquired;
            }
            if (worker != null && worker.closing) {
                acquired.failure = failure("WORKER_CLOSING", "Office 正在保存关闭，请稍后重试");
                return acquired;
            }
            if (worker == null) {
                if (workers.size() >= MAX_WORKERS) {
                    acquired.failure = failure("WORKER_LIMIT", "Office 并发已达 4 个文档");
                    return acquired;
                }
                String unavailable = BrowserRuntime.missing(home);
                if (unavailable == null) unavailable = BrowserRuntime.chromiumMissing(home);
                if (unavailable != null) {
                    unavailable = BrowserRuntime.installChromium(home);
                    if (unavailable != null) {
                        acquired.failure = failure("WORKER_UNAVAILABLE", unavailable);
                        return acquired;
                    }
                }
                worker = startWorker(owner, username, chat, baseUrl, vid, path, name);
                workers.put(document, worker);
            }
            worker.lastUsedNanos = idleClock.getAsLong();
            acquired.worker = worker;
        }
        return acquired;
    }

    private static String undoMessage(int restored, JSONArray skipped, JSONArray blockers, JSONArray unsupported) {
        StringBuilder message = new StringBuilder("已撤销 AI 本轮修改：恢复 ").append(restored).append(" 处");
        if (!skipped.isEmpty()) message.append("，跳过 ").append(skipped.size()).append(" 处（AI 修改后又被编辑或未能恢复）");
        if (!blockers.isEmpty()) message.append("，").append(blockers.size()).append(" 项修改无法自动撤销");
        if (!unsupported.isEmpty()) {
            message.append("；另有文件不支持撤销：").append(unsupported.getJSONObject(0).getString("name"));
        }
        return message.append("。").toString();
    }

    public void markRoundRestored(String chat, String runId, String status) throws IOException {
        JSONObject versions = versions(chat);
        versions.getJSONObject(runId).put("status", status);
        saveVersions(chat, versions);
    }

    private Path versionDirectory(String username, String chat) {
        return home.resolve("office-round-versions").resolve(ownerKey(username, chat));
    }

    public void cancel(String username, String chatSessionId) {
        requireOwner(username, chatSessionId);
        String owner = ownerKey(username, chatSessionId);
        List<Worker> closing = new ArrayList<>();
        synchronized (workers) {
            activeCalls.forEach((cancelled, caller) -> {
                if (owner.equals(caller)) cancelled.set(true);
            });
            for (Worker worker : workers.values()) {
                if (owner.equals(worker.owner)) {
                    worker.closing = true;
                    closing.add(worker);
                }
            }
        }
        stopWorkers(closing);
    }

    @Scheduled(fixedDelay = 10000)
    public void removeExitedWorkers() {
        List<Worker> closing = new ArrayList<>();
        synchronized (workers) {
            workers.values().removeIf(worker -> !worker.process.isAlive());
            for (Worker worker : workers.values()) {
                if (!worker.lock.tryLock()) continue;
                try {
                    if (!worker.lock.hasQueuedThreads() && (worker.closing
                            || idleClock.getAsLong() - worker.lastUsedNanos >= IDLE_TIMEOUT_NANOS)) {
                        worker.closing = true;
                        closing.add(worker);
                    }
                } finally {
                    worker.lock.unlock();
                }
            }
        }
        stopWorkers(closing);
    }

    @PreDestroy
    public void shutdown() {
        List<Worker> closing;
        synchronized (workers) {
            shuttingDown = true;
            activeCalls.keySet().forEach(cancelled -> cancelled.set(true));
            closing = new ArrayList<>(workers.values());
            for (Worker worker : closing) worker.closing = true;
        }
        stopWorkers(closing);
    }

    private void stopWorkers(List<Worker> closing) {
        long deadline = System.nanoTime() + STOP_TIMEOUT_NANOS;
        for (Worker worker : closing) {
            worker.closing = true;
            if (worker.stopSent.compareAndSet(false, true)) {
                // EOF invokes the worker's save-on-leave path without closing Playwright's pipes.
                try { worker.process.getOutputStream().close(); }
                catch (IOException ignored) { /* Still wait for exit and retain its reservation. */ }
            }
        }
        boolean interrupted = Thread.interrupted();
        try {
            for (Worker worker : closing) {
                while (worker.process.isAlive()) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    try {
                        if (!worker.process.waitFor(remaining, TimeUnit.NANOSECONDS)) break;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                if (worker.process.isAlive()) worker.process.destroyForcibly();
            }
            // EOF and SIGKILL requests alone never release a document or global slot.
            synchronized (workers) {
                workers.values().removeIf(worker -> !worker.process.isAlive());
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private synchronized void storeScreenshot(String username, String chatSessionId, JSONObject data) throws IOException {
        requireOwner(username, chatSessionId);
        Object encoded = data.get("png");
        if (!(encoded instanceof String) || ((String) encoded).length() > ((MAX_PNG_BYTES + 2) / 3) * 4) {
            throw new IOException("Office 未返回有效 PNG");
        }
        byte[] png;
        try {
            png = Base64.getDecoder().decode((String) encoded);
        } catch (IllegalArgumentException e) {
            throw new IOException("Office 未返回有效 PNG", e);
        }
        validatePng(png);
        Path directory = artifacts.resolve(ownerKey(username, chatSessionId));
        if (Files.isSymbolicLink(artifacts) || Files.isSymbolicLink(directory)) {
            throw new IOException("截图目录不能是符号链接");
        }
        boolean posix = Files.getFileStore(home).supportsFileAttributeView("posix");
        if (posix) {
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rwx------")));
            Files.setPosixFilePermissions(artifacts, PosixFilePermissions.fromString("rwx------"));
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        } else {
            Files.createDirectories(directory);
        }
        String id = UUID.randomUUID().toString();
        Path target = directory.resolve(id + ".png");
        long createdAt = System.currentTimeMillis();
        if (posix) {
            Files.createFile(target, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(target);
        }
        Files.write(target, png, StandardOpenOption.WRITE);
        Files.setLastModifiedTime(target, FileTime.fromMillis(createdAt));
        data.remove("png");
        data.put("artifactId", id);
        data.put("mime", "image/png");
        data.put("bytes", png.length);
    }

    public synchronized byte[] readArtifact(String username, String chatSessionId, String artifactId) throws IOException {
        requireOwner(username, chatSessionId);
        if (artifacts == null || artifactId == null
                || !artifactId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new FileNotFoundException("截图不存在");
        }
        Path directory = artifacts.resolve(ownerKey(username, chatSessionId));
        Path file = directory.resolve(artifactId + ".png");
        if (Files.isSymbolicLink(artifacts) || Files.isSymbolicLink(directory)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_PNG_BYTES
                || Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis()
                        <= System.currentTimeMillis() - ARTIFACT_RETENTION_MILLIS) {
            throw new FileNotFoundException("截图不存在");
        }
        byte[] png = Files.readAllBytes(file);
        validatePng(png);
        return png;
    }

    /** Call before deleting the chat record, while ownership can still be checked. */
    public synchronized void purgeArtifacts(String username, String chatSessionId) throws IOException {
        requireOwner(username, chatSessionId);
        if (home != null) {
            Path snapshots = versionDirectory(username, chatSessionId);
            if (Files.isDirectory(snapshots)) {
                try (Stream<Path> files = Files.list(snapshots)) {
                    for (Path file : (Iterable<Path>) files::iterator) Files.delete(file);
                }
                Files.delete(snapshots);
            }
        }
        if (artifacts == null || !Files.exists(artifacts, LinkOption.NOFOLLOW_LINKS)) return;
        Path directory = artifacts.resolve(ownerKey(username, chatSessionId));
        if (Files.isSymbolicLink(artifacts) || Files.isSymbolicLink(directory)) {
            throw new IOException("截图目录不能是符号链接");
        }
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(file);
        }
    }

    @Scheduled(fixedDelay = 3600000)
    public synchronized int sweepExpiredArtifacts() throws IOException {
        if (artifacts == null || !Files.isDirectory(artifacts, LinkOption.NOFOLLOW_LINKS)) return 0;
        long cutoff = System.currentTimeMillis() - ARTIFACT_RETENTION_MILLIS;
        int removed = 0;
        try (java.nio.file.DirectoryStream<Path> directories = Files.newDirectoryStream(artifacts)) {
            for (Path directory : directories) {
                if (!directory.getFileName().toString().matches("[0-9a-f]{64}")
                        || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue;
                try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
                    for (Path file : files) {
                        if (file.getFileName().toString().matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.png")
                                && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                                && Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis() <= cutoff
                                && Files.deleteIfExists(file)) removed++;
                    }
                }
                try {
                    Files.deleteIfExists(directory);
                } catch (DirectoryNotEmptyException retained) {
                    // Keep younger artifacts and unrelated files.
                }
            }
        }
        return removed;
    }

    private void requireOwner(String username, String chatSessionId) {
        if (username == null || username.isEmpty() || chatSessionId == null || chatSessionId.isEmpty()) {
            throw new SecurityException("Office 操作需要登录用户和聊天会话");
        }
        SessionEntity session = sessions.findBySessionId(chatSessionId);
        if (session == null || !username.equals(session.getUsername())) {
            throw new SecurityException("聊天不存在或不属于当前用户");
        }
    }

    private static String ownerKey(String username, String chatSessionId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (username.length() + ":" + username + chatSessionId).getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder();
            for (byte b : digest) key.append(String.format("%02x", b & 255));
            return key.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void checkCancellation(AtomicBoolean cancelled) {
        RunCancellation.checkCurrent();
        if (cancelled.get()) throw new CancellationException("Office 操作已停止，请核对已接受的修改");
    }

    private static JSONObject failure(String code, String message) {
        JSONObject result = new JSONObject();
        result.put("success", false);
        result.put("code", code);
        result.put("message", message);
        return result;
    }

    /** One bounded line for the round-track failure envelope; never a stack dump. */
    private static String boundedReason(Exception failure) {
        String message = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
        message = message.replace('\r', ' ').replace('\n', ' ').trim();
        if (message.isEmpty()) message = failure.getClass().getSimpleName();
        return message.length() > 200 ? message.substring(0, 200) + "…" : message;
    }

    private static void validatePng(byte[] png) throws IOException {
        if (png.length < 24 || png.length > MAX_PNG_BYTES || png[0] != (byte) 137 || png[1] != 80
                || png[2] != 78 || png[3] != 71 || png[4] != 13 || png[5] != 10 || png[6] != 26 || png[7] != 10) {
            throw new IOException("Office 未返回有效 PNG");
        }
    }

    private static final class Worker {
        String owner;
        final String username;
        String chatSessionId;
        final Process process;
        final BufferedWriter input;
        final BlockingQueue<String> replies = new LinkedBlockingQueue<>(2);
        final ReentrantLock lock = new ReentrantLock();
        final AtomicBoolean stopSent = new AtomicBoolean();
        volatile boolean closing;
        int conflictStrikes;
        long lastUsedNanos;
        long sequence;
        JSONObject openParams;
        String participantId;
        JSONObject target;

        Worker(String owner, String username, String chatSessionId, Process process, long now) {
            this.owner = owner;
            this.username = username;
            this.chatSessionId = chatSessionId;
            this.process = process;
            this.lastUsedNanos = now;
            input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            Thread reader = new Thread(() -> {
                try (BufferedReader output = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = output.readLine()) != null) {
                        if (line.length() > 15 * 1024 * 1024 || !replies.offer(line)) break;
                    }
                } catch (IOException ignored) {
                    // The caller reports an interrupted worker connection.
                } finally {
                    replies.offer("");
                }
            }, "docsys-office-output");
            reader.setDaemon(true);
            reader.start();
            Thread errors = new Thread(() -> {
                try (java.io.InputStream stream = process.getErrorStream()) {
                    byte[] buffer = new byte[4096];
                    while (stream.read(buffer) != -1) { /* Never log document content or tickets. */ }
                } catch (IOException ignored) { /* Process shutdown closes the stream. */ }
            }, "docsys-office-errors");
            errors.setDaemon(true);
            errors.start();
        }

        /** The service holds lock across open and the following operation. */
        JSONObject call(String action, JSONObject params, AtomicBoolean cancelled) throws Exception {
            checkCancellation(cancelled);
            if (stopSent.get()) throw new CancellationException("Office 正在关闭");
            JSONObject request = new JSONObject();
            request.put("id", ++sequence);
            request.put("action", action);
            request.put("params", params);
            input.write(JSON.toJSONString(request, SerializerFeature.WriteMapNullValue));
            input.newLine();
            input.flush();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos("open".equals(action) ? 65 : 35);
            while (System.nanoTime() < deadline) {
                checkCancellation(cancelled);
                if (stopSent.get()) throw new CancellationException("Office 正在关闭");
                String line = replies.poll(100, TimeUnit.MILLISECONDS);
                checkCancellation(cancelled);
                if (stopSent.get()) throw new CancellationException("Office 正在关闭");
                if (line == null) {
                    if (!process.isAlive()) throw new IOException("Office 进程已退出");
                    continue;
                }
                if (line.isEmpty()) throw new IOException("Office 输出已关闭");
                JSONObject reply;
                try {
                    reply = JSON.parseObject(line);
                } catch (JSONException e) {
                    throw new IOException("Office 回执无效", e);
                }
                if (reply == null || !(reply.get("id") instanceof Number)
                        || reply.getLongValue("id") != sequence || !(reply.get("success") instanceof Boolean)
                        || (reply.getBooleanValue("success") && !(reply.get("data") instanceof JSONObject))
                        || (!reply.getBooleanValue("success") && !(reply.get("code") instanceof String))) {
                    throw new IOException("Office 回执不匹配");
                }
                checkCancellation(cancelled);
                return reply;
            }
            throw new IOException("Office 操作超时");
        }
    }
}
