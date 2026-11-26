import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import com.oracle.truffle.api.impl.asm.*;
import com.oracle.truffle.api.impl.asm.tree.*;

/** Preserve Word content while converting between OOXML and the editor binary format. */
public class PatchWordCommentImport {
    private static final String OOX = "com/DocSystem/websocket/office/OOXML/OOX/";
    private static final String COMMENT = OOX + "CComment";
    private static final String FACTORY = OOX + "OOXStatic";
    private static final String SETTINGS = OOX + "CSettings";
    private static final String REVISION = "com/DocSystem/websocket/office/OOXML/BinDocxRW/TrackRevision";
    private static final String RUN_READER = "com/DocSystem/websocket/office/OOXML/BinDocxRW/Binary_rPrReader";
    private static final String RUN_WRITER = "com/DocSystem/websocket/office/OOXML/BinDocxRW/Binary_rPrWriter";
    private static final String VERTICAL_ALIGN = "com/DocSystem/websocket/office/OOXML/SimpleTypes/CVerticalAlignRun";
    private static final String SERIALIZER = "com/DocSystem/websocket/office/OOXML/BinDocxRW/CDocxSerializer";
    private static final String SHAPE = "com/DocSystem/websocket/office/OOXML/PPTX/Logic/Shape";
    private static final String DRAWING = "com/DocSystem/websocket/office/OOXML/NSBinPptxRW/CDrawingConverter";
    private static final String TREE = "com/DocSystem/websocket/office/OOXML/PPTX/Logic/SpTreeElem";
    private static final String SMART_PTR = "com/DocSystem/websocket/office/common/a/k";
    private static final String XML_CONTENT = "(Lcom/DocSystem/websocket/office/OOXML/NSBinPptxRW/CBinaryFileReader;JLjava/lang/String;)Z";
    private static final String TEXT_BOX_CONTENT = "(Lcom/DocSystem/websocket/office/OOXML/NSBinPptxRW/CBinaryFileReader;J)Ljava/lang/String;";

    private static void addVerticalAlignConversion(ClassVisitor visitor) {
        MethodVisitor method = visitor.visitMethod(Opcodes.ACC_STATIC, "docsysConvertVerticalAlign", "(I)I", null, null);
        Label unchanged = new Label();
        method.visitCode();
        // OOXML's converter enum uses 1=subscript and 2=superscript. The editor binary uses the reverse.
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitInsn(Opcodes.ICONST_1);
        method.visitJumpInsn(Opcodes.IF_ICMPLT, unchanged);
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitInsn(Opcodes.ICONST_2);
        method.visitJumpInsn(Opcodes.IF_ICMPGT, unchanged);
        method.visitInsn(Opcodes.ICONST_3);
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitInsn(Opcodes.ISUB);
        method.visitInsn(Opcodes.IRETURN);
        method.visitLabel(unchanged);
        method.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(2, 1);
        method.visitEnd();
    }

    public static void main(String[] args) throws Exception {
        int[] replaced = new int[15];
        try (ZipFile input = new ZipFile(args[0]); ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(Paths.get(args[1])))) {
            Enumeration<? extends ZipEntry> entries = input.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                ZipEntry result = new ZipEntry(entry.getName());
                result.setTime(0);
                output.putNextEntry(result);
                try (InputStream stream = input.getInputStream(entry)) {
                    boolean comment = (COMMENT + ".class").equals(entry.getName());
                    boolean factory = (FACTORY + ".class").equals(entry.getName());
                    boolean revision = (REVISION + ".class").equals(entry.getName());
                    boolean settings = (SETTINGS + ".class").equals(entry.getName());
                    boolean readRun = (RUN_READER + ".class").equals(entry.getName());
                    boolean writeRun = (RUN_WRITER + ".class").equals(entry.getName());
                    boolean serializer = (SERIALIZER + ".class").equals(entry.getName());
                    boolean shape = (SHAPE + ".class").equals(entry.getName());
                    boolean drawing = (DRAWING + ".class").equals(entry.getName());
                    String dateType = entry.getName().endsWith("/ComplexTypes/Word/CCalendarType.class") ? "CCalendarType"
                            : entry.getName().endsWith("/ComplexTypes/Word/CSdtDateMappingType.class") ? "CSdtDateMappingType" : null;
                    boolean sdtReader = entry.getName().endsWith("/BinDocxRW/Binary_DocumentTableReader.class");
                    boolean sdtProperties = entry.getName().equals(OOX + "Logic/CSdtPr.class");
                    boolean checkboxSymbol = entry.getName().equals(OOX + "Logic/CSdtCheckBoxSymbol.class");
                    boolean language = entry.getName().endsWith("/ComplexTypes/Word/CLang.class");
                    if (checkboxSymbol || language || sdtReader || sdtProperties || dateType != null || comment || factory || revision || settings || readRun || writeRun || serializer || shape || drawing) {
                        ClassReader reader = new ClassReader(stream);
                        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                        reader.accept(new ClassVisitor(Opcodes.ASM7, writer) {
                            @Override public void visitEnd() {
                                if (readRun) addVerticalAlignConversion(this);
                                super.visitEnd();
                            }
                            @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                                // The C++ output reference became an immutable Java String passed by value.
                                if (checkboxSymbol && name.equals("ToString") || language && name.equals("ToString")) {
                                    return new MethodVisitor(Opcodes.ASM7, super.visitMethod(access, name, desc, signature, exceptions)) {
                                        @Override public void visitLdcInsn(Object constant) {
                                            if (checkboxSymbol && "w14:font=\"".equals(constant)) {
                                                constant = " w14:font=\"";
                                                replaced[13]++;
                                            }
                                            super.visitLdcInsn(constant);
                                        }
                                        @Override public void visitMethodInsn(int opcode, String owner, String methodName, String descriptor, boolean itf) {
                                            if (language && owner.equals("java/lang/StringBuilder") && methodName.equals("append")
                                                    && descriptor.equals("(Ljava/lang/Object;)Ljava/lang/StringBuilder;")) {
                                                super.visitFieldInsn(Opcodes.GETFIELD, "com/DocSystem/websocket/office/common/NSCommon/nullable_string", "m_pPointer", "Ljava/lang/Object;");
                                                replaced[14]++;
                                            }
                                            super.visitMethodInsn(opcode, owner, methodName, descriptor, itf);
                                        }
                                    };
                                }
                                if (sdtReader && name.equals("ReadSdtCheckBox")) {
                                    MethodVisitor destination = super.visitMethod(access, name, desc, signature, exceptions);
                                    return new MethodNode(Opcodes.ASM7, access, name, desc, signature, exceptions) {
                                        @Override public void visitEnd() {
                                            // Each font record was consumed twice, desynchronizing the next SDT record.
                                            int fonts = 0;
                                            for (AbstractInsnNode insn : instructions.toArray()) {
                                                if (!(insn instanceof FieldInsnNode) || !((FieldInsnNode) insn).name.equals("m_oFont")) continue;
                                                if (++fonts % 2 != 0) continue;
                                                AbstractInsnNode start = insn;
                                                for (int i = 0; i < 4; i++) start = start.getPrevious();
                                                for (AbstractInsnNode next; start.getOpcode() != Opcodes.GOTO; start = next) {
                                                    next = start.getNext(); instructions.remove(start);
                                                }
                                                replaced[11]++;
                                            }
                                            accept(destination);
                                        }
                                    };
                                }
                                if (sdtProperties && name.equals("CSdtPr_init")) {
                                    return new MethodVisitor(Opcodes.ASM7, super.visitMethod(access, name, desc, signature, exceptions)) {
                                        @Override public void visitInsn(int opcode) {
                                            // An omitted binary type is an unspecified SDT, not bibliography (enum zero).
                                            if (opcode == Opcodes.RETURN) {
                                                super.visitVarInsn(Opcodes.ALOAD, 0);
                                                super.visitInsn(Opcodes.ICONST_M1);
                                                super.visitFieldInsn(Opcodes.PUTFIELD, OOX + "Logic/CSdtPr", "m_eType", "I");
                                                replaced[12]++;
                                            }
                                            super.visitInsn(opcode);
                                        }
                                    };
                                }
                                if (dateType != null && name.equals(dateType + "_init")) {
                                    String pkg = "com/DocSystem/websocket/office/OOXML/";
                                    String valueType = pkg + "SimpleTypes/" + dateType;
                                    return new MethodVisitor(Opcodes.ASM7, super.visitMethod(access, name, desc, signature, exceptions)) {
                                        @Override public void visitInsn(int opcode) {
                                            // The binary date reader calls SetValue on these wrappers' value objects.
                                            if (opcode == Opcodes.RETURN) {
                                                super.visitVarInsn(Opcodes.ALOAD, 0);
                                                super.visitMethodInsn(Opcodes.INVOKESTATIC, valueType, "Init", "()L" + valueType + ";", false);
                                                super.visitFieldInsn(Opcodes.PUTFIELD, pkg + "ComplexTypes/Word/" + dateType, "m_oVal", "L" + valueType + ";");
                                                replaced[dateType.equals("CCalendarType") ? 9 : 10]++;
                                            }
                                            super.visitInsn(opcode);
                                        }
                                    };
                                }
                                if (serializer && name.equals("getXmlContent") && desc.equals(XML_CONTENT)) {
                                    MethodVisitor content = super.visitMethod(access, "docsysTextBoxContent", TEXT_BOX_CONTENT, null, exceptions);
                                    return new MethodVisitor(Opcodes.ASM7, content) {
                                        private boolean returned;
                                        @Override public void visitVarInsn(int opcode, int slot) {
                                            if (opcode == Opcodes.ASTORE && slot == 4) {
                                                super.visitInsn(Opcodes.ARETURN);
                                                replaced[6]++;
                                                returned = true;
                                            } else super.visitVarInsn(opcode, slot);
                                        }
                                        @Override public void visitInsn(int opcode) { if (!returned) super.visitInsn(opcode); }
                                        @Override public void visitLineNumber(int line, Label start) {
                                            if (!returned) super.visitLineNumber(line, start);
                                        }
                                        @Override public void visitLocalVariable(String local, String descriptor, String sig, Label start, Label end, int slot) {
                                            if (slot != 4) super.visitLocalVariable(local, descriptor, sig, start, end, slot);
                                        }
                                    };
                                }
                                MethodVisitor method = super.visitMethod(access, name, desc, signature, exceptions);
                                if (drawing && name.equals("SaveObject")) return new MethodVisitor(Opcodes.ASM7, method) {
                                    private boolean shapeType;
                                    @Override public void visitLdcInsn(Object value) {
                                        shapeType = Type.getObjectType(SHAPE).equals(value);
                                        super.visitLdcInsn(value);
                                    }
                                    @Override public void visitMethodInsn(int opcode, String owner, String called, String descriptor, boolean itf) {
                                        if (shapeType && owner.equals(TREE) && called.equals("is")) {
                                            // Java Shape lacks the C++ runtime tag. The actual class determines the graphicData wrapper.
                                            super.visitInsn(Opcodes.POP2);
                                            super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, TREE, "GetElem", "()L" + SMART_PTR + ";", false);
                                            super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SMART_PTR, "GetPointer", "()Ljava/lang/Object;", false);
                                            super.visitTypeInsn(Opcodes.INSTANCEOF, SHAPE);
                                            replaced[8]++;
                                        } else super.visitMethodInsn(opcode, owner, called, descriptor, itf);
                                        shapeType = false;
                                    }
                                };
                                if (shape && name.equals("fromPPTY")) return new MethodVisitor(Opcodes.ASM7, method) {
                                    private boolean returned;
                                    @Override public void visitMethodInsn(int opcode, String owner, String called, String descriptor, boolean itf) {
                                        if (owner.equals(SERIALIZER) && called.equals("getXmlContent") && descriptor.equals(XML_CONTENT)) {
                                            super.visitInsn(Opcodes.POP);
                                            super.visitMethodInsn(opcode, owner, "docsysTextBoxContent", TEXT_BOX_CONTENT, itf);
                                            returned = true;
                                            replaced[7]++;
                                        } else super.visitMethodInsn(opcode, owner, called, descriptor, itf);
                                    }
                                    @Override public void visitInsn(int opcode) {
                                        if (returned && opcode == Opcodes.POP) {
                                            super.visitVarInsn(Opcodes.ASTORE, 8);
                                            returned = false;
                                        } else super.visitInsn(opcode);
                                    }
                                };
                                if (readRun && name.equals("ReadContent") || writeRun && name.equals("Write_rPr"))
                                    return new MethodVisitor(Opcodes.ASM7, method) {
                                        private void convert() {
                                            super.visitMethodInsn(Opcodes.INVOKESTATIC, RUN_READER, "docsysConvertVerticalAlign", "(I)I", false);
                                        }

                                        @Override public void visitMethodInsn(int opcode, String owner, String methodName, String descriptor, boolean itf) {
                                            if (readRun && owner.equals(VERTICAL_ALIGN) && methodName.equals("SetValueFromByte") && descriptor.equals("(B)V")) {
                                                convert();
                                                super.visitInsn(Opcodes.I2B);
                                                replaced[4]++;
                                            }
                                            super.visitMethodInsn(opcode, owner, methodName, descriptor, itf);
                                            if (writeRun && owner.equals(VERTICAL_ALIGN) && methodName.equals("GetValue") && descriptor.equals("()I")) {
                                                convert();
                                                replaced[5]++;
                                            }
                                        }
                                    };
                                if (revision && name.equals("Write")) return new MethodVisitor(Opcodes.ASM7, method) {
                                    @Override public void visitMethodInsn(int opcode, String owner, String methodName, String descriptor, boolean itf) {
                                        if (opcode == Opcodes.INVOKEVIRTUAL && owner.equals("java/lang/String")
                                                && methodName.equals("isEmpty") && descriptor.equals("()Z")) {
                                            // An imported revision can omit the editor-specific user ID or date.
                                            super.visitLdcInsn("");
                                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/Objects", "toString",
                                                    "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", false);
                                            replaced[2]++;
                                        }
                                        super.visitMethodInsn(opcode, owner, methodName, descriptor, itf);
                                    }
                                };
                                if (factory && name.equals("CreateFile")) return new MethodVisitor(Opcodes.ASM7, method) {
                                    private boolean glossary;
                                    @Override public void visitFieldInsn(int opcode, String owner, String field, String descriptor) {
                                        if (opcode == Opcodes.GETSTATIC && owner.equals(OOX + "FileTypes") && field.equals("GlossaryDocument")) glossary = true;
                                        super.visitFieldInsn(opcode, owner, field, descriptor);
                                    }
                                    @Override public void visitMethodInsn(int opcode, String owner, String methodName, String descriptor, boolean itf) {
                                        String paths = "(L" + OOX + "Document;L" + OOX + "CPath;L" + OOX + "CPath;";
                                        if (glossary && opcode == Opcodes.INVOKESTATIC && owner.equals(OOX + "CDocument")
                                                && methodName.equals("Init") && descriptor.equals(paths + ")L" + OOX + "CDocument;")) {
                                            // The three-argument overload defaults to the main document and replaces it.
                                            super.visitFieldInsn(Opcodes.GETSTATIC, OOX + "FileTypes", "GlossaryDocument", "L" + OOX + "FileType;");
                                            descriptor = paths + "L" + OOX + "FileType;)L" + OOX + "CDocument;";
                                            replaced[1]++;
                                            glossary = false;
                                        }
                                        super.visitMethodInsn(opcode, owner, methodName, descriptor, itf);
                                    }
                                };
                                if (!(comment && name.equals("fromXML2") || settings && name.equals("fromXML"))
                                        || !desc.equals("(Lcom/DocSystem/websocket/office/t/a/c;)V")) return method;
                                return new MethodVisitor(Opcodes.ASM7, method) {
                                    @Override public void visitJumpInsn(int opcode, Label label) {
                                        if (comment && opcode == Opcodes.IF_ACMPNE || settings && opcode == Opcodes.IF_ACMPEQ) {
                                            // Both operands are strings: a literal on the left and GetName() on the right.
                                            super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
                                            opcode = comment ? Opcodes.IFEQ : Opcodes.IFNE;
                                            replaced[comment ? 0 : 3]++;
                                        }
                                        super.visitJumpInsn(opcode, label);
                                    }
                                };
                            }
                        }, 0);
                        output.write(writer.toByteArray());
                    } else {
                        byte[] buffer = new byte[16384];
                        for (int size; (size = stream.read(buffer)) != -1;) output.write(buffer, 0, size);
                    }
                }
                output.closeEntry();
            }
        }
        if (!java.util.Arrays.equals(replaced, new int[]{31, 1, 3, 2, 1, 1, 1, 1, 4, 1, 1, 2, 1, 1, 1}))
            throw new IllegalStateException("Unexpected Word converter hooks: " + java.util.Arrays.toString(replaced));
    }
}
