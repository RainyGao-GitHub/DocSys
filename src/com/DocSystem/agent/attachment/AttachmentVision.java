package com.DocSystem.agent.attachment;

import com.DocSystem.agent.llm.ResolvedLlmConfig;
import com.DocSystem.agent.run.RunCancellation;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Builds image parts from the authenticated user's explicitly selected current uploads. */
public final class AttachmentVision {
    public static final int MAX_DIMENSION = 8192;
    public static final long MAX_PIXELS = 20_000_000L;
    /** Request-local marker; never persist it or send it to the model endpoint. */
    public static final String CURRENT_TURN = "docsysCurrentTurn";
    public static final String TOOL_IMAGE = "docsysToolImage";

    private AttachmentVision() { }

    public static final class Result {
        public final Map<String, Object> userMessage;
        public final List<String> notices;
        public final int imageCount;

        private Result(Map<String, Object> userMessage, List<String> notices, int imageCount) {
            this.userMessage = userMessage;
            this.notices = Collections.unmodifiableList(new ArrayList<>(notices));
            this.imageCount = imageCount;
        }
    }

    /** userId must come from authentication, never from attachment metadata. */
    public static Result buildUserMessage(String text, String userId, String sessionId,
            List<AgentAttachmentSupport.Item> currentAttachments, ResolvedLlmConfig resolved) {
        RunCancellation.checkCurrent();
        List<String> notices = new ArrayList<>();
        List<Map<String, Object>> parts = new ArrayList<>();
        Map<String, Object> textPart = new LinkedHashMap<>();
        textPart.put("type", "text");
        parts.add(textPart);
        StringBuilder content = new StringBuilder(text == null ? "" : text);
        List<AgentAttachmentSupport.Item> attachments = currentAttachments == null
                ? Collections.emptyList() : currentAttachments;
        if (attachments.size() <= AgentAttachmentSupport.MAX_ATTACHMENTS) {
            for (AgentAttachmentSupport.Item item : attachments) {
                if (item != null && item.id != null && item.id.equals(AgentAttachmentSupport.sanitizeName(item.id))) {
                    content.append("\n[本轮附件：").append(item.id).append(']');
                }
            }
        }
        if (attachments.size() > AgentAttachmentSupport.MAX_ATTACHMENTS) {
            notices.add("附件数量超过上限 10 个，本轮未发送图片");
        } else if (!attachments.isEmpty() && (resolved == null || !resolved.supportsVision)) {
            notices.add("当前接入未启用图片输入，本轮仅发送文字和附件元信息，未发送图片内容");
        } else if (!attachments.isEmpty()) {
            String userKey = AgentAttachmentSupport.safeSegment(userId, "anon");
            String sessionKey = AgentAttachmentSupport.sessionKey(sessionId);
            if (userId == null || !userKey.equals(userId)
                    || !sessionKey.equals(AgentAttachmentSupport.safeSegment(sessionKey, "default"))) {
                notices.add("当前用户或会话标识无法唯一映射附件目录，本轮未发送图片");
            } else {
                Set<String> seen = new HashSet<>();
                for (AgentAttachmentSupport.Item item : attachments) {
                    RunCancellation.checkCurrent();
                    String id = item == null ? null : item.id;
                    if (id == null || !id.equals(AgentAttachmentSupport.sanitizeName(id))) {
                        notices.add("附件标识非法，未读取或发送图片");
                        continue;
                    }
                    if (!seen.add(id)) continue;
                    if (!"image".equals(AgentAttachmentSupport.kindOf(id))) {
                        notices.add("附件「" + id + "」为非图片附件，保留文字读取路径，未作为图片发送");
                        continue;
                    }
                    try {
                        Path root = AgentAttachmentSupport.rootDir().toPath().toRealPath();
                        Path expected = root.resolve(userKey).resolve(sessionKey).resolve(id);
                        if (!Files.isRegularFile(expected, LinkOption.NOFOLLOW_LINKS)
                                || !expected.toRealPath().equals(expected)) {
                            throw new IOException("附件不存在、已过期或路径越出当前用户会话");
                        }
                        long size = Files.size(expected);
                        if (size == 0 || size > AgentAttachmentSupport.MAX_FILE_BYTES) {
                            throw new IOException("图片为空或超过单文件 20 MiB 上限");
                        }
                        byte[] bytes;
                        try (InputStream in = Files.newInputStream(expected, LinkOption.NOFOLLOW_LINKS);
                             ByteArrayOutputStream out = new ByteArrayOutputStream((int) size)) {
                            byte[] buffer = new byte[8192];
                            int count;
                            while ((count = in.read(buffer)) != -1) {
                                RunCancellation.checkCurrent();
                                if ((long) out.size() + count > AgentAttachmentSupport.MAX_FILE_BYTES) {
                                    throw new IOException("图片超过单文件 20 MiB 上限");
                                }
                                out.write(buffer, 0, count);
                            }
                            bytes = out.toByteArray();
                        }
                        String mime;
                        int width;
                        int height;
                        try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
                            if (!readers.hasNext()) {
                                throw new IOException("文件不是可解码图片，或当前运行环境没有此格式的解码器");
                            }
                            ImageReader reader = readers.next();
                            try {
                                reader.setInput(input);
                                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                                if ("jpeg".equals(format) || "jpg".equals(format)) mime = "image/jpeg";
                                else if ("png".equals(format)) mime = "image/png";
                                else if ("gif".equals(format)) mime = "image/gif";
                                else if ("webp".equals(format)) mime = "image/webp";
                                else throw new IOException("图片格式不在 PNG/JPEG/GIF/WebP 支持范围，未发送原图");
                                width = reader.getWidth(0);
                                height = reader.getHeight(0);
                                if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION
                                        || (long) width * height > MAX_PIXELS) {
                                    throw new IOException("图片尺寸超过上限：单边 8192 像素、总计 2000 万像素");
                                }
                                if (reader.getNumImages(true) != 1) {
                                    throw new IOException("暂不发送动画或多帧图片，请提供单帧 PNG/JPEG");
                                }
                                final boolean[] warning = {false};
                                reader.addIIOReadWarningListener((source, message) -> warning[0] = true);
                                BufferedImage decoded = reader.read(0);
                                if (decoded == null) throw new IOException("图片解码失败，未发送图片");
                                decoded.flush();
                                if (warning[0]) throw new IOException("图片解码报告损坏或截断，未发送图片");
                            } finally {
                                reader.dispose();
                            }
                        }
                        RunCancellation.checkCurrent();
                        content.append("\n[图片元信息：").append(id).append("，").append(mime)
                                .append("，").append(width).append('×').append(height).append(']');
                        Map<String, Object> image = new LinkedHashMap<>();
                        image.put("url", "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes));
                        Map<String, Object> part = new LinkedHashMap<>();
                        part.put("type", "image_url");
                        part.put("image_url", image);
                        parts.add(part);
                    } catch (IOException e) {
                        RunCancellation.checkCurrent();
                        notices.add("附件「" + id + "」未发送图片：" + e.getMessage());
                    }
                }
            }
        }
        for (String notice : notices) content.append("\n[附件提示：").append(notice).append(']');
        textPart.put("text", content.toString());
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "user");
        message.put(CURRENT_TURN, true);
        message.put("content", parts.size() == 1 ? content.toString() : parts);
        return new Result(message, notices, parts.size() - 1);
    }

    /** Preserve text and image metadata in history without serializing URLs or base64. */
    public static String textOnlyContent(Object content) {
        if (content == null) return "";
        if (content instanceof String) return (String) content;
        if (!(content instanceof List)) throw new IllegalArgumentException("Unsupported message content");
        StringBuilder text = new StringBuilder();
        int images = 0;
        for (Object value : (List<?>) content) {
            if (!(value instanceof Map)) throw new IllegalArgumentException("Invalid content part");
            Map<?, ?> part = (Map<?, ?>) value;
            if ("text".equals(part.get("type"))) {
                Object valueText = part.get("text");
                if (valueText instanceof String) text.append((String) valueText);
            } else if ("image_url".equals(part.get("type"))) {
                images++;
            } else {
                throw new IllegalArgumentException("Unsupported content part type");
            }
        }
        if (images > 0) text.append("\n[图片元信息：").append(images).append(" 张，未附原图内容]");
        return text.toString();
    }
}
