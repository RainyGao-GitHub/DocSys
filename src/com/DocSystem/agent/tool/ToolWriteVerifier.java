package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.focus.AgentFocusSupport;
import com.alibaba.fastjson.JSONObject;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** Post-write evidence only: never writes, retries, or changes the business execution result. */
public final class ToolWriteVerifier {
    public enum Status { VERIFIED, UNVERIFIED }
    public enum Evidence { NONE, GET_DOC_EXACT, SERVER_BINARY_READBACK }
    public enum Reason {
        EXACT_MATCH, WRITE_NOT_ACKNOWLEDGED, INVALID_EXPECTATION, READ_FAILED, READ_INTERRUPTED,
        INVALID_READ_RESPONSE, TARGET_MISMATCH, CONTENT_UNAVAILABLE, CONTENT_MISMATCH,
        EMPTY_CONTENT_NOT_CONFIRMED, OFFICE_EVIDENCE_MISSING,
        EXACT_BINARY_MATCH, PERSISTED_BYTES_NOT_CONFIRMED, INVALID_OFFICE_VERIFICATION
    }

    /**
     * writeAcknowledged means only that the write response had status=ok. False does not prove no effect.
     * UNVERIFIED after acknowledgement must not be converted into a retryable write failure.
     * No response body, expected content or exception text is retained in this object.
     */
    public static final class Verification {
        public final Status status;
        public final boolean writeAcknowledged;
        public final Evidence evidence;
        public final Reason reason;
        public final String errorCode;

        private Verification(Status status, boolean writeAcknowledged, Evidence evidence, Reason reason, String errorCode) {
            this.status = status;
            this.writeAcknowledged = writeAcknowledged;
            this.evidence = evidence;
            this.reason = reason;
            this.errorCode = errorCode;
        }

        public JSONObject toJson() {
            JSONObject value = new JSONObject(true);
            value.put("status", status.name());
            value.put("writeAcknowledged", writeAcknowledged);
            value.put("evidence", evidence.name());
            value.put("reason", reason.name());
            if (errorCode != null) value.put("errorCode", errorCode);
            return value;
        }
    }

    private ToolWriteVerifier() {
    }

    /**
     * For write_file only. After status=ok, read the current file once using the caller's authenticated client.
     * Compare raw getDoc.docText, not the formatted/paged get_doc tool summary. No trimming or EOL conversion.
     * This proves the observed postcondition, not causal ownership, durability or version-commit completion.
     * Cancellation propagates to the run; interruption preserves the thread flag. Neither implies rollback.
     */
    public static Verification verifyWriteFile(DocSysClient client, Integer vid, String path, String name,
                                               String expectedContent, Map<String, Object> writeResponse) {
        if (writeResponse == null || !"ok".equals(writeResponse.get("status"))) {
            return new Verification(Status.UNVERIFIED, false, Evidence.NONE, Reason.WRITE_NOT_ACKNOWLEDGED,
                    errorCode(writeResponse));
        }
        if (client == null || vid == null || vid <= 0 || name == null || name.trim().isEmpty() || expectedContent == null) {
            return unverified(Reason.INVALID_EXPECTATION, null);
        }
        if (Thread.currentThread().isInterrupted()) return unverified(Reason.READ_INTERRUPTED, null);
        String normalizedPath = AgentFocusSupport.normalizePath(path);
        Map<String, Object> readResponse;
        try {
            readResponse = client.getDoc(vid, null, normalizedPath, name);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return unverified(Reason.READ_INTERRUPTED, null);
        } catch (Exception failure) {
            return unverified(Reason.READ_FAILED, null);
        }
        if (readResponse == null || !"ok".equals(readResponse.get("status"))) {
            return unverified(Reason.READ_FAILED, errorCode(readResponse));
        }
        if (!(readResponse.get("data") instanceof Map)) return unverified(Reason.INVALID_READ_RESPONSE, null);
        Map<?, ?> doc = (Map<?, ?>) readResponse.get("data");
        if (!vid.equals(doc.get("vid")) || !(doc.get("path") instanceof String)
                || !normalizedPath.equals(AgentFocusSupport.normalizePath((String) doc.get("path")))
                || !name.equals(doc.get("name")) || !Integer.valueOf(1).equals(doc.get("type"))) {
            return unverified(Reason.TARGET_MISMATCH, null);
        }
        if (!(doc.get("docText") instanceof String)) return unverified(Reason.CONTENT_UNAVAILABLE, null);
        if (!expectedContent.equals(doc.get("docText"))) return unverified(Reason.CONTENT_MISMATCH, null);
        // The current text reader can return an empty string when it cannot read a nonempty file.
        if (expectedContent.isEmpty() && !Long.valueOf(0).equals(doc.get("size")) && !Integer.valueOf(0).equals(doc.get("size"))) {
            return unverified(Reason.EMPTY_CONTENT_NOT_CONFIRMED, null);
        }
        return new Verification(Status.VERIFIED, true, Evidence.GET_DOC_EXACT, Reason.EXACT_MATCH, null);
    }

    /**
     * Accept the server's post-save byte comparison for write_office.
     * The endpoint must readRealDocData after a successful save and compare it to Writer output.
     * Only a matching target and explicit SERVER_BINARY_READBACK evidence can verify persistence.
     * No local I/O, preview parsing, regenerated Office bytes or spec reimplementation is needed.
     */
    public static Verification verifyOfficeWrite(Integer vid, String path, String name,
                                                 Map<String, Object> writeResponse) {
        if (writeResponse == null || !"ok".equals(writeResponse.get("status"))) {
            return new Verification(Status.UNVERIFIED, false, Evidence.NONE, Reason.WRITE_NOT_ACKNOWLEDGED,
                    errorCode(writeResponse));
        }
        if (vid == null || vid <= 0 || name == null || name.trim().isEmpty()) {
            return unverified(Reason.INVALID_EXPECTATION, null);
        }
        if (!(writeResponse.get("data") instanceof Map)) return unverified(Reason.OFFICE_EVIDENCE_MISSING, null);
        Map<?, ?> data = (Map<?, ?>) writeResponse.get("data");
        if (!vid.equals(data.get("reposId")) || !(data.get("path") instanceof String)
                || !AgentFocusSupport.normalizePath(path).equals(AgentFocusSupport.normalizePath((String) data.get("path")))
                || !name.equals(data.get("name")) || !Integer.valueOf(1).equals(data.get("type"))) {
            return unverified(Reason.TARGET_MISMATCH, null);
        }
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!("docx".equals(extension) || "xlsx".equals(extension) || "pptx".equals(extension))
                || !extension.equals(data.get("ext"))) {
            return unverified(Reason.OFFICE_EVIDENCE_MISSING, null);
        }
        if (!data.containsKey("verification")) return unverified(Reason.OFFICE_EVIDENCE_MISSING, null);
        if (!(data.get("verification") instanceof Map)) return unverified(Reason.INVALID_OFFICE_VERIFICATION, null);
        Map<?, ?> verification = (Map<?, ?>) data.get("verification");
        if (!Boolean.TRUE.equals(verification.get("writeAcknowledged"))
                || !Evidence.SERVER_BINARY_READBACK.name().equals(verification.get("evidence"))) {
            return unverified(Reason.INVALID_OFFICE_VERIFICATION, null);
        }
        if (Status.VERIFIED.name().equals(verification.get("status"))
                && Reason.EXACT_BINARY_MATCH.name().equals(verification.get("reason"))
                && verification.get("errorCode") == null) {
            return new Verification(Status.VERIFIED, true, Evidence.SERVER_BINARY_READBACK, Reason.EXACT_BINARY_MATCH, null);
        }
        if (Status.UNVERIFIED.name().equals(verification.get("status"))
                && Reason.PERSISTED_BYTES_NOT_CONFIRMED.name().equals(verification.get("reason"))) {
            Object code = verification.get("errorCode");
            return new Verification(Status.UNVERIFIED, true, Evidence.SERVER_BINARY_READBACK,
                    Reason.PERSISTED_BYTES_NOT_CONFIRMED, code instanceof String && !((String) code).isEmpty() ? (String) code : null);
        }
        return unverified(Reason.INVALID_OFFICE_VERIFICATION, null);
    }

    private static Verification unverified(Reason reason, String code) {
        return new Verification(Status.UNVERIFIED, true, Evidence.NONE, reason, code);
    }

    private static String errorCode(Map<String, Object> response) {
        Object code = response == null ? null : response.get("errorCode");
        return code instanceof String && !((String) code).isEmpty() ? (String) code : null;
    }
}
