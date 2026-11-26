package com.DocSystem.agent.office;

import com.DocSystem.agent.run.RunCancellation;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.openxmlformats.schemas.presentationml.x2006.main.CTShape;

public class TestOfficeVerificationProcess {
    public static void main(String[] args) throws Exception {
        testSparseIds();
        testImageHeavyPresentation();
        failure("memory", "VERIFICATION_MEMORY_LIMIT");
        failure("crash", "VERIFIER_PROCESS_FAILED");
        failure("missing", "VERIFIER_INVALID_RESULT");
        failure("sleep", "VERIFICATION_TIMEOUT");
        testCancellation();
        System.out.println("TestOfficeVerificationProcess: sparse ids, bounded failures, cancellation and cleanup passed");
    }

    private static void testSparseIds() throws Exception {
        JSONObject observation = JSON.parseObject("{full:true,slides:[]}");
        byte[] bytes;
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            for (int s = 0; s < 120; s++) {
                XSLFSlide slide = ppt.createSlide();
                JSONObject expected = JSON.parseObject("{shapes:[]}");
                observation.getJSONArray("slides").add(expected);
                for (int n = 0; n < 8; n++) {
                    String text = "Slide " + s + " object " + n;
                    XSLFTextBox shape = slide.createTextBox(); shape.clearText();
                    XSLFTextRun run = shape.addNewTextParagraph().addNewTextRun();
                    run.setText(text); run.setFontFamily("Arial"); run.setFontSize(12.0);
                    ((CTShape) shape.getXmlObject()).getNvSpPr().getCNvPr().setId(2000000000L + s * 100 + n);
                    JSONObject item = JSON.parseObject("{paragraphs:[{runs:[{format:{font:'Arial',size:12}}]}]}");
                    item.put("text", text);
                    JSONObject paragraph = item.getJSONArray("paragraphs").getJSONObject(0);
                    paragraph.put("text", text); paragraph.getJSONArray("runs").getJSONObject(0).put("text", text);
                    expected.getJSONArray("shapes").add(item);
                }
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream(); ppt.write(output); bytes = output.toByteArray();
        }
        byte[] before = MessageDigest.getInstance("SHA-256").digest(bytes);
        JSONObject result = OfficeVerificationProcess.verify("pptx", observation, bytes);
        require("VERIFIED".equals(result.getString("status")) && result.getIntValue("checkedTextShapes") == 960,
                "120 slides with sparse 2-billion ids must verify: " + result);
        require("5.5.1".equals(result.getJSONObject("parser").getString("poiVersion")), "Pinned sparse-id parser must execute");
        require(Arrays.equals(before, MessageDigest.getInstance("SHA-256").digest(bytes)), "Verification must not rewrite object ids or source bytes");
        JSONObject changed = observation.getJSONArray("slides").getJSONObject(119).getJSONArray("shapes").getJSONObject(7);
        changed.put("text", "wrong text");
        require("MISMATCH".equals(OfficeVerificationProcess.verify("pptx", observation, bytes).getString("status")),
                "Large-id support must still reject incorrect content on the final slide");
        System.out.println("Sparse-id acceptance: " + result.getJSONObject("parser"));
    }

    private static ProcessBuilder builder(String mode, Path marker) throws Exception {
        Path classes = Paths.get(TestOfficeVerificationProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx32m", "-cp", classes.toString(), FaultWorker.class.getName(), mode, marker.toString());
    }

    private static void testImageHeavyPresentation() throws Exception {
        JSONObject observation = JSON.parseObject("{full:true,slides:[]}");
        java.util.Random random = new java.util.Random(4916);
        byte[] snapshot;
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            for (int page = 0; page < 24; page++) {
                java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(640, 480, java.awt.image.BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, random.nextInt());
                ByteArrayOutputStream encoded = new ByteArrayOutputStream();
                javax.imageio.ImageIO.write(image, "png", encoded);
                byte[] png = encoded.toByteArray();
                XSLFSlide slide = ppt.createSlide();
                slide.createPicture(ppt.addPicture(png, org.apache.poi.sl.usermodel.PictureData.PictureType.PNG));
                StringBuilder hash = new StringBuilder();
                for (byte value : MessageDigest.getInstance("SHA-256").digest(png)) hash.append(String.format("%02x", value & 255));
                JSONObject item = JSON.parseObject("{shapes:[{type:'image'}]}");
                item.getJSONArray("shapes").getJSONObject(0).put("imageHash", hash.toString());
                observation.getJSONArray("slides").add(item);
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream(); ppt.write(output); snapshot = output.toByteArray();
        }
        require(snapshot.length > 20 * 1024 * 1024, "Image fixture must be larger than 20 MiB");
        JSONObject result = OfficeVerificationProcess.verify("pptx", observation, snapshot);
        require("VERIFIED".equals(result.getString("status")) && result.getIntValue("checkedImages") == 24,
                "Image-heavy presentation must verify within the isolated heap: " + result);
        System.out.println("Image-heavy acceptance bytes=" + snapshot.length + " parser=" + result.getJSONObject("parser"));
    }

    private static void failure(String mode, String code) throws Exception {
        Path marker = Files.createTempFile("verification-child-", ".txt");
        try {
            try {
                OfficeVerificationProcess.run(builder(mode, marker), "pptx", new JSONObject(), new byte[]{1}, 1200);
                throw new AssertionError("Expected failure: " + mode);
            } catch (OfficeVerificationProcess.Failure expected) {
                require(code.equals(expected.code), "Expected " + code + ", got " + expected.code);
            }
            require(!Files.exists(Paths.get(new String(Files.readAllBytes(marker), StandardCharsets.UTF_8))),
                    "Worker temporary data must be removed after " + mode);
        } finally { Files.deleteIfExists(marker); }
    }

    private static void testCancellation() throws Exception {
        Path marker = Files.createTempFile("verification-cancel-", ".txt");
        RunCancellation cancel = new RunCancellation();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            cancel.bind();
            try {
                OfficeVerificationProcess.run(builder("sleep", marker), "pptx", new JSONObject(), new byte[]{1}, 30000);
                failed.set(new AssertionError("Cancelled worker returned normally"));
            } catch (CancellationException expected) { }
            catch (Throwable unexpected) { failed.set(unexpected); }
            finally { cancel.unbind(); }
        });
        try {
            worker.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (Files.size(marker) == 0 && worker.isAlive() && System.nanoTime() < deadline) Thread.sleep(20);
            require(Files.size(marker) > 0, "Child must start before cancellation");
            cancel.cancel(); worker.join(5000);
            require(!worker.isAlive() && failed.get() == null, "Cancellation must terminate child promptly: " + failed.get());
            require(!Files.exists(Paths.get(new String(Files.readAllBytes(marker), StandardCharsets.UTF_8))), "Cancelled input removed");
        } finally { cancel.cancel(); worker.join(5000); Files.deleteIfExists(marker); }
    }

    public static class FaultWorker {
        public static void main(String[] args) throws Exception {
            Files.write(Paths.get(args[1]), Paths.get(args[3]).getParent().toString().getBytes(StandardCharsets.UTF_8));
            if ("memory".equals(args[0])) Runtime.getRuntime().halt(73);
            if ("crash".equals(args[0])) throw new AssertionError("Synthetic parser fatal error");
            if ("sleep".equals(args[0])) Thread.sleep(30000);
        }
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
