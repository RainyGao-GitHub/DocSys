package com.DocSystem.agent.browser.worker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.microsoft.playwright.Frame;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.TimeoutError;
import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Line-delimited JSON loop shared by the Java browser workers. The protocol matches the
 * previous Node workers: one request per stdin line, one reply per stdout line, EOF closes.
 */
abstract class WorkerLoop {
    static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private final PrintStream protocol;
    private final int maxLineBytes;
    volatile boolean closing;

    WorkerLoop(int maxLineBytes) throws IOException {
        this.maxLineBytes = maxLineBytes;
        protocol = new PrintStream(new FileOutputStream(FileDescriptor.out), false, "UTF-8");
        // Library output must never corrupt the reply channel; the service drains stderr silently.
        System.setOut(System.err);
    }

    abstract JsonObject execute(JsonObject message) throws Exception;

    abstract List<String> knownCodes();

    abstract String fallbackCode();

    /** Releases the browser; the caller exits the JVM afterwards. */
    abstract void release();

    /** Hook for replies that carry more than a code, such as editor guidance. */
    void decorateFailure(JsonObject reply, String code, String guidance) {
    }

    final void run() throws IOException {
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = input.readLine()) != null) {
            if (closing) continue;
            JsonObject message = null;
            try {
                if (line.getBytes(StandardCharsets.UTF_8).length > maxLineBytes) throw new WorkerError("INVALID_ARGUMENTS");
                JsonElement parsed;
                try {
                    parsed = JsonParser.parseString(line);
                } catch (RuntimeException e) {
                    throw new WorkerError("INVALID_ARGUMENTS");
                }
                if (!parsed.isJsonObject()) throw new WorkerError("INVALID_ARGUMENTS");
                message = parsed.getAsJsonObject();
                JsonObject data = execute(message);
                JsonObject reply = new JsonObject();
                reply.add("id", message.get("id"));
                reply.addProperty("success", true);
                if (data != null) reply.add("data", data);
                write(reply);
                if (message.has("action") && "close".equals(stringOrNull(message.get("action")))) {
                    close();
                }
            } catch (Throwable error) {
                String[] reported = reported(error);
                String code = knownCodes().contains(reported[0]) ? reported[0]
                        : error instanceof TimeoutError ? "ACTION_TIMEOUT" : fallbackCode();
                // Never echo URLs, form values, page text or raw Playwright errors.
                JsonObject reply = new JsonObject();
                JsonElement id = message == null ? null : message.get("id");
                reply.add("id", id instanceof JsonPrimitive && ((JsonPrimitive) id).isNumber() ? id : new JsonPrimitive(0));
                reply.addProperty("success", false);
                reply.addProperty("code", code);
                decorateFailure(reply, code, reported[1]);
                write(reply);
            }
        }
        close();
    }

    private void write(JsonObject reply) {
        if (closing) return;
        protocol.print(GSON.toJson(reply));
        protocol.print('\n');
        protocol.flush();
    }

    final void close() {
        if (closing) {
            Runtime.getRuntime().halt(0);
        }
        closing = true;
        Thread deadline = new Thread(() -> {
            try {
                Thread.sleep(closeDeadlineMillis());
            } catch (InterruptedException ignored) {
                return;
            }
            Runtime.getRuntime().halt(1);
        }, "docsys-worker-close-deadline");
        deadline.setDaemon(true);
        deadline.start();
        try {
            release();
        } catch (Throwable ignored) {
            // Exiting closes the driver pipe, which also tears down Chromium.
        }
        Runtime.getRuntime().halt(0);
    }

    long closeDeadlineMillis() {
        return 4000;
    }

    /** Code and optional guidance line, read from the last "Error: " in a page-side failure. */
    static String[] reported(Throwable error) {
        if (error instanceof WorkerError) return new String[]{error.getMessage(), null};
        String message = error.getMessage() == null ? "" : error.getMessage();
        if (!(error instanceof PlaywrightException)) return new String[]{message, null};
        int index = message.lastIndexOf("Error: ");
        String tail = index < 0 ? message : message.substring(index + "Error: ".length());
        String[] lines = tail.split("\n", 3);
        String code = lines[0].trim();
        int end = 0;
        while (end < code.length() && (Character.isUpperCase(code.charAt(end)) || code.charAt(end) == '_')) end++;
        return new String[]{code.substring(0, end), lines.length > 1 ? lines[1] : null};
    }

    static String stringOrNull(JsonElement value) {
        return value instanceof JsonPrimitive && ((JsonPrimitive) value).isString() ? value.getAsString() : null;
    }

    static boolean isSafeInteger(JsonElement value) {
        if (!(value instanceof JsonPrimitive) || !((JsonPrimitive) value).isNumber()) return false;
        double number = value.getAsDouble();
        return number == Math.rint(number) && Math.abs(number) <= 9007199254740991d;
    }

    /**
     * Evaluates {@code function} with a JSON argument and returns its JSON result. Values cross the
     * boundary as JSON text so integers, nulls and nested objects keep their JavaScript form.
     */
    static JsonElement evaluate(Frame frame, String function, JsonElement argument) {
        Object result = frame.evaluate("async (argument) => { const value = await (" + function
                + ")(argument === null ? undefined : JSON.parse(argument)); "
                + "return value === undefined ? null : JSON.stringify(value); }",
                argument == null ? null : GSON.toJson(argument));
        return result == null ? null : JsonParser.parseString((String) result);
    }

    static final class WorkerError extends Exception {
        WorkerError(String code) {
            super(code, null, false, false);
        }
    }
}
