package com.DocSystem.agent.office;

import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Agent capabilities by repository extension. See SPEC appendix B for the saved-file probes. */
public enum OfficeFormat {
    DOCX(true, true), XLSX(true, true), PPTX(true, true),
    DOC(true, false), XLS(true, false), PPT(true, false),
    UNSUPPORTED(false, false);

    public static final String READ_ONLY_CODE = "OFFICE_FORMAT_READ_ONLY";
    public static final String READ_ONLY_MESSAGE = "此旧版 Office 格式无法按原格式保存，Agent 只读";

    /** Readable formats also accept editor selections; writable ones accept live edits. */
    public final boolean readable;
    public final boolean writable;

    OfficeFormat(boolean readable, boolean writable) {
        this.readable = readable;
        this.writable = writable;
    }

    public String extension() { return name().toLowerCase(Locale.ROOT); }

    public static OfficeFormat ofFile(String filename) {
        int dot = filename == null ? -1 : filename.lastIndexOf('.');
        if (dot <= 0) return UNSUPPORTED;
        String extension = filename.substring(dot + 1);
        for (OfficeFormat format : values()) {
            if (format.readable && format.name().equalsIgnoreCase(extension)) return format;
        }
        return UNSUPPORTED;
    }

    /** Only writable formats have live edit operation schemas. */
    public static Pattern writableMentionPattern() {
        return Pattern.compile(Stream.of(values()).filter(format -> format.writable)
                .map(OfficeFormat::extension).collect(Collectors.joining("|", "(?i)[.](", ")(?![a-z0-9])")));
    }
}
