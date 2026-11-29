package com.DocSystem.agent.controller;

import com.DocSystem.agent.office.OfficeFormat;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.office.OfficeSnapshotConversion;
import com.DocSystem.common.FileUtil;
import com.DocSystem.common.ActionContext;
import com.DocSystem.common.EVENT;
import com.DocSystem.common.Log;
import com.DocSystem.common.Path;
import com.DocSystem.common.RunResult;
import com.DocSystem.common.constants;
import com.DocSystem.common.entity.ReposAccess;
import com.DocSystem.entity.Doc;
import com.DocSystem.entity.DocAuth;
import com.DocSystem.entity.DocLock;
import com.DocSystem.entity.LogEntry;
import com.DocSystem.entity.Repos;
import com.DocSystem.entity.User;
import com.DocSystem.websocket.DocData;
import com.DocSystem.websocket.OfficeBase;
import com.DocSystem.websocket.RestoreAwareOfficeSocket;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import util.ReturnAjax;

/**
 * Authenticated form POSTs accepting vid, path, name; responses use AgentResponse.
 * changesIndex is the exclusive change offset of the last complete persisted save,
 * not an orgChanges file number and not an acknowledgement of unsent editor changes.
 * Snapshot bytes belong only in the server-side verification/storage path.
 */
@RestController
@RequestMapping("/agent/office")
public class OfficeDocumentController extends OfficeBase {
    private static final Semaphore SNAPSHOT_CONVERSION = new Semaphore(1);

    @PostMapping("/document-state")
    public AgentResponse documentState(@RequestParam(value = "vid", required = false) Integer vid,
            @RequestParam(value = "path", required = false) String path,
            @RequestParam(value = "name", required = false) String name, HttpServletRequest request,
            HttpServletResponse response) {
        return document(vid, path, name, request, response, false);
    }

    @PostMapping("/snapshot")
    public AgentResponse snapshot(@RequestParam(value = "vid", required = false) Integer vid,
            @RequestParam(value = "path", required = false) String path,
            @RequestParam(value = "name", required = false) String name, HttpServletRequest request,
            HttpServletResponse response) {
        return document(vid, path, name, request, response, true);
    }

    @PostMapping("/access")
    public AgentResponse access(@RequestParam("vid") Integer vid, @RequestParam("path") String path,
            @RequestParam("name") String name, HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "private, no-store");
        try {
            RoundFile file = roundFile(vid, path, name, request, response, false);
            JSONObject data = new JSONObject(true);
            data.put("editable", file.editable);
            return AgentResponse.ok(data);
        } catch (Failure failure) {
            return AgentResponse.error(failure.getMessage(), failure.code);
        }
    }

    @PostMapping("/editor-current")
    public AgentResponse editorCurrent(@RequestParam("vid") Integer vid, @RequestParam("path") String path,
            @RequestParam("name") String name, @RequestParam("key") String key,
            HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            roundFile(vid, path, name, request, response, false);
            boolean retired = RestoreAwareOfficeSocket.isRetired(key);
            if (retired) {
                Log.infoForOffice("editor-current 判定会话已失效(retired) vid:" + vid + " doc:[" + path + "][" + name + "] key:" + key);
            }
            return AgentResponse.ok(!retired);
        } catch (Failure failure) {
            return AgentResponse.error(failure.getMessage(), failure.code);
        }
    }

    @PostMapping("/round-version")
    public AgentResponse roundVersion(@RequestParam("vid") Integer vid, @RequestParam("path") String path,
            @RequestParam("name") String name, @RequestParam("action") String action,
            @RequestParam(value = "start", defaultValue = "{}") String start,
            @RequestParam(value = "participants", defaultValue = "[]") String participants,
            HttpServletRequest request, HttpServletResponse response) throws Exception {
        response.setHeader("Cache-Control", "private, no-store");
        boolean before = "before".equals(action);
        if (!before && !"after".equals(action)) return AgentResponse.error("未知的版本操作", "INVALID_PARAM");
        java.nio.file.Path temporary = null;
        try {
            RoundFile file = roundFile(vid, path, name, request, response, true);
            if (before && !file.downloadAllowed) throw new Failure(403, "NO_PERMISSION", "保存轮前副本需要文件下载权限");
            if (before) temporary = Files.createTempDirectory("docsys-office-snapshot-");
            JSONObject startPosition = before ? null : JSON.parseObject(start);
            JSONArray roundParticipants = JSON.parseArray(participants);
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(25);
            JSONObject result;
            while (true) {
                try {
                    synchronized (gDocDataSyncLock) {
                        try {
                            result = captureRoundPosition(file, temporary, startPosition, roundParticipants);
                        } finally { unlockEditors(file); }
                    }
                    break;
                } catch (Failure busy) {
                    if (System.nanoTime() >= deadline
                            || !("OFFICE_BUSY".equals(busy.code) || "OFFICE_SAVING".equals(busy.code))) throw busy;
                    Thread.sleep(250);
                }
            }
            if (before) {
                if (!roundFile(vid, path, name, request, response, true).downloadAllowed) {
                    throw new Failure(403, "NO_PERMISSION", "保存轮前副本需要文件下载权限");
                }
                // 引用式快照：只返回 dockey + changesIndex + docId，不转换 Office 文件
                // position.key 和 position.changesIndex 在 live 会话时由 capture() 填入
                JSONObject position = result.getJSONObject("position");
                JSONObject reference = new JSONObject(true);
                reference.put("docId", file.doc.getDocId());
                if (position != null && position.containsKey("key")) {
                    reference.put("dockey", position.getString("key"));
                    reference.put("changesIndex", position.getIntValue("changesIndex"));
                }
                result.put("reference", reference);
                result.remove("state");
            }
            return AgentResponse.ok(result);
        } catch (Failure failure) {
            return AgentResponse.error(failure.getMessage(), failure.code);
        } finally {
            cleanSnapshot(temporary);
        }
    }

    private JSONObject captureRoundPosition(RoundFile file, java.nio.file.Path temporary, JSONObject start,
            JSONArray participants) throws IOException {
        List<DocData> editors = unsavedEditors(file.doc);
        if (editors.size() > 1) throw new Failure(409, "OFFICE_STATE_UNAVAILABLE", "存在多个活动编辑版本");
        DocData editor = editors.isEmpty() ? null : editors.get(0);
        if (editor != null) lockEditor(file, editor);
        if (checkDocLocked(file.doc, DocLock.LOCK_TYPE_NORMAL, file.user, false)) {
            throw new Failure(409, "OFFICE_BUSY", "文档正在保存，请稍后重试");
        }
        Doc current = fsGetDoc(file.repos, file.doc);
        JSONObject state = editor == null ? null : capture(current, editor, format(current), temporary, true);
        JSONObject position = new JSONObject(true);
        position.put("repositoryVersion", RestoreAwareOfficeSocket.fileVersion(current));
        position.put("commitId", isFSM(file.repos) ? latestFileRestoreVersion(file.repos, current) : null);
        boolean live = editor != null && !isDocSaved(editor);
        if (live) {
            position.put("key", state.getString("documentKey"));
            position.put("changesIndex", state.getIntValue("changesIndex"));
        }
        File history = officeHistory(current);
        position.put("historyOffset", history.length());
        JSONObject result = new JSONObject(true);
        result.put("position", position);
        if (start == null) {
            if (state == null || !state.getBooleanValue("repositoryStale")) {
                Files.write(temporary.resolve("snapshot." + format(current)), repositoryBytes(file, current));
            }
            result.put("state", state);
        } else {
            JSONArray changes = savedChanges(history, start.getLongValue("historyOffset"));
            if (live) changes.addAll(state.getJSONArray("journal"));
            JSONArray edits = new JSONArray();
            boolean changed = !position.getString("repositoryVersion").equals(start.getString("repositoryVersion"));
            for (Object value : changes) {
                JSONObject edit = (JSONObject) value;
                if (!afterPosition(edit, start)) continue;
                changed = true;
                if (!participants.contains(edit.getString("useridoriginal"))) edits.add(journalEdit(edit));
            }
            result.put("changed", changed);
            result.put("duringEdits", edits);
        }
        return result;
    }

    private static File officeHistory(Doc doc) throws IOException {
        File history = new File(Path.getOfficeEditRootPath(doc), "history.txt");
        noSymlinks(new File(doc.getReposPath()).toPath(), history.toPath());
        return history;
    }

    // Closing the last editor appends the same journal entries to the document history.
    private static JSONArray savedChanges(File history, long offset) throws IOException {
        long length = history.length();
        if (offset < 0 || offset > length) throw new Failure(409, "OFFICE_CHANGES_INVALID", "协同编辑历史位置不一致");
        if (offset == length) return new JSONArray();
        byte[] records = new byte[Math.toIntExact(length - offset)];
        try (RandomAccessFile input = new RandomAccessFile(history, "r")) {
            input.seek(offset);
            input.readFully(records);
        }
        return JSON.parseArray("[" + new String(records, StandardCharsets.UTF_8) + "]");
    }

    private static boolean afterPosition(JSONObject edit, JSONObject position) {
        return edit.containsKey("orgChangeIndex") && (!edit.getString("docId").equals(position.getString("key"))
                || edit.getIntValue("startIndex") + edit.getIntValue("size") > position.getIntValue("changesIndex"));
    }

    private static JSONObject journalEdit(JSONObject edit) {
        return editRecord(edit.getString("userName"), edit.getLongValue("time"));
    }

    public AgentResponse restoreRound(JSONArray files, boolean force, HttpServletRequest request,
            HttpServletResponse response) throws Exception {
        List<RoundFile> plan = new ArrayList<>();
        for (Object value : files) {
            JSONObject saved = (JSONObject) value, target = saved.getJSONObject("target");
            RoundFile file;
            try {
                file = roundFile(target.getInteger("vid"), target.getString("path"), target.getString("name"), request, response, true);
            } catch (Failure failure) {
                return AgentResponse.error(failure.getMessage(), failure.code);
            }
            file.saved = saved;
            plan.add(file);
        }
        RestoreAwareOfficeSocket.LIFECYCLE.writeLock().lock();
        try {
            synchronized (gDocDataSyncLock) {
                try {
                    for (RoundFile file : plan) {
                        for (DocData editor : unsavedEditors(file.doc)) {
                            lockEditor(file, editor);
                            file.editors.put(editor, capture(file.doc, editor, format(file.doc), null, true));
                        }
                        lockRoundFile(file);
                        file.previousKey = buildOfficeEditorKey(fsGetDoc(file.repos, file.doc));
                    }
                    JSONArray conflicts = new JSONArray();
                    for (RoundFile file : plan) {
                        JSONObject conflict = preflightRestore(file);
                        if (conflict != null) conflicts.add(conflict);
                    }
                    if (!force && !conflicts.isEmpty()) {
                        JSONObject data = new JSONObject(true);
                        data.put("conflicts", conflicts);
                        return AgentResponse.error("恢复会同时丢掉本轮期间或之后的其他编辑。请核对后再确认。", "CONFLICT").withData(data);
                    }
                    // Materialize every target before changing any repository file.
                    // 引用式快照：从 Editor.bin + changes 现场转换（而非读取预转换文件）
                    for (RoundFile file : plan) {
                        Long docId = file.saved.getLong("docId");
                        String dockey = file.saved.getString("dockey");
                        Integer changesIndex = file.saved.getInteger("changesIndex");
                        if (docId == null || dockey == null || changesIndex == null) {
                            throw new Failure(409, "OFFICE_SNAPSHOT_UNAVAILABLE",
                                    "快照引用缺失（docId/dockey/changesIndex），可能 OfficeEdit 数据已被清理");
                        }
                        java.nio.file.Path editDir = java.nio.file.Paths.get(
                                Path.getOfficeEditPath(dockey, file.doc));
                        java.nio.file.Path editorBin = editDir.resolve("data/Editor.bin");
                        if (!java.nio.file.Files.isRegularFile(editorBin)) {
                            throw new Failure(409, "OFFICE_SNAPSHOT_UNAVAILABLE",
                                    "OfficeEdit 数据已被清理（" + editorBin + "），无法撤销到编辑前状态");
                        }
                        java.nio.file.Path temporary = java.nio.file.Files.createTempDirectory("docsys-office-restore-");
                        try {
                            // 拷贝 Editor.bin 和 changes 到临时目录（转换器需要的目录结构）
                            java.nio.file.Files.createDirectories(temporary.resolve("data/changes"));
                            java.nio.file.Files.copy(editorBin, temporary.resolve("data/Editor.bin"),
                                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                            java.nio.file.Path changesDir = editDir.resolve("data/changes");
                            if (java.nio.file.Files.isDirectory(changesDir)) {
                                try (java.util.stream.Stream<java.nio.file.Path> entries = java.nio.file.Files.list(changesDir)) {
                                    for (java.nio.file.Path entry : (Iterable<java.nio.file.Path>) entries::iterator) {
                                        String fileName = entry.getFileName().toString();
                                        if (!fileName.startsWith("changes") || !fileName.endsWith(".json")) continue;
                                        java.nio.file.Files.copy(entry, temporary.resolve("data/changes").resolve(fileName),
                                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                                    }
                                }
                            }
                            // 转换
                            String fmt = format(file.doc).toLowerCase();
                            OfficeSnapshotConversion.convert(dockey, temporary, fmt, 0, changesIndex, getOfficeEditorPath());
                            java.nio.file.Path snapshotFile = temporary.resolve("snapshot." + fmt);
                            file.restoreBytes = java.nio.file.Files.readAllBytes(snapshotFile);
                        } finally {
                            FileUtil.delDir(temporary.toFile().getAbsolutePath());
                        }
                        if (file.restoreBytes == null || file.restoreBytes.length == 0) {
                            throw new Failure(409, "OFFICE_SNAPSHOT_UNAVAILABLE", "快照转换结果为空");
                        }
                    }
                    List<RoundFile> attempted = new ArrayList<>();
                    JSONArray restored = new JSONArray();
                    try {
                        for (RoundFile file : plan) {
                            restored.add(restoreFile(file, request, attempted));
                        }
                    } catch (Exception failure) {
                        Log.infoForOffice("restoreFile 失败: " + failure.getClass().getName() + ": " + failure.getMessage()
                                + (failure.getCause() != null ? " cause: " + failure.getCause() : ""));
                        for (int i = attempted.size() - 1; i >= 0; i--) {
                            RoundFile file = attempted.get(i);
                            try { saveRoundBytes(file, file.currentBytes, "恢复未完成，保留恢复前文件", request); }
                            catch (Exception compensation) { failure.addSuppressed(compensation); }
                        }
                        errorLog(failure);
                        return AgentResponse.error("整轮恢复未取得完整回执，请先核对所有文件和历史。", "RESTORE_NOT_VERIFIED");
                    }
                    for (RoundFile file : plan) retireEditors(file);
                    JSONObject data = new JSONObject(true);
                    data.put("files", restored);
                    data.put("message", "已将 " + restored.size() + " 个文件恢复到 AI 本轮修改前的版本。");
                    return AgentResponse.ok(data);
                } catch (Failure failure) {
                    return AgentResponse.error(failure.getMessage(), failure.code);
                } finally {
                    for (RoundFile file : plan) {
                        if (file.locked) unlockDoc(file.doc, DocLock.LOCK_TYPE_FORCE, file.user);
                        unlockEditors(file);
                    }
                }
            }
        } finally {
            RestoreAwareOfficeSocket.LIFECYCLE.writeLock().unlock();
        }
    }

    private RoundFile roundFile(Integer vid, String path, String name, HttpServletRequest request,
            HttpServletResponse response, boolean writing) throws IOException {
        path = path.isEmpty() || path.endsWith("/") ? path : path + "/";
        validateLocator(path, name);
        OfficeFormat format = OfficeFormat.ofFile(name);
        if (writing && format.readable && !format.writable) {
            throw new Failure(400, OfficeFormat.READ_ONLY_CODE, OfficeFormat.READ_ONLY_MESSAGE);
        }
        if (!format.readable) {
            throw new Failure(400, "INVALID_PARAM", "不支持此文件格式");
        }
        HttpSession session = request.getSession(false);
        ReturnAjax rt = new ReturnAjax();
        if (session == null || !(session.getAttribute("login_user") instanceof User)) {
            throw new Failure(401, "NOT_LOGIN", "请先登录");
        }
        ReposAccess access = checkAndGetAccessInfo(null, session, request, response, vid, path, name, true, rt);
        if (access == null) throw new Failure(403, "NO_PERMISSION", "无权访问此仓库");
        Repos repos = getReposEx(vid);
        if (repos == null || systemDisabled != 0 || repos.disabled != null || repos.isBusy) {
            throw new Failure(409, "REPOS_UNAVAILABLE", "仓库当前不可用");
        }
        Doc doc = buildBasicDoc(vid, null, null, Path.getReposPath(repos), path, name, null, 1,
                true, Path.getReposRealPath(repos), Path.getReposVirtualPath(repos), null, null);
        User user = access.getAccessUser();
        DocAuth auth = getUserDocAuthWithMask(repos, user.getId(), doc, access.getAuthMask());
        if (auth == null || !Integer.valueOf(1).equals(auth.getAccess())
                || !checkHiddenFileAccess(repos, doc, rt) || !checkUserAccessPwd(repos, doc, session, rt)) {
            throw new Failure(403, "NO_PERMISSION", "没有该文件的访问权限");
        }
        boolean editable = Integer.valueOf(1).equals(auth.getEditEn());
        if (writing && !editable) throw new Failure(403, "NO_EDIT_PERMISSION", "没有该文件的编辑权限");
        localFile(doc);
        Doc current = fsGetDoc(repos, doc);
        if (!Integer.valueOf(1).equals(current.getType())) throw new Failure(404, "DOC_NOT_FOUND", "文档不存在");
        return new RoundFile(repos, current, user, Integer.valueOf(1).equals(auth.getDownloadEn()), editable);
    }

    private List<DocData> unsavedEditors(Doc doc) {
        List<DocData> editors = new ArrayList<>();
        for (DocData candidate : gDocDataMap.values()) {
            if (isFileEditor(doc, candidate) && !isDocSaved(candidate)) editors.add(candidate);
        }
        return editors;
    }

    private static boolean isFileEditor(Doc doc, DocData editor) {
        return sameDocument(doc, editor.doc) && Boolean.TRUE.equals(editor.isOriginDoc) && editor.dockey.matches("-?\\d+");
    }

    private void lockEditor(RoundFile file, DocData editor) {
        String key = editor.dockey;
        if (!lockOfficeEditBasic(editor, superOfficeUser, editor.syncLock,
                "Office round version", "docData.syncLock" + key, 10 * 60 * 1000, 0, 1)) {
            throw new Failure(409, "OFFICE_BUSY", "文档正在处理，请稍后重试");
        }
        file.editors.put(editor, null);
    }

    private void unlockEditors(RoundFile file) {
        for (DocData editor : file.editors.keySet()) {
            unlockOfficeEdit(editor, superOfficeUser, "docData.syncLock" + editor.dockey);
        }
        file.editors.clear();
    }

    private void lockRoundFile(RoundFile file) {
        ReturnAjax rt = new ReturnAjax();
        // The Office sync lock fences the coauthoring session, while the document lock fences normal writers.
        synchronized (syncLock) {
            if (checkDocLocked(file.doc, DocLock.LOCK_TYPE_NORMAL, file.user, false, rt)) {
                throw new Failure(409, "DOC_LOCKED", rt.getMsgInfo());
            }
            if (lockDoc(file.doc, DocLock.LOCK_TYPE_FORCE, 10 * 60 * 1000, coEditUser, rt,
                    false, "Office round restore", EVENT.revertDoc) == null) {
                throw new Failure(409, "DOC_LOCKED", rt.getMsgInfo());
            }
            file.locked = true;
        }
    }

    private JSONObject preflightRestore(RoundFile file) throws Exception {
        Doc current = fsGetDoc(file.repos, file.doc);
        JSONObject after = file.saved.getJSONObject("after");
        file.currentBytes = repositoryBytes(file, current);
        String version = RestoreAwareOfficeSocket.fileVersion(current);
        JSONArray later = new JSONArray();
        later.addAll(file.saved.getJSONArray("duringEdits"));
        JSONArray changes = savedChanges(officeHistory(current), after.getLongValue("historyOffset"));
        boolean positionPresent = after.getIntValue("changesIndex") == 0;
        for (JSONObject state : file.editors.values()) {
            if (!state.getBooleanValue("repositoryStale")) continue;
            changes.addAll(state.getJSONArray("journal"));
            if (state.getString("documentKey").equals(after.getString("key"))
                    && state.getIntValue("changesIndex") >= after.getIntValue("changesIndex")) positionPresent = true;
        }
        for (Object value : changes) {
            JSONObject edit = (JSONObject) value;
            if (afterPosition(edit, after)) later.add(journalEdit(edit));
        }
        String key = after.getString("key");
        JSONObject save = key == null ? new JSONObject() : readSessionSave(current, key);
        boolean sameSessionSave = after.getString("repositoryVersion").equals(save.getString("previousVersion"));
        positionPresent |= sameSessionSave && save.getIntValue("changesIndex") >= after.getIntValue("changesIndex");
        boolean versionChanged = !version.equals(after.getString("repositoryVersion"))
                && !(sameSessionSave && version.equals(save.getString("version")));
        if (isFSM(file.repos)) {
            String commit = after.getString("commitId");
            List<LogEntry> history = getCommitHistoryEx(file.repos, current, 10000, null, HistoryType_RealDoc);
            if (history != null) for (LogEntry edit : history) {
                if (edit.getCommitId().equals(commit)) break;
                if (sameSessionSave && RestoreAwareOfficeSocket.isSessionCommit(edit, save)) continue;
                later.add(editRecord(edit.getCommitUser(), edit.getCommitTime()));
            }
        }
        if (!versionChanged && positionPresent && later.isEmpty()) return null;
        if (later.isEmpty()) {
            Doc metadata = dbGetDoc(file.repos, current, false);
            later.add(editRecord(metadata == null ? null : metadata.getLatestEditorName(), current.getLatestEditTime()));
        }
        JSONObject result = new JSONObject(true);
        result.put("target", file.saved.getJSONObject("target"));
        result.put("laterEdits", later);
        return result;
    }

    private static JSONObject readSessionSave(Doc doc, String key) throws IOException {
        java.nio.file.Path receipt = RestoreAwareOfficeSocket.sessionSaveReceipt(doc, key);
        noSymlinks(new File(doc.getReposPath()).toPath(), receipt);
        return Files.exists(receipt) ? JSON.parseObject(new String(Files.readAllBytes(receipt), StandardCharsets.UTF_8)) : new JSONObject();
    }

    private static JSONObject editRecord(String user, long time) {
        JSONObject edit = new JSONObject(true);
        edit.put("user", user); edit.put("time", time);
        return edit;
    }

    private JSONObject restoreFile(RoundFile file, HttpServletRequest request, List<RoundFile> attempted) throws Exception {
        JSONObject receipt = new JSONObject(true);
        receipt.put("target", file.saved.getJSONObject("target"));
        receipt.put("previousVersion", RestoreAwareOfficeSocket.fileVersion(fsGetDoc(file.repos, file.doc)));
        receipt.put("restoredVersion", file.saved.getString("before") != null
                ? file.saved.getString("before") : "reference-based");
        attempted.add(file);
        receipt.put("newVersion", saveRoundBytes(file, file.restoreBytes, "恢复至 AI 本轮修改前", request));
        return receipt;
    }

    private String saveRoundBytes(RoundFile file, byte[] bytes, String message, HttpServletRequest request) throws Exception {
        ReturnAjax rt = new ReturnAjax();
        ActionContext context = buildBasicActionContext(getRequestIpAddress(request), file.user,
                "revertDocHistory", "revertDocHistory", message, null, file.repos, file.doc, null, null);
        context.commitId = generateCommitId(file.repos, file.doc, System.currentTimeMillis());
        context.commitMsg = message; context.commitUser = file.user.getName();
        if (!writeFileRestoreVersion(file.repos, file.doc, bytes, context, rt)) {
            throw new IOException("Could not save restored file: " + rt.getMsgInfo());
        }
        return RestoreAwareOfficeSocket.fileVersion(fsGetDoc(file.repos, file.doc));
    }

    private void retireEditors(RoundFile file) {
        RestoreAwareOfficeSocket.retire(file.previousKey);
        String roundKey = file.saved.getJSONObject("after").getString("key");
        if (roundKey != null) RestoreAwareOfficeSocket.retire(roundKey);
        for (DocData editor : gDocDataMap.values()) {
            if (!isFileEditor(file.doc, editor)) continue;
            RestoreAwareOfficeSocket.retire(editor.dockey);
            if (redisEn) redisClient.getBucket("docData.isSaved" + editor.dockey).set(true);
            else editor.isSaved = true;
            clearOfficeEditUsers(editor);
            Log.infoForOffice("Round restore retired key " + editor.dockey + " for " + file.doc.getName());
        }
        unlockDoc(file.doc, DocLock.LOCK_TYPE_COEDIT, coEditUser);
    }

    private byte[] repositoryBytes(RoundFile file, Doc current) throws IOException {
        if (current.getSize() > 64L * 1024 * 1024) throw new Failure(413, "OFFICE_SNAPSHOT_TOO_LARGE", "文件超过 64 MiB");
        byte[] bytes = readRealDocData(file.repos, current);
        if (bytes == null) throw new IOException("Office file could not be read");
        return bytes;
    }

    private static class RoundFile {
        final Repos repos;
        final Doc doc;
        final User user;
        final boolean downloadAllowed;
        final boolean editable;
        final Map<DocData, JSONObject> editors = new LinkedHashMap<>();
        boolean locked;
        JSONObject saved;
        String previousKey;
        byte[] currentBytes, restoreBytes;

        RoundFile(Repos repos, Doc doc, User user, boolean downloadAllowed, boolean editable) {
            this.repos = repos; this.doc = doc; this.user = user; this.downloadAllowed = downloadAllowed; this.editable = editable;
        }
    }

    private AgentResponse document(Integer vid, String path, String name, HttpServletRequest request,
            HttpServletResponse response, boolean snapshot) {
        response.setHeader("Cache-Control", "private, no-store");
        java.nio.file.Path temporary = null;
        try {
            HttpSession session = request.getSession(false);
            Object login = session == null ? null : session.getAttribute("login_user");
            if (!(login instanceof User) || ((User) login).getId() == null) {
                throw new Failure(401, "NOT_LOGIN", "请先登录");
            }
            if (vid == null || vid <= 0 || name == null) {
                throw new Failure(400, "INVALID_PARAM", "需要 vid、仓库相对 path 和 name");
            }
            if (path == null) path = "";
            validateLocator(path, name);
            if (!path.isEmpty() && !path.endsWith("/")) path += "/";
            OfficeFormat capability = OfficeFormat.ofFile(name);
            String format = capability.extension();
            if (capability.readable && !capability.writable) {
                throw new Failure(400, OfficeFormat.READ_ONLY_CODE, OfficeFormat.READ_ONLY_MESSAGE);
            }
            if (!capability.writable) {
                throw new Failure(400, "INVALID_PARAM", "仅支持 PPTX、DOCX、XLSX");
            }
            ReturnAjax result = new ReturnAjax();
            ReposAccess access = checkAndGetAccessInfo(null, session, request, response,
                    vid, path, name, true, result);
            if (access == null || access.getAccessUser() == null
                    || !Objects.equals(((User) login).getId(), access.getAccessUser().getId())) {
                throw new Failure(403, "NO_PERMISSION", "无权访问此仓库");
            }
            Repos repos = getReposEx(vid);
            if (repos == null) throw new Failure(404, "REPOS_NOT_FOUND", "仓库不存在");
            // Same availability checks as reposCheck, without its ReturnAjax response write.
            if (systemDisabled != 0 || repos.disabled != null || repos.isBusy) {
                throw new Failure(409, "REPOS_UNAVAILABLE", "仓库当前不可用");
            }
            Doc doc = buildBasicDoc(vid, null, null, Path.getReposPath(repos), path, name, null, 1,
                    true, Path.getReposRealPath(repos), Path.getReposVirtualPath(repos), null, null);
            if (!checkHiddenFileAccess(repos, doc, result)) {
                throw new Failure(403, "NO_PERMISSION", "无权访问此文档");
            }
            DocAuth permissions = getUserDocAuthWithMask(repos, ((User) login).getId(), doc, access.getAuthMask());
            if (permissions == null || !Integer.valueOf(1).equals(permissions.getAccess())
                    || (snapshot && !Integer.valueOf(1).equals(permissions.getDownloadEn()))
                    || !checkUserAccessPwd(repos, doc, session, result)) {
                throw new Failure(403, "NO_PERMISSION", snapshot ? "需要文档读取及下载权限" : "没有该文件的访问权限");
            }
            localFile(doc);
            Doc existing = fsGetDoc(repos, doc);
            if (existing == null || !Integer.valueOf(1).equals(existing.getType())) {
                throw new Failure(404, "DOC_NOT_FOUND", "文档不存在");
            }
            if (snapshot) temporary = Files.createTempDirectory("docsys-office-snapshot-");
            JSONObject state;
            // Serializes with local session creation/removal, including the no-session case.
            synchronized (gDocDataSyncLock) {
                doc = fsGetDoc(repos, doc);
                if (doc == null || !Integer.valueOf(1).equals(doc.getType())) {
                    throw new Failure(404, "DOC_NOT_FOUND", "文档不存在");
                }
                String key = buildOfficeEditorKey(doc);
                DocData active = getDocData(key);
                if (active != null && !sameDocument(doc, active.doc)) {
                    throw new Failure(409, "OFFICE_DOCUMENT_MISMATCH", "编辑会话与文档不匹配");
                }
                for (DocData candidate : gDocDataMap.values()) {
                    if (sameDocument(doc, candidate.doc) && Boolean.TRUE.equals(candidate.isOriginDoc)
                            && candidate.dockey.matches("-?\\d+") && !isDocSaved(candidate)) {
                        if (active != null && active != candidate && !isDocSaved(active)) {
                            throw new Failure(409, "OFFICE_STATE_UNAVAILABLE", "存在多个编辑版本");
                        }
                        active = candidate;
                        key = candidate.dockey;
                    }
                }
                if (active == null) {
                    // A remote session cannot be ruled out from this process's local map.
                    if (redisEn) throw new Failure(409, "OFFICE_STATE_UNAVAILABLE", "本机缺少可核验的编辑会话状态");
                    java.nio.file.Path cache = new File(Path.getOfficeEditPath(key, doc)).toPath();
                    noSymlinks(new File(doc.getReposPath()).toPath(), cache.resolve("orgChanges"));
                    Journal journal = readJournal(cache.resolve("orgChanges"), key);
                    if (journal.files != 0 || Files.exists(new File(Path.getOfficeEditRootPath(doc), "saveFailed.flag").toPath())) {
                        throw new Failure(409, "OFFICE_STATE_UNAVAILABLE", "存在尚未核验的协同增量");
                    }
                    state = state(key, format, 0, "REPOSITORY_CURRENT", false, new JSONArray());
                    if (snapshot) Files.copy(localFile(doc), temporary.resolve("snapshot." + format));
                } else {
                    String lockName = "docData.syncLock" + key;
                    if (!lockOfficeEditBasic(active, superOfficeUser, active.syncLock,
                            "Agent Office snapshot", lockName, 10 * 60 * 1000, 0, 1)) {
                        throw new Failure(409, "OFFICE_BUSY", "文档正在处理，请稍后重试");
                    }
                    try {
                        state = capture(doc, active, format, temporary, false);
                    } finally {
                        unlockOfficeEdit(active, superOfficeUser, lockName);
                    }
                }
            }
            if (snapshot) {
                byte[] bytes = snapshotBytes(state, temporary, format);
                state.put("sha256", DigestUtils.sha256Hex(bytes));
                state.put("bytes", bytes.length);
                state.put("snapshotBase64", Base64.getEncoder().encodeToString(bytes));
            }
            // Conversion can outlive a permission change or logout; recheck before disclosure.
            Object currentLogin = session.getAttribute("login_user");
            if (!(currentLogin instanceof User) || !Objects.equals(((User) login).getId(), ((User) currentLogin).getId()))
                throw new Failure(401, "NOT_LOGIN", "登录状态已变更");
            DocAuth currentPermissions = getUserDocAuthWithMask(repos, ((User) login).getId(), doc, access.getAuthMask());
            if (systemDisabled != 0 || repos.disabled != null || repos.isBusy
                    || !checkHiddenFileAccess(repos, doc, result) || currentPermissions == null
                    || !Integer.valueOf(1).equals(currentPermissions.getAccess())
                    || (snapshot && !Integer.valueOf(1).equals(currentPermissions.getDownloadEn()))
                    || !checkUserAccessPwd(repos, doc, session, result))
                throw new Failure(403, "NO_PERMISSION", "文档访问权限已变更");
            return AgentResponse.ok(state);
        } catch (Failure e) {
            response.setStatus(e.httpStatus);
            return AgentResponse.error(e.getMessage(), e.code);
        } catch (Exception e) {
            errorLog(e);
            response.setStatus(500);
            return AgentResponse.error("无法核验 Office 文档状态", "OFFICE_SNAPSHOT_FAILED");
        } finally {
            cleanSnapshot(temporary);
        }
    }

    private static String format(Doc doc) {
        return OfficeFormat.ofFile(doc.getName()).extension();
    }

    private byte[] snapshotBytes(JSONObject state, java.nio.file.Path temporary, String format) throws IOException {
        if (state != null && state.getBooleanValue("repositoryStale")) {
            if (!SNAPSHOT_CONVERSION.tryAcquire()) {
                throw new Failure(409, "OFFICE_CONVERSION_BUSY", "快照转换正在处理，请稍后重试");
            }
            try {
                if (!convertSnapshot(state.getString("documentKey"), temporary, format)) {
                    throw new Failure(502, "OFFICE_CONVERSION_FAILED", "协同快照转换失败");
                }
            } finally { SNAPSHOT_CONVERSION.release(); }
        }
        java.nio.file.Path output = temporary.resolve("snapshot." + format);
        if (!Files.isRegularFile(output) || Files.size(output) == 0) {
            throw new Failure(502, "OFFICE_CONVERSION_FAILED", "未生成有效快照文件");
        }
        if (Files.size(output) > 64L * 1024 * 1024) {
            throw new Failure(413, "OFFICE_SNAPSHOT_TOO_LARGE", "快照超过 64 MiB");
        }
        return Files.readAllBytes(output);
    }

    private void cleanSnapshot(java.nio.file.Path temporary) {
        if (temporary == null) return;
        try {
            Files.walkFileTree(temporary, new SimpleFileVisitor<java.nio.file.Path>() {
                @Override public FileVisitResult visitFile(java.nio.file.Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(java.nio.file.Path dir, IOException error) throws IOException {
                    if (error != null) throw error;
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) { errorLog(e); }
    }

    private JSONObject capture(Doc doc, DocData active, String format, java.nio.file.Path temporary,
            boolean includeJournal) throws IOException {
        // saveChanges releases syncLock before writing; the save lock covers every fragment.
        Object saving = redisEn ? redisClient.getMap("docData.locksMap" + active.dockey).get("save")
                : active.locksMap.get("save");
        if (saving != null) throw new Failure(409, "OFFICE_SAVING", "协同增量正在保存，请稍后重试");
        if (!sameDocument(doc, active.doc) || isCiriticalError(active)) {
            throw new Failure(409, "OFFICE_STATE_UNAVAILABLE", "协同文档状态不可核验");
        }
        java.nio.file.Path cache = new File(Path.getOfficeEditPath(active.dockey, doc)).toPath();
        noSymlinks(new File(doc.getReposPath()).toPath(), cache.resolve("orgChanges"));
        Journal journal = readJournal(cache.resolve("orgChanges"), active.dockey);
        Integer memoryIndex = redisEn ? (Integer) redisClient.getMap("docData.changesIndex").get(active.dockey)
                : active.changesIndex;
        if (memoryIndex != null && memoryIndex != journal.totalChanges)
            throw new Failure(409, "OFFICE_CHANGES_INVALID", "协同增量内存与磁盘水位不一致");
        boolean saved = isDocSaved(active);
        boolean pending = journal.lastComplete + 1 < journal.files;
        String status = saved || journal.files == 0 ? "REPOSITORY_CURRENT"
                : pending ? "COLLABORATIVE_PENDING" : "COLLABORATIVE_SAVED";
        JSONObject state = state(active.dockey, format, journal.changesIndex, status,
                !saved && journal.files > 0, buildJsonArrayForParticipants(active.dockey, active));
        if (pending && !saved && includeJournal) throw new Failure(409, "OFFICE_SAVING", "协同增量正在保存，请稍后重试");
        if (includeJournal) state.put("journal", journal.entries);
        if (temporary == null) return state;
        if (pending && !saved) throw new Failure(409, "OFFICE_SAVE_INCOMPLETE", "协同增量尚未完整保存");
        if (saved || journal.files == 0) {
            if (!includeJournal) Files.copy(localFile(doc), temporary.resolve("snapshot." + format));
            return state;
        }
        java.nio.file.Path input = Files.createDirectories(temporary.resolve("data"));
        noSymlinks(new File(doc.getReposPath()).toPath(), cache.resolve("data/Editor.bin"));
        Files.copy(cache.resolve("data/Editor.bin"), input.resolve("Editor.bin"));
        java.nio.file.Path media = cache.resolve("data/media");
        if (Files.exists(media, LinkOption.NOFOLLOW_LINKS)) copyTree(media, input.resolve("media"));
        java.nio.file.Path org = Files.createDirectories(temporary.resolve("orgChanges"));
        for (int i = 0; i <= journal.lastComplete; i++) {
            Files.copy(cache.resolve("orgChanges/" + i + ".orgChanges"), org.resolve(i + ".orgChanges"));
        }
        java.nio.file.Path changes = Files.createDirectories(input.resolve("changes"));
        String generated = generateChangesFromOrgChangesEx(org + File.separator, changes + File.separator, journal.lastComplete);
        if (generated == null) throw new Failure(500, "OFFICE_CHANGES_INVALID", "无法生成完整增量");
        // The inherited generator stops silently on the first failed copy.
        for (int i = 0; i <= journal.lastComplete; i++) {
            if (!Files.isRegularFile(changes.resolve("changes" + i + ".json"))) {
                throw new Failure(500, "OFFICE_CHANGES_INVALID", "快照增量不完整");
            }
        }
        return state;
    }

    protected boolean convertSnapshot(String key, java.nio.file.Path temporary, String format) {
        int from;
        int to;
        switch (format) {
            case "pptx":
                from = constants.AVS_OFFICESTUDIO_FILE_CANVAS_PRESENTATION;
                to = constants.AVS_OFFICESTUDIO_FILE_PRESENTATION_PPTX;
                break;
            case "docx":
                from = constants.AVS_OFFICESTUDIO_FILE_CANVAS_WORD;
                to = constants.AVS_OFFICESTUDIO_FILE_DOCUMENT_DOCX;
                break;
            case "xlsx":
                from = constants.AVS_OFFICESTUDIO_FILE_CANVAS_SPREADSHEET;
                to = constants.AVS_OFFICESTUDIO_FILE_SPREADSHEET_XLSX;
                break;
            default: throw new IllegalArgumentException("Unsupported Office snapshot format");
        }
        // The existing C++ converter already runs x2t in a separate process.
        if (isOnlyOfficeUsed) {
            return saveBinToOfficeFile(key, temporary.resolve("data/Editor.bin").toString(),
                    temporary + File.separator, "snapshot." + format,
                    temporary.resolve("data/changes") + File.separator, from, to, new RunResult());
        }
        try {
            OfficeSnapshotConversion.convert(key, temporary, format, from, to, getOfficeEditorPath());
            return true;
        } catch (OfficeSnapshotConversion.Failure e) {
            int status = "OFFICE_CONVERSION_TIMEOUT".equals(e.code) ? 504
                    : "OFFICE_CONVERSION_CANCELLED".equals(e.code) ? 409 : 502;
            throw new Failure(status, e.code, e.getMessage());
        }
    }

    private static JSONObject state(String key, String format, int index, String status, boolean stale, JSONArray participants) {
        int editors = 0;
        for (int i = 0; i < participants.size(); i++) {
            JSONObject user = participants.getJSONObject(i);
            if (!user.getBooleanValue("view") && !user.getBooleanValue("isCloseCoAuthoring")) editors++;
        }
        JSONObject editing = new JSONObject();
        editing.put("participants", participants.size());
        editing.put("editors", editors);
        JSONObject state = new JSONObject();
        state.put("documentKey", key);
        state.put("format", format);
        state.put("changesIndex", index);
        state.put("status", status);
        state.put("repositoryStale", stale);
        state.put("repositoryUpdated", !stale);
        state.put("source", stale ? "COLLABORATIVE_SNAPSHOT" : "REPOSITORY_FILE");
        state.put("editing", editing);
        return state;
    }

    private static Journal readJournal(java.nio.file.Path directory, String key) throws IOException {
        Journal journal = new Journal();
        if (!Files.exists(directory)) return journal;
        File[] files = directory.toFile().listFiles((dir, name) -> name.matches("\\d+\\.orgChangesInfo"));
        if (files == null) throw new IOException("Cannot list Office changes");
        journal.files = files.length;
        int next = 0;
        boolean inSave = false;
        for (int i = 0; i < journal.files; i++) {
            java.nio.file.Path infoFile = directory.resolve(i + ".orgChangesInfo");
            java.nio.file.Path changesFile = directory.resolve(i + ".orgChanges");
            noSymlinks(directory, infoFile);
            noSymlinks(directory, changesFile);
            JSONObject info = JSON.parseObject(new String(Files.readAllBytes(infoFile), StandardCharsets.UTF_8));
            JSONArray changes = JSON.parseArray(new String(Files.readAllBytes(changesFile), StandardCharsets.UTF_8));
            if (info == null || changes == null || !key.equals(info.getString("docId"))
                    || !Integer.valueOf(i).equals(info.getInteger("orgChangeIndex"))
                    || !Integer.valueOf(next).equals(info.getInteger("startIndex"))
                    || !Integer.valueOf(changes.size()).equals(info.getInteger("size")) || changes.isEmpty()) {
                throw new Failure(409, "OFFICE_CHANGES_INVALID", "协同增量内容或身份不一致");
            }
            if (!(info.get("isStart") instanceof Boolean) || !(info.get("isEnd") instanceof Boolean)
                    || info.getBooleanValue("isStart") == inSave)
                throw new Failure(409, "OFFICE_CHANGES_INVALID", "协同保存分片边界不完整");
            journal.entries.add(info);
            inSave = !info.getBooleanValue("isEnd");
            next += changes.size();
            if (info.getBooleanValue("isEnd")) {
                journal.lastComplete = i;
                journal.changesIndex = next;
            }
        }
        journal.totalChanges = next;
        java.nio.file.Path watermark = directory.resolve("changesIndex");
        noSymlinks(directory, watermark);
        int persisted = Files.exists(watermark)
                ? Integer.parseInt(new String(Files.readAllBytes(watermark), StandardCharsets.UTF_8).trim()) : 0;
        if (persisted != journal.changesIndex) throw new Failure(409, "OFFICE_CHANGES_INVALID", "协同增量水位不一致");
        // Orphan data must not turn an unconfirmed save into a repository snapshot.
        File[] data = directory.toFile().listFiles((dir, name) -> name.matches("\\d+\\.orgChanges"));
        if (data == null || data.length != journal.files) throw new Failure(409, "OFFICE_CHANGES_INVALID", "协同增量文件不完整");
        return journal;
    }

    private static void validateLocator(String path, String name) {
        String combined = path + "/" + name;
        if (name.isEmpty() || name.contains("/") || path.startsWith("/")
                || combined.matches("(?s).*[\\\\:%\\x00-\\x1f\\x7f].*")) {
            throw new Failure(400, "INVALID_PARAM", "需要合法的仓库相对路径");
        }
        String directory = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        for (String part : (directory.isEmpty() ? name : directory + "/" + name).split("/", -1)) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw new Failure(400, "INVALID_PARAM", "需要合法的仓库相对路径");
            }
        }
    }

    private static java.nio.file.Path localFile(Doc doc) throws IOException {
        java.nio.file.Path root = new File(doc.getLocalRootPath()).toPath().toAbsolutePath().normalize();
        java.nio.file.Path file = root.resolve(doc.getPath()).resolve(doc.getName()).normalize();
        noSymlinks(root, file);
        return file;
    }

    private static void noSymlinks(java.nio.file.Path root, java.nio.file.Path file) throws IOException {
        root = root.toAbsolutePath().normalize();
        file = file.toAbsolutePath().normalize();
        if (!file.startsWith(root)) throw new Failure(403, "NO_PERMISSION", "非法文件路径");
        java.nio.file.Path current = root;
        for (java.nio.file.Path part : root.relativize(file)) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) throw new Failure(403, "NO_PERMISSION", "不允许通过链接读取其他文件");
        }
    }

    private static boolean sameDocument(Doc a, Doc b) {
        return a != null && b != null && Objects.equals(a.getVid(), b.getVid())
                && Objects.equals(a.getDocId(), b.getDocId()) && Objects.equals(a.getPath(), b.getPath())
                && Objects.equals(a.getName(), b.getName()) && Objects.equals(a.getLocalRootPath(), b.getLocalRootPath())
                && Objects.equals(a.getReposPath(), b.getReposPath());
    }

    private static void copyTree(java.nio.file.Path source, java.nio.file.Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<java.nio.file.Path>() {
            @Override public FileVisitResult preVisitDirectory(java.nio.file.Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(java.nio.file.Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isSymbolicLink() || !attrs.isRegularFile()) throw new Failure(403, "NO_PERMISSION", "非法媒体文件");
                Files.copy(file, target.resolve(source.relativize(file)));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static class Journal {
        final JSONArray entries = new JSONArray();
        int files;
        int lastComplete = -1;
        int changesIndex;
        int totalChanges;
    }

    private static class Failure extends RuntimeException {
        final int httpStatus;
        final String code;
        Failure(int httpStatus, String code, String message) {
            super(message);
            this.httpStatus = httpStatus;
            this.code = code;
        }
    }
}
