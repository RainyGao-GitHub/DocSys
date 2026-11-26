package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.tool.ToolWriteVerifier.Evidence;
import com.DocSystem.agent.tool.ToolWriteVerifier.Reason;
import com.DocSystem.agent.tool.ToolWriteVerifier.Status;
import com.DocSystem.agent.tool.ToolWriteVerifier.Verification;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** Verifies observation/evidence boundaries with fake reads and explicit Office byte readback receipts. */
public class TestToolWriteVerifier {
    private static int checks;

    public static void main(String[] args) throws Exception {
        exactReadback();
        mismatchedReadback();
        businessAndReadFailures();
        emptyContent();
        cancellationAndInterrupt();
        officeBinaryEvidence();
        System.out.println("TestToolWriteVerifier: " + checks + " passed, 0 failed");
    }

    private static void exactReadback() {
        for (String expected : new String[]{"body", "  leading and trailing  ", "line1\r\nline2\r\n",
                "tab\t中文\n😀", String.join("", Collections.nCopies(5000, "long content\n"))}) {
            FakeClient client = new FakeClient();
            client.response = read(expected, 100L);
            JSONObject write = JSON.parseObject("{status:'ok',data:{docId:99},msgInfo:'PRIVATE_WRITE'}");
            String writeBefore = write.toJSONString();
            String readBefore = JSON.toJSONString(client.response);
            Verification result = ToolWriteVerifier.verifyWriteFile(client, 7, "/notes//./", "a.txt", expected, write);
            check(result.status == Status.VERIFIED && result.writeAcknowledged && result.evidence == Evidence.GET_DOC_EXACT
                    && result.reason == Reason.EXACT_MATCH && result.errorCode == null, "full exact readback is verified");
            check(client.reads == 1 && client.vid == 7 && client.docId == null && "notes/".equals(client.path)
                    && "a.txt".equals(client.name), "verification reads the current path once without reusing the write ID");
            check(writeBefore.equals(write.toJSONString()) && readBefore.equals(JSON.toJSONString(client.response)),
                    "verification leaves execution and read responses unchanged");
            check(!result.toJson().toJSONString().contains("PRIVATE") && result.toJson().size() == 4,
                    "verification carries neither content nor raw response data");
        }
        FakeClient client = new FakeClient();
        client.response = read("root text", 9L);
        ((JSONObject) client.response.get("data")).put("path", "");
        Verification root = ToolWriteVerifier.verifyWriteFile(client, 7, null, "a.txt", "root text", ok());
        check(root.status == Status.VERIFIED && "".equals(client.path), "root path uses the existing normalization contract");
        JSONObject json = root.toJson();
        json.put("status", "UNVERIFIED");
        check(root.status == Status.VERIFIED && "VERIFIED".equals(root.toJson().getString("status")),
                "serialized verification cannot mutate the stored result");
    }

    private static void mismatchedReadback() {
        for (String actual : new String[]{"Body", "body " , " body", "body\n", "bo", ""}) {
            FakeClient client = new FakeClient();
            client.response = read(actual, 4L);
            unverified(verify(client, "body", ok()), Reason.CONTENT_MISMATCH, true, Evidence.NONE);
            check(client.reads == 1, "mismatch never retries the read or write");
        }
        FakeClient client = new FakeClient();
        client.response = read("a\nb", 3L);
        unverified(verify(client, "a\r\nb", ok()), Reason.CONTENT_MISMATCH, true, Evidence.NONE);
        for (String field : new String[]{"vid", "path", "name", "type"}) {
            client = new FakeClient();
            client.response = read("body", 4L);
            ((JSONObject) client.response.get("data")).put(field, "wrong");
            unverified(verify(client, "body", ok()), Reason.TARGET_MISMATCH, true, Evidence.NONE);
        }
        client = new FakeClient();
        client.response = read("body", 4L);
        ((JSONObject) client.response.get("data")).put("type", 2);
        unverified(verify(client, "body", ok()), Reason.TARGET_MISMATCH, true, Evidence.NONE);
        for (Object text : new Object[]{null, 4, true, Arrays.asList("body")}) {
            client = new FakeClient();
            client.response = read("body", 4L);
            JSONObject doc = (JSONObject) client.response.get("data");
            doc.put("docText", text);
            doc.put("tmpDocText", "body");
            doc.put("content", "body");
            unverified(verify(client, "body", ok()), Reason.CONTENT_UNAVAILABLE, true, Evidence.NONE);
        }
        for (Object data : new Object[]{null, "body", new JSONArray()}) {
            client = new FakeClient();
            client.response = ok();
            client.response.put("data", data);
            unverified(verify(client, "body", ok()), Reason.INVALID_READ_RESPONSE, true, Evidence.NONE);
        }
    }

    private static void businessAndReadFailures() {
        for (String status : new String[]{null, "fail", "error"}) {
            FakeClient client = new FakeClient();
            JSONObject write = ok();
            write.put("status", status);
            write.put("errorCode", "NO_PERMISSION");
            Verification result = verify(client, "body", write);
            unverified(result, Reason.WRITE_NOT_ACKNOWLEDGED, false, Evidence.NONE);
            check("NO_PERMISSION".equals(result.errorCode) && client.reads == 0,
                    "unacknowledged write is never upgraded by later reads");
        }
        FakeClient client = new FakeClient();
        unverified(verify(client, "body", null), Reason.WRITE_NOT_ACKNOWLEDGED, false, Evidence.NONE);
        check(client.reads == 0, "unknown write result is not resolved by guessing");
        for (String code : new String[]{"DOC_NOT_FOUND", "NO_PERMISSION", "NOT_LOGIN", "DOC_LOCKED", "SYSTEM_BUSY", "CUSTOM_CODE"}) {
            client = new FakeClient();
            client.response = JSON.parseObject("{status:'fail',msgInfo:'PRIVATE_FAILURE',data:{docText:'body'}}");
            client.response.put("errorCode", code);
            Verification result = verify(client, "body", ok());
            unverified(result, Reason.READ_FAILED, true, Evidence.NONE);
            check(code.equals(result.errorCode) && code.equals(result.toJson().getString("errorCode"))
                    && client.reads == 1, "post-write read failure retains its code without retry: " + code);
            check(!result.toJson().toJSONString().contains("PRIVATE"), "read failure omits backend prose");
        }
        client = new FakeClient();
        unverified(verify(client, "body", ok()), Reason.READ_FAILED, true, Evidence.NONE);
        check(client.reads == 1, "empty read response does not revoke acknowledged write");
        client = new FakeClient();
        client.failure = new IOException("PRIVATE_NETWORK_DETAILS");
        Verification network = verify(client, "body", ok());
        unverified(network, Reason.READ_FAILED, true, Evidence.NONE);
        check(client.reads == 1 && network.errorCode == null && !network.toJson().toJSONString().contains("PRIVATE"),
                "network failure stays separate from write success and exposes no exception details");
        client = new FakeClient();
        unverified(verify(client, null, ok()), Reason.INVALID_EXPECTATION, true, Evidence.NONE);
        unverified(ToolWriteVerifier.verifyWriteFile(null, 7, "notes/", "a.txt", "body", ok()),
                Reason.INVALID_EXPECTATION, true, Evidence.NONE);
        unverified(ToolWriteVerifier.verifyWriteFile(client, 0, "notes/", "a.txt", "body", ok()),
                Reason.INVALID_EXPECTATION, true, Evidence.NONE);
        unverified(ToolWriteVerifier.verifyWriteFile(client, 7, "notes/", "", "body", ok()),
                Reason.INVALID_EXPECTATION, true, Evidence.NONE);
        check(client.reads == 0, "invalid expectations do not trigger I/O");
    }

    private static void emptyContent() {
        for (Object size : new Object[]{null, 1L, -1L, "0"}) {
            FakeClient client = new FakeClient();
            client.response = read("", size);
            unverified(verify(client, "", ok()), Reason.EMPTY_CONTENT_NOT_CONFIRMED, true, Evidence.NONE);
        }
        for (Object size : new Object[]{0, 0L}) {
            FakeClient client = new FakeClient();
            client.response = read("", size);
            check(verify(client, "", ok()).status == Status.VERIFIED, "an observed zero-byte empty file can be verified");
        }
    }

    private static void cancellationAndInterrupt() {
        FakeClient client = new FakeClient();
        CancellationException cancellation = new CancellationException("PRIVATE_CANCEL");
        client.failure = cancellation;
        try {
            verify(client, "body", ok());
            throw new AssertionError("Cancellation was swallowed");
        } catch (CancellationException observed) {
            check(observed == cancellation && client.reads == 1, "run cancellation propagates without retry or rollback claim");
        }
        client = new FakeClient();
        client.failure = new InterruptedException("PRIVATE_INTERRUPT");
        try {
            unverified(verify(client, "body", ok()), Reason.READ_INTERRUPTED, true, Evidence.NONE);
            check(Thread.currentThread().isInterrupted(), "read interruption retains the thread flag");
        } finally { Thread.interrupted(); }
        client = new FakeClient();
        Thread.currentThread().interrupt();
        try {
            unverified(verify(client, "body", ok()), Reason.READ_INTERRUPTED, true, Evidence.NONE);
            check(client.reads == 0 && Thread.currentThread().isInterrupted(), "pre-interrupted verifier performs no read");
        } finally { Thread.interrupted(); }
    }

    private static void officeBinaryEvidence() {
        for (String extension : new String[]{"docx", "xlsx", "pptx"}) {
            JSONObject response = binaryReceipt(extension);
            String original = response.toJSONString();
            Verification verified = ToolWriteVerifier.verifyOfficeWrite(7, "/notes", "a." + extension, response);
            check(verified.status == Status.VERIFIED && verified.writeAcknowledged
                    && verified.evidence == Evidence.SERVER_BINARY_READBACK && verified.reason == Reason.EXACT_BINARY_MATCH,
                    "explicit server byte equality verifies Office persistence: " + extension);
            check(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a." + extension, response).status == Status.VERIFIED,
                    "Office byte readback does not require a text preview");
            check(original.equals(response.toJSONString()) && verified.toJson().size() == 4,
                    "Office binary evidence is copied without mutating the receipt or leaking extra fields");
            JSONObject proof = response.getJSONObject("data").getJSONObject("verification");
            proof.put("status", "UNVERIFIED");
            proof.put("reason", "PERSISTED_BYTES_NOT_CONFIRMED");
            proof.put("errorCode", "READBACK_IO");
            proof.put("debugLog", "PRIVATE_DISK_PATH");
            Verification failed = ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a." + extension, response);
            unverified(failed, Reason.PERSISTED_BYTES_NOT_CONFIRMED, true, Evidence.SERVER_BINARY_READBACK);
            check("READBACK_IO".equals(failed.errorCode) && !failed.toJson().toJSONString().contains("PRIVATE"),
                    "failed byte readback keeps write acknowledgement and safe error code");
            unverified(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a." + extension, response),
                    Reason.PERSISTED_BYTES_NOT_CONFIRMED, true, Evidence.SERVER_BINARY_READBACK);
        }
        for (String field : new String[]{"status", "writeAcknowledged", "evidence", "reason"}) {
            JSONObject response = binaryReceipt("docx");
            response.getJSONObject("data").getJSONObject("verification").remove(field);
            unverified(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a.docx", response),
                    Reason.INVALID_OFFICE_VERIFICATION, true, Evidence.NONE);
            unverified(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a.docx", response),
                    Reason.INVALID_OFFICE_VERIFICATION, true, Evidence.NONE);
        }
        for (Object proof : new Object[]{null, true, "VERIFIED", new JSONArray()}) {
            JSONObject response = binaryReceipt("docx");
            response.getJSONObject("data").put("verification", proof);
            unverified(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a.docx", response),
                    Reason.INVALID_OFFICE_VERIFICATION, true, Evidence.NONE);
        }
        for (String[] pair : new String[][]{{"status", "ok"}, {"writeAcknowledged", "true"},
                {"evidence", "SERVER_OFFICE_EDIT_RECEIPT"}, {"reason", "EXACT_MATCH"}, {"errorCode", "READ_FAILED"}}) {
            JSONObject response = binaryReceipt("docx");
            response.getJSONObject("data").getJSONObject("verification").put(pair[0], pair[1]);
            unverified(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a.docx", response),
                    Reason.INVALID_OFFICE_VERIFICATION, true, Evidence.NONE);
        }
        for (String field : new String[]{"reposId", "path", "name", "type"}) {
            JSONObject response = binaryReceipt("docx");
            response.getJSONObject("data").put(field, "wrong");
            unverified(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a.docx", response),
                    Reason.TARGET_MISMATCH, true, Evidence.NONE);
        }
        JSONObject response = binaryReceipt("docx");
        response.put("status", "fail");
        response.put("errorCode", "NO_PERMISSION");
        unverified(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a.docx", response),
                Reason.WRITE_NOT_ACKNOWLEDGED, false, Evidence.NONE);
        response = binaryReceipt("docx");
        response.getJSONObject("data").remove("verification");
        response.getJSONObject("data").put("verified", true);
        response.getJSONObject("data").put("sha256AfterWrite", "hash-only-is-not-comparison-evidence");
        unverified(ToolWriteVerifier.verifyOfficeWrite(7, "notes/", "a.docx", response),
                Reason.OFFICE_EVIDENCE_MISSING, true, Evidence.NONE);
    }

    private static JSONObject binaryReceipt(String extension) {
        JSONObject response = JSON.parseObject("{status:'ok',data:{reposId:7,path:'notes/',type:1,"
                + "verification:{status:'VERIFIED',writeAcknowledged:true,evidence:'SERVER_BINARY_READBACK',reason:'EXACT_BINARY_MATCH'}}}");
        response.getJSONObject("data").put("name", "a." + extension);
        response.getJSONObject("data").put("ext", extension);
        return response;
    }

    private static JSONObject ok() { return JSON.parseObject("{status:'ok'}"); }

    private static JSONObject read(String content, Object size) {
        JSONObject doc = JSON.parseObject("{vid:7,path:'notes/',name:'a.txt',type:1,docId:41}");
        doc.put("docText", content);
        doc.put("size", size);
        doc.put("debugLog", "PRIVATE_DEBUG");
        JSONObject response = ok();
        response.put("data", doc);
        return response;
    }

    private static Verification verify(FakeClient client, String content, Map<String, Object> response) {
        return ToolWriteVerifier.verifyWriteFile(client, 7, "notes/", "a.txt", content, response);
    }

    private static void unverified(Verification result, Reason reason, boolean acknowledged, Evidence evidence) {
        check(result.status == Status.UNVERIFIED && result.reason == reason && result.writeAcknowledged == acknowledged
                && result.evidence == evidence, "verification distinguishes " + reason + " from write acknowledgement");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static class FakeClient extends DocSysClient {
        Map<String, Object> response;
        Exception failure;
        int reads;
        Integer vid;
        Long docId;
        String path, name;

        FakeClient() { super("http://127.0.0.1:1"); }

        @Override
        public Map<String, Object> getDoc(Integer vid, Long docId, String path, String name) throws Exception {
            reads++;
            this.vid = vid;
            this.docId = docId;
            this.path = path;
            this.name = name;
            if (failure != null) throw failure;
            return response;
        }

        @Override
        public Map<String, Object> writeTextDoc(Integer vid, String path, String name, String content, String commitMsg) {
            throw new AssertionError("Verification must never write or retry a write");
        }

        @Override
        public Map<String, Object> writeOfficeDoc(Integer vid, String path, String name, String spec, String commitMsg) {
            throw new AssertionError("Verification must never create an Office file");
        }


    }
}
