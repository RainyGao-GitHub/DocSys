import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import com.oracle.truffle.api.impl.asm.*;
import com.oracle.truffle.api.impl.asm.commons.AdviceAdapter;
import com.oracle.truffle.api.impl.asm.tree.*;

/** Preserve the release engine, adding only audited Office protocol corrections. */
public class PatchSpreadsheetEngine {
    public static void main(String[] args) throws Exception {
        final int[] hooks = {0};
        final String base = "com/DocSystem/websocket/office/OOXML/";
        final String extension = base + "OOX/Drawing/COfficeArtExtension";
        final String xmlReader = "com/DocSystem/websocket/office/t/a/c";
        final String helper = "com/DocSystem/agent/office/SpreadsheetImportSupport";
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
                String owner = entry.getName().replace(".class", "");
                if (owner.equals(base + "OOX/Spreadsheet/CXlsx") || owner.equals(base + "BinXlsxRW/BinaryStyleTableWriter")
                        || owner.equals(base + "BinXlsxRW/BinaryStyleTableReader")
                        || owner.equals(base + "BinDocxRW/Binary_NumberingTableReader")
                        || owner.equals(base + "PPTX/nsTheme/FmtScheme")
                        || owner.equals(base + "PPTX/Logic/SysClr")
                        || owner.equals(base + "PPTX/Logic/UniColor")
                        || owner.equals("com/DocSystem/websocket/office/t/a/c")
                        || owner.equals("com/DocSystem/websocket/office/t/a/b")
                        || owner.equals(base + "OOX/Spreadsheet/CText")
                        || owner.equals(base + "OOX/Spreadsheet/CGrouping")
                        || owner.equals(extension)
                        || owner.equals(base + "BinXlsxRW/BinaryCommentReader")
                        || owner.equals(base + "OOX/Spreadsheet/CThreadedComments")
                        || owner.equals(base + "OOX/Spreadsheet/CThreadedComment")
                        || owner.equals(base + "BinDocxRW/Binary_tblPrReader")
                        || owner.equals(base + "BinDocxRW/Binary_DocumentTableReader")) {
                    ClassReader reader = new ClassReader(data);
                    // The border hook uses arguments absent from the last frame; the extension loops add a local.
                    int writerFlags = owner.equals(base + "BinXlsxRW/BinaryStyleTableWriter") || owner.equals(extension)
                            ? ClassWriter.COMPUTE_FRAMES : ClassWriter.COMPUTE_MAXS;
                    ClassWriter writer = new ClassWriter(reader, writerFlags);
                    reader.accept(new ClassVisitor(Opcodes.ASM7, writer) {
                        @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                            MethodVisitor original = super.visitMethod(access, name, descriptor, signature, exceptions);
                            if (owner.equals(extension) && name.equals("fromXML") && descriptor.equals("(L" + xmlReader + ";)V")) {
                                return new MethodNode(Opcodes.ASM7, access, name, descriptor, signature, exceptions) {
                                    @Override public void visitEnd() {
                                        for (String container : Arrays.asList("conditionalFormattings", "slicerCachePivotTables", "dataDisplayOptions16")) {
                                            hoistContainerDepth(this, xmlReader, container);
                                            hooks[0]++;
                                        }
                                        accept(original);
                                    }
                                };
                            }
                            if (owner.endsWith("/SysClr")) {
                                final String colors = "com/DocSystem/agent/office/SystemColorImportSupport";
                                if (name.equals("Copy") && descriptor.equals("(L"+owner+";)L"+owner+";")) {
                                    return new MethodVisitor(Opcodes.ASM7, original) {
                                        @Override public void visitMethodInsn(int opcode, String target, String method, String desc, boolean itf) {
                                            super.visitMethodInsn(opcode, target, method, desc, itf);
                                            if (opcode == Opcodes.INVOKESPECIAL && target.equals(owner) && method.equals("<init>") && desc.equals("()V")) {
                                                hooks[0]++; super.visitInsn(Opcodes.DUP);
                                                super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, owner, "SysClr_SysClr", "()V", false);
                                            }
                                        }
                                    };
                                }
                                final boolean dom = name.equals("fromXML") && descriptor.equals("(Lcom/DocSystem/websocket/office/t/a/e;)V");
                                final boolean attributes = name.equals("ReadAttributes") && descriptor.equals("(Lcom/DocSystem/websocket/office/t/a/c;)V");
                                final boolean copy = name.equals("SysClr_copy");
                                final boolean resolve = name.equals("FillRGBFromVal");
                                if (dom || attributes || copy || resolve) {
                                    hooks[0]++;
                                    return new AdviceAdapter(Opcodes.ASM7, original, access, name, descriptor) {
                                        @Override protected void onMethodEnter() {
                                            if (dom || attributes) {
                                                loadThis(); loadArg(0);
                                                visitMethodInsn(INVOKESTATIC, colors, "read", "(L" + owner + ";Lcom/DocSystem/websocket/office/t/a/" + (dom ? "e" : "c") + ";)V", false);
                                            } else if (resolve) {
                                                loadThis(); visitMethodInsn(INVOKESTATIC, colors, "restore", "(L" + owner + ";)Z", false);
                                                Label normal = new Label(); visitJumpInsn(IFEQ, normal); returnValue();
                                                visitLabel(normal); visitFrame(F_NEW, 1, new Object[]{owner}, 0, null);
                                            }
                                        }
                                        @Override protected void onMethodExit(int opcode) {
                                            if (copy && opcode == RETURN) {
                                                loadThis(); loadArg(0);
                                                visitMethodInsn(INVOKESTATIC, colors, "copy", "(L" + owner + ";L" + owner + ";)V", false);
                                            }
                                        }
                                    };
                                }
                            }
                            if (owner.endsWith("/UniColor") && name.equals("fromPPTY")) {
                                hooks[0]++;
                                return new MethodVisitor(Opcodes.ASM7, original) {
                                    @Override public void visitFieldInsn(int opcode, String target, String field, String desc) {
                                        if (opcode == Opcodes.PUTFIELD && target.equals("com/DocSystem/websocket/office/common/a/k") && field.equals("m_pPointer")) {
                                            super.visitInsn(Opcodes.DUP);
                                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/DocSystem/agent/office/SystemColorImportSupport",
                                                    "readBinary", "(Ljava/lang/Object;)V", false);
                                        }
                                        super.visitFieldInsn(opcode, target, field, desc);
                                    }
                                };
                            }
                            if (owner.equals("com/DocSystem/websocket/office/t/a/b") && name.equals("a") && descriptor.equals("()V"))
                                return new MethodVisitor(Opcodes.ASM7, original) {
                                    @Override public void visitMethodInsn(int opcode, String target, String method, String desc, boolean itf) {
                                        super.visitMethodInsn(opcode, target, method, desc, itf);
                                        if (target.equals(owner) && (method.equals("k") || method.equals("l")) && desc.equals("()Ljava/lang/String;")) {
                                            hooks[0]++; super.visitVarInsn(Opcodes.ALOAD, 0); super.visitInsn(Opcodes.SWAP);
                                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/DocSystem/agent/office/OfficeXmlNameSupport",
                                                    "qualifiedName", "(Lcom/DocSystem/websocket/office/t/a/d;Ljava/lang/String;)Ljava/lang/String;", false);
                                        }
                                    }
                                };
                            if (owner.endsWith("/Binary_tblPrReader") && name.equals("Read_RowPr")
                                    && descriptor.equals("(BILjava/lang/Object;)I")) return new MethodVisitor(Opcodes.ASM7, original) {
                                @Override public void visitFieldInsn(int opcode, String target, String field, String desc) {
                                    super.visitFieldInsn(opcode, target, field, desc);
                                    if (opcode == Opcodes.GETFIELD && target.equals(base + "BinDocxRW/RowHeight")
                                            && field.equals("HRule") && desc.equals("B")) {
                                        hooks[0]++; super.visitVarInsn(Opcodes.ALOAD, 5);
                                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/DocSystem/agent/office/WordTableExportSupport",
                                                "writeMinimumHeightRule", "(BLcom/DocSystem/websocket/office/common/g/a;)B", false);
                                    }
                                }
                            };
                            if (owner.endsWith("/Spreadsheet/CText") && name.equals("trimString")) {
                                hooks[0]++; original.visitCode();
                                original.visitVarInsn(Opcodes.ALOAD, 1); original.visitVarInsn(Opcodes.ILOAD, 2);
                                original.visitMethodInsn(Opcodes.INVOKESTATIC, helper, "readText",
                                        "(Lcom/DocSystem/websocket/office/common/NSCommon/nullable;I)V", false);
                                original.visitInsn(Opcodes.RETURN); original.visitMaxs(2, 3); original.visitEnd();
                                return null;
                            }
                            if (owner.endsWith("/Spreadsheet/CGrouping") && name.equals("FromString")
                                    && descriptor.equals("(Ljava/lang/String;)I")) {
                                hooks[0]++; original.visitCode();
                                original.visitVarInsn(Opcodes.ALOAD, 0); original.visitVarInsn(Opcodes.ALOAD, 1);
                                original.visitMethodInsn(Opcodes.INVOKESTATIC, helper, "readChartGrouping",
                                        "(L" + owner + ";Ljava/lang/String;)I", false);
                                original.visitInsn(Opcodes.IRETURN); original.visitMaxs(2, 2); original.visitEnd();
                                return null;
                            }
                            if (owner.endsWith("/BinaryCommentReader") && name.equals("ReadComment")) {
                                return new MethodVisitor(Opcodes.ASM7, original) {
                                    @Override public void visitMethodInsn(int opcode, String target, String method, String desc, boolean itf) {
                                        super.visitMethodInsn(opcode, target, method, desc, itf);
                                        if (opcode == Opcodes.INVOKESPECIAL && method.equals("<init>") && desc.equals("()V")
                                                && target.equals(base + "OOX/Spreadsheet/CThreadedComment")) {
                                            // The port's Java constructors leave all nullable fields uninitialized.
                                            hooks[0]++; super.visitInsn(Opcodes.DUP);
                                            super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, target, "CThreadedComment_init", "()V", false);
                                        }
                                    }
                                };
                            }
                            if (owner.endsWith("/Spreadsheet/CThreadedComments") && name.equals("CThreadedComments_init")) {
                                hooks[0]++;
                                return new AdviceAdapter(Opcodes.ASM7, original, access, name, descriptor) {
                                    @Override protected void onMethodEnter() {
                                        loadThis();
                                        visitTypeInsn(NEW, "java/util/HashMap"); dup();
                                        visitMethodInsn(INVOKESPECIAL, "java/util/HashMap", "<init>", "()V", false);
                                        visitFieldInsn(PUTFIELD, owner, "m_mapTopLevelThreadedComments", "Ljava/util/Map;");
                                    }
                                };
                            }
                            if (owner.endsWith("/Spreadsheet/CThreadedComment") && name.equals("toXML")) {
                                return new MethodVisitor(Opcodes.ASM7, original) {
                                    @Override public void visitLdcInsn(Object value) {
                                        // A newline within xml:space="preserve" adds a character on each save.
                                        if ("\n".equals(value)) { hooks[0]++; value = ""; }
                                        super.visitLdcInsn(value);
                                    }
                                };
                            }
                            if (owner.endsWith("/Binary_DocumentTableReader") && name.equals("ReadHyperlink")) return new MethodVisitor(Opcodes.ASM7, original) {
                                @Override public void visitMethodInsn(int opcode, String target, String method, String desc, boolean itf) {
                                    if (target.equals("java/lang/StringBuilder") && method.equals("append") && desc.equals("(Ljava/lang/Object;)Ljava/lang/StringBuilder;")) {
                                        hooks[0]++;
                                        super.visitFieldInsn(Opcodes.GETFIELD, "com/DocSystem/websocket/office/b/a/h", "a", "I");
                                        super.visitMethodInsn(opcode, target, method, "(I)Ljava/lang/StringBuilder;", itf);
                                    } else super.visitMethodInsn(opcode, target, method, desc, itf);
                                }
                            };
                            if (owner.equals("com/DocSystem/websocket/office/t/a/c")
                                    && Arrays.asList("GetName", "GetNameA", "GetNameChar").contains(name)
                                    && descriptor.equals("()Ljava/lang/String;")) {
                                hooks[0]++;
                                return new AdviceAdapter(Opcodes.ASM7, original, access, name, descriptor) {
                                    @Override protected void onMethodExit(int opcode) {
                                        if (opcode == ARETURN) {
                                            loadThis(); swap();
                                            visitMethodInsn(INVOKESTATIC, "com/DocSystem/agent/office/OfficeXmlNameSupport",
                                                    "qualifiedName", "(L"+owner+";Ljava/lang/String;)Ljava/lang/String;", false);
                                        }
                                    }
                                };
                            }
                            if (owner.endsWith("/FmtScheme") && name.equals("toXmlWriter")) return new MethodVisitor(Opcodes.ASM7, original) {
                                @Override public void visitMethodInsn(int opcode, String target, String method, String desc, boolean itf) {
                                    if (target.equals(base + "NSBinPptxRW/CXmlWriter") && method.equals("WriteString") && desc.equals("(Ljava/lang/String;)V")) {
                                        hooks[0]++; super.visitVarInsn(Opcodes.ALOAD, 0);
                                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "com/DocSystem/agent/office/ThemeExportSupport", "writeEffects",
                                                "(L" + target + ";Ljava/lang/String;L" + owner + ";)V", false);
                                    } else super.visitMethodInsn(opcode, target, method, desc, itf);
                                }
                            };
                            if (owner.endsWith("/Binary_NumberingTableReader")) return new MethodVisitor(Opcodes.ASM7, original) {
                                @Override public void visitMethodInsn(int opcode, String target, String method, String desc, boolean itf) {
                                    if (target.equals(base + "SimpleTypes/CLevelSuffix") && method.equals("SetValueFromByte") && desc.equals("(B)V")) {
                                        // Binary suffix values: tab=1, space=2, nothing=3; OOXML enum: tab=2, space=1, nothing=0.
                                        hooks[0]++; super.visitInsn(Opcodes.ICONST_3); super.visitInsn(Opcodes.SWAP);
                                        super.visitInsn(Opcodes.ISUB); super.visitInsn(Opcodes.I2B);
                                    }
                                    super.visitMethodInsn(opcode, target, method, desc, itf);
                                }
                            };
                            boolean prepare = owner.endsWith("/CXlsx") && name.equals("PrepareWorkbook");
                            boolean write = owner.endsWith("/BinaryStyleTableWriter") && name.equals("WriteFont");
                            boolean read = owner.endsWith("/BinaryStyleTableReader") && name.equals("ReadFont");
                            boolean writeAlignment = owner.endsWith("/BinaryStyleTableWriter") && name.equals("WriteAligment");
                            boolean readAlignment = owner.endsWith("/BinaryStyleTableReader") && name.equals("ReadAligment");
                            boolean writeBorder = owner.endsWith("/BinaryStyleTableWriter") && name.equals("WriteBorderProp");
                            boolean readBorder = owner.endsWith("/BinaryStyleTableReader") && name.equals("ReadBorderProp");
                            if (!prepare && !write && !read && !writeAlignment && !readAlignment && !writeBorder && !readBorder) return original;
                            hooks[0]++;
                            return new AdviceAdapter(Opcodes.ASM7, original, access, name, descriptor) {
                                @Override protected void onMethodEnter() {
                                    if (writeBorder) return;
                                    loadThis();
                                    if (prepare) visitMethodInsn(INVOKESTATIC, helper, "prepareInlineStrings", "(L" + owner + ";)V", false);
                                    else if (write || writeAlignment) {
                                        loadArg(0); visitMethodInsn(INVOKESTATIC, helper, write ? "writeFontFamily" : "writeAlignment", "(L" + owner + ";L" + base + "OOX/Spreadsheet/" + (write ? "CFont" : "CAligment") + ";)V", false);
                                    } else {
                                        loadArg(0); loadArg(2);
                                        visitMethodInsn(INVOKESTATIC, helper, read ? "readFontFamily" : readAlignment ? "readAlignment" : "readBorderColorSource", "(L" + owner + ";BLjava/lang/Object;)Z", false);
                                        Label normal = new Label(); visitJumpInsn(IFEQ, normal); push(0); returnValue();
                                        visitLabel(normal); visitFrame(F_NEW, 4, new Object[]{owner, INTEGER, INTEGER, "java/lang/Object"}, 0, null);
                                    }
                                }
                                @Override protected void onMethodExit(int opcode) {
                                    if (writeBorder && opcode == RETURN) {
                                        loadThis(); loadArg(0);
                                        visitMethodInsn(INVOKESTATIC, helper, "writeBorderColorSource",
                                                "(L" + owner + ";L" + base + "OOX/Spreadsheet/CBorderProp;)V", false);
                                    }
                                }
                            };
                        }
                    }, ClassReader.EXPAND_FRAMES);
                    data = writer.toByteArray();
                }
                ZipEntry result = new ZipEntry(entry.getName()); result.setTime(0); output.putNextEntry(result); output.write(data); output.closeEntry();
            }
        }
        if (hooks[0] != 31) throw new IllegalStateException("Expected 31 hooks, found " + hooks[0]);
    }

    private static void hoistContainerDepth(MethodNode method, String reader, String container) {
        for (AbstractInsnNode node : method.instructions.toArray()) {
            if (!(node instanceof LdcInsnNode) || !container.equals(((LdcInsnNode) node).cst)) continue;
            // The pinned javac layout jumps from the nonempty branch into the loop condition.
            AbstractInsnNode entry = node;
            while (entry != null && entry.getOpcode() != Opcodes.GOTO) entry = entry.getNext();
            if (entry == null) break;
            AbstractInsnNode condition = ((JumpInsnNode) entry).label;
            while (condition.getOpcode() < 0) condition = condition.getNext();
            AbstractInsnNode receiver = condition.getNext();
            AbstractInsnNode depth = receiver.getNext();
            if (!loadsReader(condition) || !loadsReader(receiver) || !callsReader(depth, reader, "GetDepth", "()I")
                    || !callsReader(depth.getNext(), reader, "ReadNextSiblingNode", "(I)Z")) break;
            int depthLocal = method.maxLocals++;
            // Keep the container depth even after parsing a child moves the XML cursor.
            InsnList capture = new InsnList();
            capture.add(new VarInsnNode(Opcodes.ALOAD, 1));
            capture.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, reader, "GetDepth", "()I", false));
            capture.add(new VarInsnNode(Opcodes.ISTORE, depthLocal));
            method.instructions.insertBefore(entry, capture);
            method.instructions.remove(receiver);
            method.instructions.set(depth, new VarInsnNode(Opcodes.ILOAD, depthLocal));
            return;
        }
        throw new IllegalStateException("Missing extension container loop: " + container);
    }

    private static boolean loadsReader(AbstractInsnNode node) {
        return node.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) node).var == 1;
    }

    private static boolean callsReader(AbstractInsnNode node, String reader, String name, String descriptor) {
        if (node.getOpcode() != Opcodes.INVOKEVIRTUAL) return false;
        MethodInsnNode call = (MethodInsnNode) node;
        return call.owner.equals(reader) && call.name.equals(name) && call.desc.equals(descriptor);
    }
}
