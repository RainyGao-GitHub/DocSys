package com.DocSystem.agent.llm;

import com.DocSystem.agent.attachment.AgentAttachmentSupport;
import com.DocSystem.agent.attachment.AttachmentVision;
import com.DocSystem.agent.run.RunCancellation;
import com.alibaba.fastjson.JSON;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.zip.CRC32;

/** File ownership, image validation, and metadata-only history tests. */
public class TestAttachmentVision {
    private static int passed;

    public static void main(String[] args) throws Exception {
        String previousTmp = System.getProperty("java.io.tmpdir");
        Path environment = Files.createTempDirectory("docsys-vision-files-");
        System.setProperty("java.io.tmpdir", environment.toString());
        try {
            testFiles(environment);
            testSettings();
        } finally {
            System.setProperty("java.io.tmpdir", previousTmp);
            try (java.util.stream.Stream<Path> paths = Files.walk(environment)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
        System.out.println("TestAttachmentVision: " + passed + " passed, 0 failed");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    public static byte[] image(String format, int color) throws Exception {
        BufferedImage image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 3; x++) for (int y = 0; y < 2; y++) image.setRGB(x, y, color + x + y);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, format, out)) throw new AssertionError("No image writer: " + format);
        image.flush();
        return out.toByteArray();
    }

    public static AgentAttachmentSupport.Item save(String user, String session, String name, byte[] bytes) throws Exception {
        Path dir = AgentAttachmentSupport.sessionDir(user, session, true).toPath();
        Files.write(dir.resolve(name), bytes);
        return new AgentAttachmentSupport.Item(name, name, bytes.length);
    }

    private static AttachmentVision.Result build(String user, String session, boolean vision,
            AgentAttachmentSupport.Item... items) {
        return AttachmentVision.buildUserMessage("original question", user, session, Arrays.asList(items),
                new ResolvedLlmConfig("http://localhost/v1", "model", null, "test", vision));
    }

    private static void testFiles(Path environment) throws Exception {
        byte[] png = image("png", 0x442200);
        byte[] jpeg = image("jpeg", 0x117744);
        AgentAttachmentSupport.Item first = save("alice", "session", "misnamed.jpg", png);
        first.mime = "image/jpeg";
        first.kind = "text";
        first.size = -1;
        AgentAttachmentSupport.Item second = save("alice", "session", "second.jpeg", jpeg);
        save("alice", "session", "not-selected.png", image("png", 0x112244));
        AttachmentVision.Result result = build("alice", "session", true, first, second);
        check("builder marks the current user turn", Boolean.TRUE.equals(result.userMessage.get(AttachmentVision.CURRENT_TURN)));
        check("two selected images included", result.imageCount == 2 && result.notices.isEmpty());
        List<?> parts = (List<?>) result.userMessage.get("content");
        check("original text retained", ((Map<?, ?>) parts.get(0)).get("text").toString().startsWith("original question"));
        String data = ((Map<?, ?>) ((Map<?, ?>) parts.get(1)).get("image_url")).get("url").toString();
        check("decoded MIME overrides extension and supplied metadata", data.startsWith("data:image/png;base64,"));
        check("original image bytes retained", Arrays.equals(png, Base64.getDecoder().decode(data.substring(data.indexOf(',') + 1))));
        check("unselected directory image is not loaded", !JSON.toJSONString(result.userMessage).contains("not-selected"));
        String history = AttachmentVision.textOnlyContent(result.userMessage.get("content"));
        check("history keeps text, names, dimensions and count", history.contains("original question")
                && history.contains("misnamed.jpg") && history.contains("3×2") && history.contains("2 张"));
        check("history omits raw images", !history.contains("base64,") && !history.contains(Base64.getEncoder().encodeToString(png)));

        AttachmentVision.Result none = build("alice", "session", true);
        check("text-only builder output is also a new current turn", Boolean.TRUE.equals(none.userMessage.get(AttachmentVision.CURRENT_TURN)));
        check("no attachments preserve exact text", "original question".equals(none.userMessage.get("content")) && none.imageCount == 0 && none.notices.isEmpty());
        AttachmentVision.Result disabled = build("alice", "session", false, first);
        check("no-vision model gets only text and explicit feedback", disabled.imageCount == 0
                && disabled.userMessage.get("content") instanceof String && disabled.notices.toString().contains("当前接入未启用图片输入"));
        check("disabled setting does not claim model incapability", !disabled.notices.toString().contains("不支持视觉")
                && !disabled.notices.toString().contains("未声明视觉能力"));
        check("no-vision output omits bytes", !JSON.toJSONString(disabled.userMessage).contains("base64,"));
        AttachmentVision.Result missingConfig = AttachmentVision.buildUserMessage("x", "alice", "session", Arrays.asList(first), null);
        check("missing config stays text-only with accurate setup notice", missingConfig.imageCount == 0
                && missingConfig.notices.toString().contains("当前接入未启用图片输入"));
        check("duplicate image is sent once", build("alice", "session", true, first, first).imageCount == 1);

        AgentAttachmentSupport.Item bad = save("alice", "session", "fake.png", "not an image".getBytes("UTF-8"));
        AttachmentVision.Result partial = build("alice", "session", true, first, bad);
        check("bad image has explicit notice and valid image remains", partial.imageCount == 1 && partial.notices.toString().contains("可解码"));
        AgentAttachmentSupport.Item truncated = save("alice", "session", "truncated.png", Arrays.copyOf(png, 45));
        check("truncated image rejected", build("alice", "session", true, truncated).imageCount == 0);
        AgentAttachmentSupport.Item svg = save("alice", "session", "image.svg", "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes("UTF-8"));
        check("SVG is not claimed as supported raster vision", build("alice", "session", true, svg).imageCount == 0);
        AgentAttachmentSupport.Item bmp = save("alice", "session", "image.bmp", image("bmp", 0x113355));
        check("unsupported decoded format is explained", build("alice", "session", true, bmp).notices.toString().contains("支持范围"));
        AgentAttachmentSupport.Item text = save("alice", "session", "notes.txt", "hello".getBytes("UTF-8"));
        check("non-image attachment keeps textual path", build("alice", "session", true, text).notices.toString().contains("文字读取路径"));
        AgentAttachmentSupport.Item empty = save("alice", "session", "empty.png", new byte[0]);
        check("empty image rejected", build("alice", "session", true, empty).notices.toString().contains("为空"));

        Path oversized = AgentAttachmentSupport.sessionDir("alice", "session", false).toPath().resolve("big.png");
        try (RandomAccessFile file = new RandomAccessFile(oversized.toFile(), "rw")) {
            file.setLength(AgentAttachmentSupport.MAX_FILE_BYTES + 1);
        }
        check("actual file size enforces 20 MiB", build("alice", "session", true,
                new AgentAttachmentSupport.Item("big.png", "big.png", 1)).notices.toString().contains("20 MiB"));
        for (int[] size : new int[][]{{8193, 1}, {5000, 5000}}) {
            byte[] huge = png.clone();
            ByteBuffer.wrap(huge, 16, 8).putInt(size[0]).putInt(size[1]);
            CRC32 crc = new CRC32();
            crc.update(huge, 12, 17);
            ByteBuffer.wrap(huge, 29, 4).putInt((int) crc.getValue());
            AgentAttachmentSupport.Item item = save("alice", "session", "dimensions.png", huge);
            check("dimensions checked before decoding " + size[0] + "x" + size[1],
                    build("alice", "session", true, item).notices.toString().contains("尺寸超过上限"));
        }
        List<AgentAttachmentSupport.Item> ten = new ArrayList<>();
        for (int i = 0; i < 10; i++) ten.add(save("alice", "session", "image-" + i + ".png", png));
        ResolvedLlmConfig config = new ResolvedLlmConfig("http://localhost/v1", "m", null, "test", true);
        check("ten images accepted", AttachmentVision.buildUserMessage("x", "alice", "session", ten, config).imageCount == 10);
        ten.add(first);
        AttachmentVision.Result tooMany = AttachmentVision.buildUserMessage("x", "alice", "session", ten, config);
        check("eleven attachments reject image batch visibly", tooMany.imageCount == 0 && tooMany.notices.toString().contains("10 个"));

        AgentAttachmentSupport.Item foreign = save("bob", "session", "private.png", png);
        check("another user's attachment is never read", build("alice", "session", true, foreign).imageCount == 0);
        check("other session is never scanned", build("alice", "other", true, first).imageCount == 0);
        check("path traversal rejected rather than sanitized into a valid image", build("alice", "session", true,
                new AgentAttachmentSupport.Item("../misnamed.jpg", "x", 1)).imageCount == 0);
        check("HTTP file URL rejected", build("alice", "session", true,
                new AgentAttachmentSupport.Item("http://localhost/file.png?cookie=secret", "x", 1)).imageCount == 0);
        check("ambiguous normalized identity does not share alice's directory", build("a.lice", "session", true, first).imageCount == 0);
        check("missing authenticated identity rejected", build(null, "session", true, first).imageCount == 0);
        Path outside = environment.resolve("outside.png");
        Files.write(outside, png);
        Path aliceDir = AgentAttachmentSupport.sessionDir("alice", "session", false).toPath();
        Files.createSymbolicLink(aliceDir.resolve("linked.png"), outside);
        check("file symlink cannot escape upload directory", build("alice", "session", true,
                new AgentAttachmentSupport.Item("linked.png", "x", 1)).imageCount == 0);
        Files.createSymbolicLink(aliceDir.getParent().resolve("linked-session"),
                AgentAttachmentSupport.sessionDir("bob", "session", false).toPath());
        check("session symlink cannot expose another user", build("alice", "linked-session", true, foreign).imageCount == 0);

        AgentAttachmentSupport.Item gif = save("alice", "session", "one.gif", image("gif", 0x114466));
        check("single-frame GIF decoded", build("alice", "session", true, gif).imageCount == 1);
        Path animation = aliceDir.resolve("animated.gif");
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(animation.toFile())) {
            writer.setOutput(out);
            writer.prepareWriteSequence(null);
            BufferedImage frame = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
            writer.writeToSequence(new IIOImage(frame, null, null), null);
            writer.writeToSequence(new IIOImage(frame, null, null), null);
            writer.endWriteSequence();
            frame.flush();
        } finally {
            writer.dispose();
        }
        check("animated GIF is explicitly rejected", build("alice", "session", true,
                new AgentAttachmentSupport.Item("animated.gif", "x", 1)).notices.toString().contains("多帧"));

        RunCancellation cancellation = new RunCancellation();
        cancellation.bind();
        try {
            cancellation.cancel();
            try {
                build("alice", "session", true, first);
                throw new AssertionError("Cancelled attachment read returned normally");
            } catch (CancellationException expected) {
                check("attachment builder preserves cancellation", true);
            }
        } finally {
            cancellation.unbind();
        }
    }

    private static void testSettings() {
        check("missing vision setting defaults false", !ResolvedLlmConfig.parseSupportsVision(null));
        check("boolean true enables vision", ResolvedLlmConfig.parseSupportsVisionFromJson("{\"supportsVision\":true}"));
        check("string true enables vision", ResolvedLlmConfig.parseSupportsVisionFromJson("{\"supportsVision\":\"true\"}"));
        for (String raw : new String[]{"{}", "{broken", "", "{\"supportsVision\":false}", "{\"supportsVision\":1}", "{\"supportsVision\":\"yes\"}"}) {
            check("unrecognized setting stays false: " + raw, !ResolvedLlmConfig.parseSupportsVisionFromJson(raw));
        }
        ResolvedLlmConfig resolved = new ResolvedLlmConfig("http://localhost/v1", "m", "key", "name", true, 128);
        check("max-token copy retains vision capability", resolved.withMaxTokens(256).supportsVision);
        check("v1 endpoint selects OpenAI format", resolved.openAiCompatible);
        check("Ollama endpoint keeps native format", !new ResolvedLlmConfig("http://localhost:11434", "m", null, "m", true).openAiCompatible);
    }
}
