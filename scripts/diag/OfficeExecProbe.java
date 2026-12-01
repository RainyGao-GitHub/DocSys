import com.DocSystem.agent.browser.BrowserRuntime;
import com.DocSystem.agent.client.DocSysClient;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 诊断探针：绕过 LLM 直连 office worker，复现 office_edit 回执链路。用法见 main。 */
public class OfficeExecProbe {
    static long seq;
    static BufferedWriter workerInput;
    static java.util.concurrent.BlockingQueue<String> replies = new java.util.concurrent.LinkedBlockingQueue<>();

    public static void main(String[] args) throws Exception {
        String base = "http://127.0.0.1:8100/DocSystem";
        String mode = args.length > 0 ? args[0] : "read";           // read | exec | close
        String opFile = args.length > 1 ? args[1] : null;           // exec 模式：op 的 JSON 文件路径
        String vid = System.getProperty("vid", "5");
        String path = System.getProperty("path", "");
        String name = System.getProperty("name", "MxsDoc商业计划书20260705.pptx");

        DocSysClient client = new DocSysClient(base);
        Map<String, Object> login = client.login("Admin", "Admin");
        System.out.println("[probe] login: " + login.get("status"));
        if (!"ok".equals(login.get("status"))) System.exit(1);
        Map<String, Object> ticketReply = client.getAIOfficeTicket(Integer.valueOf(vid), path, name);
        System.out.println("[probe] ticket status: " + ticketReply.get("status"));
        Object data = ticketReply.get("data");
        Object ticket = data instanceof Map ? ((Map<?, ?>) data).get("ticket") : null;
        if (!(ticket instanceof String)) { System.out.println("[probe] 无票据: " + ticketReply); System.exit(1); }

        Path home = BrowserRuntime.home(null);
        Process worker = BrowserRuntime.worker(home, BrowserRuntime.OFFICE_WORKER).start();
        workerInput = new BufferedWriter(new OutputStreamWriter(worker.getOutputStream(), StandardCharsets.UTF_8));
        Thread reader = new Thread(() -> {
            try (BufferedReader out = new BufferedReader(new InputStreamReader(worker.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) replies.offer(line);
            } catch (Exception ignored) {
            } finally {
                replies.offer("");
            }
        }, "probe-worker-out");
        reader.setDaemon(true);
        reader.start();
        Thread errors = new Thread(() -> {
            try (java.io.InputStream err = worker.getErrorStream()) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = err.read(buffer)) != -1) System.err.write(buffer, 0, read);
            } catch (Exception ignored) {
            }
        }, "probe-worker-err");
        errors.setDaemon(true);
        errors.start();

        JSONObject open = call("open", new JSONObject(), (json) -> {
            json.put("baseUrl", base);
            json.put("reposId", Integer.valueOf(vid));
            json.put("path", path);
            json.put("name", name);
            json.put("ticket", ticket);
        });
        System.out.println("[probe] open: success=" + open.getBooleanValue("success") + " code=" + open.getString("code"));
        if (!open.getBooleanValue("success")) { worker.destroyForcibly(); System.exit(1); }

        if ("read".equals(mode)) {
            JSONObject read = call("read", new JSONObject(), json -> json.put("slide", 0));
            System.out.println("[probe] read success=" + read.getBooleanValue("success"));
            System.out.println(read.toJSONString());
        } else if ("exec".equals(mode)) {
            JSONObject op = JSON.parseObject(new String(java.nio.file.Files.readAllBytes(Paths.get(opFile)), StandardCharsets.UTF_8));
            JSONObject execParams = new JSONObject();
            execParams.put("ops", new com.alibaba.fastjson.JSONArray(java.util.Collections.singletonList(op)));
            JSONObject exec = call("exec", execParams, json -> { });
            System.out.println("[probe] exec 回执原文：");
            System.out.println(exec.toJSONString());
        }
        JSONObject close = call("close", new JSONObject(), json -> { });
        System.out.println("[probe] close: " + close.getBooleanValue("success"));
        if (!worker.waitFor(10, TimeUnit.SECONDS)) worker.destroyForcibly();
    }

    static JSONObject call(String action, JSONObject params, java.util.function.Consumer<JSONObject> fill) throws Exception {
        JSONObject request = new JSONObject();
        request.put("id", ++seq);
        request.put("action", action);
        fill.accept(params);
        request.put("params", params);
        workerInput.write(request.toJSONString());
        workerInput.newLine();
        workerInput.flush();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos("open".equals(action) ? 90 : 45);
        while (System.nanoTime() < deadline) {
            String line = replies.poll(200, TimeUnit.MILLISECONDS);
            if (line == null) {
                continue;
            }
            if (line.isEmpty()) throw new IllegalStateException("worker 输出关闭");
            JSONObject reply = JSON.parseObject(line);
            if (reply.getLongValue("id") == seq) return reply;
        }
        throw new IllegalStateException("worker 超时：" + action);
    }
}
