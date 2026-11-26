import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import com.oracle.truffle.api.impl.asm.*;
import com.oracle.truffle.api.impl.asm.commons.*;

public class RestoreSymbols {
    public static void main(String[] args) throws Exception {
        Remapper symbols = new Remapper() {
            @Override public String map(String name) {
                if (name.equals("com/DocSystem/websocket/office/common/g"))
                    return "com/DocSystem/websocket/office/common/CommonBase";
                if (name.equals("com/DocSystem/websocket/office/q/x"))
                    return "com/DocSystem/websocket/office/fontengine/CX2TFontsMaterializer";
                // Dependencies of the source-built run-property reader/writer.
                if (name.equals("com/DocSystem/websocket/office/common/a/a"))
                    return "com/DocSystem/websocket/office/common/NSCommon/nullable";
                if (name.equals("com/DocSystem/websocket/office/common/a/b"))
                    return "com/DocSystem/websocket/office/common/NSCommon/nullable_base";
                return name;
            }
            @Override public String mapMethodName(String owner, String name, String descriptor) {
                if (owner.equals("com/DocSystem/websocket/office/q/x") && name.equals("a")
                        && descriptor.equals("(Ljava/lang/String;)Ljava/lang/String;")) return "ensure";
                return name;
            }
        };
        int count = 0;
        try (ZipFile input = new ZipFile(args[0]);
             ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(Paths.get(args[1])))) {
            Enumeration<? extends ZipEntry> entries = input.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                byte[] data;
                try (InputStream stream = input.getInputStream(entry);
                     ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[16384];
                    int n;
                    while ((n = stream.read(buffer)) != -1) bytes.write(buffer, 0, n);
                    data = bytes.toByteArray();
                }
                String name = entry.getName();
                if (name.endsWith(".class")) {
                    ClassReader reader = new ClassReader(data);
                    ClassWriter writer = new ClassWriter(0);
                    reader.accept(new ClassRemapper(writer, symbols), 0);
                    data = writer.toByteArray();
                    name = symbols.map(reader.getClassName()) + ".class";
                    count++;
                }
                ZipEntry result = new ZipEntry(name);
                result.setTime(0);
                output.putNextEntry(result);
                output.write(data);
                output.closeEntry();
            }
        }
        System.out.println("Processed classes: " + count);
    }
}
