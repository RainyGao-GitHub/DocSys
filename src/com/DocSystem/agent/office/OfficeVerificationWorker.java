package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Runs only in the separate JVM with its pinned Office parser dependencies. */
public final class OfficeVerificationWorker {
    private OfficeVerificationWorker() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 4) throw new IllegalArgumentException("Expected format, observation, snapshot and result paths");
        Path output = Paths.get(args[3]);
        JSONObject reply = new JSONObject(true);
        long started = System.nanoTime();
        try {
            JSONObject document = JSON.parseObject(new String(Files.readAllBytes(Paths.get(args[1])), StandardCharsets.UTF_8));
            byte[] snapshot = Files.readAllBytes(Paths.get(args[2]));
            JSONObject verification;
            switch (args[0]) {
                case "pptx": verification = PresentationSnapshotVerifier.verify(document, snapshot); break;
                case "docx": verification = DocumentSnapshotVerifier.verify(document, snapshot); break;
                case "xlsx": verification = SpreadsheetSnapshotVerifier.verify(document, snapshot); break;
                default: throw new IllegalArgumentException("Unsupported Office format");
            }
            JSONObject parser = new JSONObject(true);
            parser.put("process", "ISOLATED_JVM");
            parser.put("poiVersion", org.apache.poi.Version.getVersion());
            parser.put("heapLimitBytes", Runtime.getRuntime().maxMemory());
            long peak = 0;
            for (java.lang.management.MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans())
                if (pool.getType() == java.lang.management.MemoryType.HEAP) peak += pool.getPeakUsage().getUsed();
            parser.put("sumHeapPoolPeaksBytes", peak);
            parser.put("durationMs", (System.nanoTime() - started) / 1000000);
            verification.put("parser", parser);
            verification.put("coverageMeaning", "VERIFIED只表示scope所列已观察属性一致；unverified为空只表示这些属性没有未决项。excludedProperties列出核验能力之外的属性，并不表示文件一定含有它们；不能据此声称所有内容或格式均已验证。");
            reply.put("verification", verification);
            reply.put("success", true);
        } catch (OutOfMemoryError exhausted) {
            // Exit without allocating an error response in an exhausted heap.
            Runtime.getRuntime().halt(73);
            return;
        } catch (Exception invalid) {
            reply.put("success", false);
            reply.put("code", "SNAPSHOT_PARSE_FAILED");
        } catch (LinkageError invalidRuntime) {
            reply.put("success", false);
            reply.put("code", "VERIFIER_RUNTIME_INVALID");
        }
        Files.write(output, reply.toJSONString().getBytes(StandardCharsets.UTF_8));
    }
}
