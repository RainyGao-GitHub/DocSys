package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Verify the real tool-to-HTTP contract and revision-preserving pagination. */
public class TestHistoryReadTool {
    private static int pass;
    private static int fail;

    public static void main(String[] args) throws Exception {
        final Map<String, String> request = new HashMap<>();
        final String[] response = {""};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/Doc/getDoc.do", exchange -> {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = exchange.getRequestBody().read(buffer)) != -1) {
                body.write(buffer, 0, count);
            }
            request.clear();
            for (String field : new String(body.toByteArray(), StandardCharsets.UTF_8).split("&")) {
                String[] pair = field.split("=", 2);
                request.put(URLDecoder.decode(pair[0], "UTF-8"),
                        pair.length == 2 ? URLDecoder.decode(pair[1], "UTF-8") : "");
            }
            byte[] bytes = response[0].getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            DocSysClient client = new DocSysClient("http://127.0.0.1:" + server.getAddress().getPort());
            ToolDefinition def = DocSysToolFactory.getDoc(client);
            check("history read remains read-only", !def.isWrite && !def.needsConfirm);
            check("commitId is an optional string", "string".equals(def.parameters.getJSONObject("properties")
                    .getJSONObject("commitId").getString("type"))
                    && !def.parameters.getJSONArray("required").contains("commitId"));
            check("description explains history discovery", def.description.contains("get_doc_history"));
            ToolRegistry registry = new ToolRegistry();
            registry.register(def);
            JSONObject input = JSON.parseObject("{\"vid\":7,\"path\":\"/notes\",\"name\":\"历史.txt\",\"maxChars\":4}");
            input.put("commitId", "0123456789abcdef0123456789abcdef01234567");
            response[0] = "{\"status\":\"ok\",\"data\":{\"size\":10,\"docText\":\"old-version\"}}";
            ToolResult first = registry.execute("get_doc", input);
            check("history request succeeds", first.success);
            check("HTTP uses reposId and normalized path", "7".equals(request.get("reposId"))
                    && "notes/".equals(request.get("path")) && "历史.txt".equals(request.get("name")));
            check("HTTP requests text and exact revision", "1".equals(request.get("docType"))
                    && input.getString("commitId").equals(request.get("commitId")));
            check("history header identifies revision", first.summary.contains("历史版本 commitId=" + input.getString("commitId")));
            check("next page preserves revision", first.summary.contains("commitId=\"" + input.getString("commitId") + "\", offset=4"));
            input.put("offset", 4);
            ToolResult next = registry.execute("get_doc", input);
            check("next page reads requested range", next.summary.contains("第 5-8 字符") && next.summary.contains("vers"));
            for (String code : new String[]{"DOC_NOT_FOUND", "NO_PERMISSION", "INVALID_PARAM"}) {
                response[0] = "{\"status\":\"fail\",\"errorCode\":\"" + code + "\",\"msgInfo\":\"Unavailable revision\"}";
                ToolResult failure = registry.execute("get_doc", input);
                check(code + " is a failed tool result", !failure.success && failure.error.contains(code));
            }
            input.remove("commitId");
            input.remove("offset");
            response[0] = "{\"status\":\"ok\",\"data\":{\"size\":7,\"docText\":\"current\"}}";
            ToolResult current = registry.execute("get_doc", input);
            check("current read omits revision", current.success && !request.containsKey("commitId")
                    && !current.summary.contains("历史版本") && !current.summary.contains("commitId="));
        } finally {
            server.stop(0);
        }
        System.out.println("TestHistoryReadTool: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            pass++;
            System.out.println("[PASS] " + name);
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }
}
