package com.DocSystem.agent.office;

import com.DocSystem.agent.client.DocSysClient;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Exercises snapshot selection and stability independently of the browser transport. */
public class TestOfficeSnapshotService {
    public static void main(String[] args) throws Exception {
        Client client = new Client(); Service service = new Service();
        JSONObject target = JSON.parseObject("{vid:1,path:'',name:'fixture.xlsx',sheetId:'sheet-2',range:'B2:B2'}");
        JSONObject reply = service.verifyDocument("alice", "chat", client, target);
        require(reply.getBooleanValue("success"), "Observed XLSX range must verify: " + reply);
        require(service.actions.toString().equals("[flush, read, read, read]"), "Save acknowledgement and stability before and after isolated parsing");
        require(!service.parameters.get(0).containsKey("range"), "Flush targets the entire document");
        for (int i = 1; i < 4; i++) require("sheet-2".equals(service.parameters.get(i).getString("sheetId"))
                && "B2:B2".equals(service.parameters.get(i).getString("range")), "Both reads must cover exactly the requested range");
        require(!reply.toJSONString().contains("snapshotBase64")
                && !reply.getJSONObject("data").getBooleanValue("repositoryUpdated"), "Snapshot bytes remain private and persistence scope is retained");
        service = new Service(); service.saved = false; client.calls = 0;
        require("SAVE_NOT_ACKNOWLEDGED".equals(service.verifyDocument("alice", "chat", client, target).getString("code"))
                && client.calls == 0, "Unacknowledged save cannot request a snapshot");
        service = new Service(); service.flushFailure = true;
        require("SAVE_FAILED".equals(service.verifyDocument("alice", "chat", client, target).getString("code")),
                "Keep the worker save failure instead of replacing it with a missing acknowledgement");
        service = new Service(); service.changed = true;
        reply = service.verifyDocument("alice", "chat", client, target);
        require("DOCUMENT_CHANGED_DURING_VERIFICATION".equals(reply.getString("code"))
                && reply.getJSONObject("data").getJSONObject("document").getJSONArray("cells").getJSONObject(0).getIntValue("value") == 43,
                "Concurrent changes must preserve latest read without claiming saved equivalence");
        service = new Service(); client.invalid = true;
        require("SNAPSHOT_INVALID".equals(service.verifyDocument("alice", "chat", client, target).getString("code")),
                "Invalid snapshot checksum cannot pass");
        client.invalid = false;
        service = new Service(); service.changedAfterParse = true;
        require("DOCUMENT_CHANGED_DURING_VERIFICATION".equals(service.verifyDocument("alice", "chat", client, target).getString("code")),
                "Changes while the parser runs must not receive stale verification");
        service = new Service(); client.bytes = new byte[]{1, 2, 3};
        reply = service.verifyDocument("alice", "chat", client, target);
        require("SNAPSHOT_PARSE_FAILED".equals(reply.getString("code"))
                && reply.getJSONObject("data").getBooleanValue("saveAcknowledged")
                && reply.getJSONObject("data").getJSONObject("document") != null
                && !reply.getJSONObject("data").containsKey("verification"),
                "Parser failures retain live observation and save acknowledgement, never verified evidence");
        testCapacityWait(client, target);
        client.conversionFailure = true; service = new Service();
        reply = service.verifyDocument("alice", "chat", client, target);
        require("OFFICE_CONVERSION_MEMORY_LIMIT".equals(reply.getString("code"))
                && reply.getJSONObject("data").getBooleanValue("saveAcknowledged")
                && !reply.getJSONObject("data").containsKey("verification"), "Conversion resource failure retains its precise code and live evidence only");
        System.out.println("TestOfficeSnapshotService: snapshot scope, acknowledgement, integrity and concurrent changes passed");
    }

    private static void testCapacityWait(Client client, JSONObject target) throws Exception {
        Service service = new Service(); service.saved = false; client.calls = 0;
        AtomicReference<JSONObject> result = new AtomicReference<>();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            try { result.set(service.verifyDocument("alice", "chat", client, target)); }
            catch (Throwable error) { failed.set(error); }
        });
        OfficeVerificationProcess.CAPACITY.acquire();
        try {
            waiter.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!OfficeVerificationProcess.CAPACITY.hasQueuedThreads() && waiter.isAlive() && System.nanoTime() < deadline)
                Thread.sleep(1);
            require(OfficeVerificationProcess.CAPACITY.hasQueuedThreads(), "Verification must wait for its peer instead of returning busy");
            require(client.calls == 0 && service.actions.isEmpty(), "Waiting must not allocate snapshots or execute document actions");
        } finally {
            OfficeVerificationProcess.CAPACITY.release();
            waiter.join(3000);
            if (waiter.isAlive()) { waiter.interrupt(); waiter.join(3000); }
        }
        require(!waiter.isAlive() && failed.get() == null && result.get() != null
                && "SAVE_NOT_ACKNOWLEDGED".equals(result.get().getString("code")),
                "Peer release must resume verification: " + failed.get());
        require(service.actions.toString().equals("[flush]") && client.calls == 0, "Resume must execute once without replay");
        require(OfficeVerificationProcess.CAPACITY.availablePermits() == 1, "Service must release its single permit");
    }

    private static class Service extends OfficeCoEditService {
        final List<String> actions = new ArrayList<>();
        final List<JSONObject> parameters = new ArrayList<>();
        boolean saved = true, changed, changedAfterParse, flushFailure; int reads;
        Service() { super(null, ""); }
        @Override public JSONObject execute(String username, String chat, DocSysClient client, String action, JSONObject args) {
            actions.add(action); parameters.add(JSON.parseObject(args.toJSONString()));
            if ("flush".equals(action) && flushFailure) return JSON.parseObject("{success:false,code:'SAVE_FAILED'}");
            JSONObject data;
            if ("flush".equals(action)) { data = new JSONObject(); data.put("saveAcknowledged", saved); }
            else {
                reads++;
                // Match the XLSX adapter's explicit observations of absent links, rules and tab color.
                data = JSON.parseObject("{sheets:[{id:'sheet-2',name:'Data',index:0,hidden:false,tabColor:null,tabColorSource:null}],"
                        + "sheet:{id:'sheet-2',name:'Data'},range:'B2:B2',totalCells:1,truncated:false,dataValidations:[],"
                        + "cells:[{address:'B2',value:42,formula:null,hyperlink:null,format:{bold:false,italic:false,font:'Calibri',size:11}}]}");
                if (changed && reads == 2 || changedAfterParse && reads == 3) data.getJSONArray("cells").getJSONObject(0).put("value", 43);
            }
            JSONObject reply = new JSONObject(); reply.put("success", true); reply.put("data", data); return reply;
        }
    }

    private static class Client extends DocSysClient {
        byte[] bytes; int calls; boolean invalid, conversionFailure;
        Client() throws Exception {
            super("http://127.0.0.1:1/DocSystem");
            try (XSSFWorkbook workbook = new XSSFWorkbook()) {
                workbook.createSheet("Data").createRow(1).createCell(1).setCellValue(42);
                ByteArrayOutputStream out = new ByteArrayOutputStream(); workbook.write(out); bytes = out.toByteArray();
            }
        }
        @Override public Map<String, Object> getOfficeSnapshot(Integer vid, String path, String name) throws Exception {
            calls++; require(vid == 1 && path.isEmpty() && "fixture.xlsx".equals(name), "Snapshot target must remain unchanged");
            if (conversionFailure) return JSON.parseObject("{success:false,errorCode:'OFFICE_CONVERSION_MEMORY_LIMIT',message:'独立转换进程内存超限'}");
            JSONObject data = new JSONObject();
            data.put("snapshotBase64", Base64.getEncoder().encodeToString(bytes)); data.put("bytes", bytes.length);
            StringBuilder hash = new StringBuilder();
            for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) hash.append(String.format("%02x", value & 255));
            data.put("sha256", invalid ? "invalid" : hash.toString());
            data.put("repositoryUpdated", false); data.put("source", "COLLABORATIVE_SNAPSHOT");
            JSONObject reply = new JSONObject(); reply.put("success", true); reply.put("data", data); return reply;
        }
    }

    private static void require(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
