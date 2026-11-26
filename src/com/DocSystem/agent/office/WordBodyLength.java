package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/** Counts observed body paragraphs in the same units before and after a Word edit. */
public final class WordBodyLength {
    private WordBodyLength() { }

    public static JSONObject measure(JSONArray elements) {
        JSONObject length = new JSONObject(true);
        JSONArray paragraphs = new JSONArray();
        int lastContent = -1;
        int total = 0;
        for (int i = 0; i < elements.size(); i++) {
            JSONObject element = elements.getJSONObject(i);
            if (hasContent(element)) lastContent = i;
            if (!isBodyParagraph(element)) continue;
            int chars = count(element.getString("text"));
            if (chars == 0) continue;
            JSONObject paragraph = new JSONObject(true);
            paragraph.put("index", i);
            paragraph.put("chars", chars);
            paragraphs.add(paragraph);
            total += chars;
        }
        length.put("nonWhitespaceChars", total);
        length.put("paragraphs", paragraphs);
        if (lastContent >= 0) {
            length.put("lastContentIndex", lastContent);
            length.put("lastContentType", elements.getJSONObject(lastContent).getString("type"));
        }
        return length;
    }

    private static int count(String text) {
        return text == null ? 0 : (int) text.codePoints()
                .filter(cp -> !Character.isWhitespace(cp) && !Character.isSpaceChar(cp)).count();
    }

    private static boolean hasContent(JSONObject element) {
        return !"paragraph".equals(element.getString("type")) || !(element.get("text") instanceof String)
                || count(element.getString("text")) > 0 || element.getIntValue("images") > 0
                || element.getBooleanValue("unsupported") || element.getBooleanValue("pageBreakBefore")
                || element.get("list") != null;
    }

    private static boolean isBodyParagraph(JSONObject element) {
        if (!"paragraph".equals(element.getString("type")) || element.getIntValue("heading") > 0) return false;
        String style = element.getString("style");
        return !"Title".equalsIgnoreCase(style) && !"Subtitle".equalsIgnoreCase(style);
    }
}
