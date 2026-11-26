package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.common.OfficeDocWriter;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Exercises structure selection through the real repository and attachment tool handlers. */
public class TestOfficeStructureTool {
    public static void main(String[] args) throws Exception {
        final String[] request = new String[3];
        DocSysClient client = new DocSysClient("http://127.0.0.1:1") {
            @Override public Map<String, Object> getDocStructure(Integer vid, String path, String name,
                    String commitId, Integer offset, Integer limit) {
                request[0] = path; request[1] = commitId; request[2] = offset + ":" + limit;
                Map<String, Object> result = new HashMap<>();
                result.put("status", vid == 1 ? "ok" : "fail");
                result.put("errorCode", "NO_PERMISSION");
                result.put("data", JSON.parseObject("{\"indexBase\":0,\"total\":3,\"nextOffset\":2}"));
                return result;
            }
        };
        ToolDefinition tool = DocSysToolFactory.getDoc(client);
        JSONObject argsJson = JSON.parseObject("{\"vid\":1,\"path\":\"docs\",\"name\":\"test.docx\",\"view\":\"structure\",\"commitId\":\"12\",\"offset\":1,\"limit\":1}");
        ToolResult result = tool.executor.execute(argsJson);
        if (!result.success || !result.summary.contains("nextOffset") || !"docs/".equals(request[0])
                || !"12".equals(request[1]) || !"1:1".equals(request[2])) throw new AssertionError("Structure request lost locator or pagination");
        argsJson.put("vid", 2);
        if (tool.executor.execute(argsJson).success) throw new AssertionError("Structure permission error swallowed");
        argsJson.put("view", "invented");
        if (tool.executor.execute(argsJson).success) throw new AssertionError("Unknown view accepted");

        Path directory = Files.createTempDirectory("docsys-structure-attachment-");
        try {
            OfficeDocWriter.Result created = OfficeDocWriter.create("docx", JSON.parseObject(
                    "{\"paragraphs\":[\"Header\",{\"table\":[[\"Name\",\"Count\"],[\"Apples\",\"3\"]]},\"Tail\"]}"));
            if (!created.ok()) throw new AssertionError(created.message);
            Files.write(directory.resolve("sample.docx"), created.data);
            ToolDefinition attachment = DocSysToolFactory.attachment(directory.toFile());
            result = attachment.executor.execute(JSON.parseObject(
                    "{\"action\":\"read\",\"name\":\"sample.docx\",\"view\":\"structure\",\"offset\":0,\"limit\":500}"));
            if (!result.success || !result.summary.contains("table_cell") || !result.summary.contains("paragraph")) {
                throw new AssertionError("Attachment lost structure: " + result);
            }
            result = attachment.executor.execute(JSON.parseObject(
                    "{\"action\":\"read\",\"name\":\"../sample.docx\",\"view\":\"structure\"}"));
            if (result.success) throw new AssertionError("Structure traversed attachment directory");
        } finally {
            Files.deleteIfExists(directory.resolve("sample.docx")); Files.deleteIfExists(directory);
        }
        System.out.println("TestOfficeStructureTool: repository, revision, pagination, failure and attachment paths passed");
    }
}
