package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.common.g.a;

/** Complete the pinned binary exporter's missing minimum-height branch. */
public final class WordTableExportSupport {
    private WordTableExportSupport() { }

    public static byte writeMinimumHeightRule(byte rule, a writer) {
        if (rule == 0) writer.b(" w:hRule=\"atLeast\"");
        return rule;
    }
}
