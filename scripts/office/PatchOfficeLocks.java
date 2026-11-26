import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import com.oracle.truffle.api.impl.asm.*;

/**
 * Make the release spreadsheet lock handling safe for a single-server (non-Redis) deployment.
 *
 * 1. Object locks (conditional-format manager, drawings) may carry a null rangeOrObjectId.
 *    The release check calls oldBlock.rangeOrObjectId.equals(...) for a second object lock of
 *    the same user and sheet.
 * 2. After a denied lock, getLockExcel(dockey, docData) returns the current locks, but its
 *    Redis switch is inverted (every sibling method uses Redis only when redisEn is true), so
 *    without Redis it dereferences the null client.
 * Either NullPointerException escapes while the document sync lock is held, so every later
 * lock request of that document waits forever and saving stops.
 */
public class PatchOfficeLocks {
    public static void main(String[] args) throws Exception {
        final int[] hooks = {0};
        final String owner = "com/DocSystem/websocket/OfficeBase";
        try (ZipFile input = new ZipFile(args[0]); ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(Paths.get(args[1])))) {
            Enumeration<? extends ZipEntry> entries = input.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                byte[] data;
                try (InputStream stream = input.getInputStream(entry); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[16384]; int count;
                    while ((count = stream.read(buffer)) != -1) bytes.write(buffer, 0, count);
                    data = bytes.toByteArray();
                }
                if (entry.getName().equals(owner + ".class")) {
                    ClassReader reader = new ClassReader(data);
                    ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                    reader.accept(new ClassVisitor(Opcodes.ASM7, writer) {
                        @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                            MethodVisitor original = super.visitMethod(access, name, descriptor, signature, exceptions);
                            if (name.equals("getLockExcel") && descriptor.equals("(Ljava/lang/String;Lcom/DocSystem/websocket/DocData;)Ljava/util/ArrayList;")) {
                                return new MethodVisitor(Opcodes.ASM7, original) {
                                    boolean switchRead;
                                    @Override public void visitFieldInsn(int opcode, String target, String field, String desc) {
                                        switchRead = opcode == Opcodes.GETSTATIC && target.equals(owner) && field.equals("redisEn");
                                        super.visitFieldInsn(opcode, target, field, desc);
                                    }
                                    @Override public void visitJumpInsn(int opcode, Label label) {
                                        if (switchRead && opcode == Opcodes.IFEQ) { hooks[0]++; opcode = Opcodes.IFNE; }
                                        switchRead = false;
                                        super.visitJumpInsn(opcode, label);
                                    }
                                };
                            }
                            if (!name.equals("checkLockExcelLocal") && !name.equals("checkLockExcelRedis")) return original;
                            return new MethodVisitor(Opcodes.ASM7, original) {
                                @Override public void visitMethodInsn(int opcode, String target, String method, String desc, boolean itf) {
                                    if (opcode == Opcodes.INVOKEVIRTUAL && target.equals("java/lang/Object") && method.equals("equals")
                                            && desc.equals("(Ljava/lang/Object;)Z")) {
                                        hooks[0]++;
                                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false);
                                        return;
                                    }
                                    super.visitMethodInsn(opcode, target, method, desc, itf);
                                }
                            };
                        }
                    }, 0);
                    data = writer.toByteArray();
                }
                ZipEntry result = new ZipEntry(entry.getName()); result.setTime(0); output.putNextEntry(result); output.write(data); output.closeEntry();
            }
        }
        if (hooks[0] != 3) throw new IllegalStateException("Expected two lock comparisons and one Redis switch, found " + hooks[0]);
    }
}
