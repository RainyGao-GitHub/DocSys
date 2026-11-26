package com.DocSystem.agent.run;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Okio;

/** Cancellation and resource ownership for one worker run. */
public final class RunCancellation {
    private static final ThreadLocal<RunCancellation> CURRENT = new ThreadLocal<>();

    private final Set<Call> calls = new HashSet<>();
    private final Set<Call> modelCalls = new HashSet<>();
    private final Set<Process> processes = new HashSet<>();
    private final Set<Object> unconfirmedWrites = new HashSet<>();
    private volatile boolean cancelled;
    private boolean steer;
    private boolean modelActive;

    public static final class SteeredException extends CancellationException {
        public SteeredException() { super("Run steered"); }
    }

    public synchronized void requestSteer() {
        steer = true;
        for (Call call : modelCalls) call.cancel();
    }

    public synchronized boolean hasSteer() { return steer; }

    public synchronized void acknowledgeSteer() { steer = false; }

    public synchronized void beginModel() { modelActive = true; }

    public synchronized void endModel() { modelActive = false; }

    public synchronized void checkSteer() {
        if (cancelled) throw new CancellationException("Run cancelled");
        if (steer) throw new SteeredException();
    }

    public static RunCancellation current() {
        return CURRENT.get();
    }

    public static void checkCurrent() {
        RunCancellation current = current();
        if (current != null) current.check();
    }

    /** Bind on the worker thread; always unbind in its finally block. */
    public void bind() {
        CURRENT.set(this);
    }

    /** Release unfinished resources without marking a completed run as cancelled. */
    public void unbind() {
        if (CURRENT.get() == this) CURRENT.remove();
        release();
    }

    /**
     * Stop local I/O and registered processes. Requests already sent may have
     * taken effect on the server; cancellation does not imply rollback.
     */
    public void cancel() {
        cancelled = true;
        release();
    }

    public synchronized void check() {
        if (cancelled) throw new CancellationException("Run cancelled");
        if (modelActive && steer) throw new SteeredException();
    }

    public boolean isCancelled() {
        return cancelled;
    }

    /**
     * A business write entered network transmission without a fully read HTTP
     * response. This survives cancel/unbind. False does not imply no write or
     * rollback; a received response still needs its business result checked.
     * Query after the worker stops for its final state; this aggregates the run.
     */
    public synchronized boolean hasUnconfirmedWrite() {
        return !unconfirmedWrites.isEmpty();
    }

    private void register(Call call) {
        synchronized (this) {
            if (!cancelled && !(modelActive && steer)) {
                calls.add(call);
                if (modelActive) modelCalls.add(call);
                return;
            }
        }
        call.cancel();
        check();
    }

    private synchronized void unregister(Call call) {
        calls.remove(call);
        modelCalls.remove(call);
    }

    public void register(Process process) {
        synchronized (this) {
            if (!cancelled) {
                processes.add(process);
                return;
            }
        }
        process.destroyForcibly();
        check();
    }

    public synchronized void unregister(Process process) {
        processes.remove(process);
    }

    private void release() {
        Call[] activeCalls;
        Process[] activeProcesses;
        synchronized (this) {
            activeCalls = calls.toArray(new Call[0]);
            activeProcesses = processes.toArray(new Process[0]);
            calls.clear();
            modelCalls.clear();
            processes.clear();
        }
        for (Call call : activeCalls) call.cancel();
        for (Process process : activeProcesses) process.destroyForcibly();
    }

    /** Keep the call registered through body reads, until close or unbind. */
    public static Response execute(OkHttpClient client, Request request) throws IOException {
        return execute(client, request, false);
    }

    /** Explicit business-write entry point; POST alone does not identify a write. */
    public static Response executeWrite(OkHttpClient client, Request request) throws IOException {
        return execute(client, request, true);
    }

    private static Response execute(OkHttpClient client, Request request, boolean write) throws IOException {
        RunCancellation current = current();
        if (current == null) return client.newCall(request).execute();

        current.check();
        Object writeAttempt = write ? new Object() : null;
        if (write) {
            client = client.newBuilder().addNetworkInterceptor(chain -> {
                synchronized (current) {
                    current.check();
                    // Transmission is about to start; server receipt cannot be inferred.
                    current.unconfirmedWrites.add(writeAttempt);
                }
                return chain.proceed(chain.request());
            }).build();
        }
        Call call = client.newCall(request);
        current.register(call);
        Response response = null;
        try {
            current.check();
            response = call.execute();
            current.check();
            ResponseBody body = response.body();
            if (write && (body == null || body.contentLength() == 0)) {
                synchronized (current) { current.unconfirmedWrites.remove(writeAttempt); }
            }
            if (body == null) {
                current.unregister(call);
                return response;
            }
            BufferedSource source = Okio.buffer(new ForwardingSource(body.source()) {
                private long received;

                @Override
                public long read(Buffer sink, long byteCount) throws IOException {
                    current.check();
                    try {
                        long count = super.read(sink, byteCount);
                        current.check();
                        if (count > 0) received += count;
                        if (write && (count == -1 || received == body.contentLength())) {
                            synchronized (current) { current.unconfirmedWrites.remove(writeAttempt); }
                        }
                        return count;
                    } catch (IOException | RuntimeException e) {
                        current.check();
                        throw e;
                    }
                }

                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        current.unregister(call);
                    }
                }
            });
            return response.newBuilder()
                    .body(ResponseBody.create(body.contentType(), body.contentLength(), source)).build();
        } catch (IOException | RuntimeException e) {
            call.cancel();
            try {
                if (response != null) response.close();
            } finally {
                current.unregister(call);
            }
            current.check();
            throw e;
        }
    }
}
