/*
 * Copyright 2026 qiyinxi
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more
 * details. You should have received a copy of it along with this program; if
 * not, see <https://www.gnu.org/licenses/>.
 */

package org.modavd.ime;

import android.os.Handler;
import android.util.Log;

import java.io.Closeable;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Race the classic pipe against an authenticated local peer. Only the first V reply wins.
 * Keep accepting while connected so additional peers are closed rather than queued for later.
 */
final class HostLink {
    interface Listener {
        /** Called on the main thread. */
        void onHostCommand(HostProtocol.Command command);
    }

    private static final String TAG = HostImeService.TAG;
    private static final long FIRST_RETRY_MS = 1000;
    private static final long MAX_RETRY_MS = 30000;
    /** After this many failures in a row (the backoff has reached its 30 s cap), the same error is logged only once per QUIET_EVERY failures, so an old emulator does not flood the log. */
    private static final int QUIET_AFTER = 6;
    private static final int QUIET_EVERY = 20;

    /** The current state to tell the host. Replaced only on the main thread; the write thread reads all of it when it reconnects. */
    private static final class State {
        final boolean active;
        final int inputType;
        final int imeOptions;
        /** The latest R (left, top, right, bottom), or null if there is none. */
        final int[] cursor;

        State(boolean active, int inputType, int imeOptions, int[] cursor) {
            this.active = active;
            this.inputType = inputType;
            this.imeOptions = imeOptions;
            this.cursor = cursor;
        }
    }

    private final Listener listener;
    private final Handler main;
    private final ScheduledExecutorService writer =
            Executors.newSingleThreadScheduledExecutor(r -> daemon("ModAVDIme-write", r));
    private final Thread reader = daemon("ModAVDIme-pipe", this::pipeLoop);
    private final Thread acceptor = daemon("ModAVDIme-accept", this::listen);
    private final Object lock = new Object();
    private volatile boolean stopped;
    private LocalSocketTransport.Server server;
    // At most one candidate of each kind. All transitions are under lock.
    private Transport pipe;
    private Transport socket;
    private volatile Transport active;
    // The classic pipe starts receiving F/R immediately after sending V, as before.
    private volatile Transport outgoing;
    private volatile State state = new State(false, 0, 0, null);

    HostLink(Listener listener, Handler main) {
        this.listener = listener;
        this.main = main;
    }

    private static Thread daemon(String name, Runnable run) {
        Thread thread = new Thread(run, name);
        thread.setDaemon(true);
        return thread;
    }

    void start() {
        reader.start();
        acceptor.start();
    }

    void stop() {
        Transport lastPipe;
        Transport lastSocket;
        LocalSocketTransport.Server lastServer;
        synchronized (lock) {
            if (stopped) return;
            stopped = true;
            lastPipe = pipe;
            lastSocket = socket;
            lastServer = server;
            active = null;
            lock.notifyAll();
        }
        closeQuietly(lastServer);
        closeQuietly(lastSocket);
        if (lastPipe != null && outgoing == lastPipe) {
            submit(() -> {
                write(lastPipe, HostProtocol.focus(false, 0, 0));
                closeQuietly(lastPipe);
            });
        } else {
            closeQuietly(lastPipe);
        }
        writer.shutdown();
        reader.interrupt();
        acceptor.interrupt();
    }

    /** Main thread: onStartInput / onFinishInput. When the edit field changes, the old cursor position is dropped. */
    void setFocus(boolean active, int inputType, int imeOptions) {
        state = new State(active, inputType, imeOptions, null);
        send(HostProtocol.focus(active, inputType, imeOptions));
    }

    /** Main thread: the cursor position; it is not sent again if it is the same as last time. */
    void setCursor(int left, int top, int right, int bottom) {
        State s = state;
        int[] rect = {left, top, right, bottom};
        if (Arrays.equals(rect, s.cursor)) return;
        state = new State(s.active, s.inputType, s.imeOptions, rect);
        send(HostProtocol.cursor(left, top, right, bottom));
    }

    // Called via the system's service dump while a host verifies the pending
    // connection. Never return text, cursor state or editor information.
    String socketIdentity() {
        synchronized (lock) {
            if (stopped || server == null || !(socket instanceof LocalSocketTransport)) return null;
            long listener = server.listenerInode();
            long peer = ((LocalSocketTransport) socket).socketInode();
            if (listener <= 0 || peer <= 0 || peer == listener) return null;
            return listener + " " + peer;
        }
    }

    private void listen() {
        long retryMs = FIRST_RETRY_MS;
        while (!stopped) {
            try (LocalSocketTransport.Server bound = new LocalSocketTransport.Server()) {
                synchronized (lock) {
                    if (stopped) return;
                    server = bound;
                }
                while (!stopped) {
                    Transport peer = bound.accept(TAG);
                    if (peer == null) continue;
                    synchronized (lock) {
                        if (!stopped && active == null && socket == null) {
                            socket = peer;
                            daemon("ModAVDIme-socket", () -> readSocket(peer)).start();
                            continue;
                        }
                    }
                    closeQuietly(peer);
                }
            } catch (IOException | RuntimeException e) {
                if (stopped) return;
                Log.i(TAG, "local listener unavailable: " + e);
                retryMs = backoff(retryMs);
            }
        }
    }

    private void readSocket(Transport peer) {
        try {
            // Bound even a partial handshake, without timing out an idle text field.
            writer.schedule(() -> {
                synchronized (lock) {
                    if (socket != peer || active == peer) return;
                    socket = null;
                }
                closeQuietly(peer);
            }, 5, TimeUnit.SECONDS);
            peer.greet();
            readFrames(peer);
        } catch (IOException | RuntimeException e) {
            if (!stopped && debug()) Log.d(TAG, "socket disconnected: " + e);
        } finally {
            disconnect(peer);
        }
    }

    private void pipeLoop() {
        long retryMs = FIRST_RETRY_MS;
        int failures = 0;
        String lastError = null;
        while (!stopped) {
            Transport p = null;
            String error;
            boolean greeted;
            try {
                synchronized (lock) {
                    while (!stopped && active != null) lock.wait();
                    if (stopped) return;
                }
                p = PipeTransport.open();
                synchronized (lock) {
                    if (stopped || active != null) continue;
                    pipe = p;
                }
                p.greet();
                synchronized (lock) {
                    if (stopped || pipe != p) continue;
                    startWriting(p);
                }
                readFrames(p);
                continue;
            } catch (InterruptedException e) {
                return;
            } catch (IOException | RuntimeException e) {
                error = e.toString();
            } finally {
                greeted = p != null && disconnect(p);
            }
            if (stopped) break;
            if (greeted) {
                retryMs = FIRST_RETRY_MS;
                failures = 0;
                lastError = null;
            }
            failures++;
            if (failures <= QUIET_AFTER || failures % QUIET_EVERY == 0 || !error.equals(lastError) || debug()) {
                Log.i(TAG, (greeted ? "disconnected: " : "host pipe unavailable: ") + error
                        + "; retry in " + retryMs / 1000 + " s"
                        + (failures > QUIET_AFTER ? " (failure " + failures + ")" : ""));
            }
            lastError = error;
            retryMs = backoff(retryMs);
        }
    }

    private static long backoff(long delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            // stop() interrupted the sleep.
        }
        return Math.min(delay * 2, MAX_RETRY_MS);
    }

    private void readFrames(Transport peer) throws IOException {
        int version = HostProtocol.readHello(peer.input());
        Transport loser;
        synchronized (lock) {
            if (stopped || active != null || (peer != pipe && peer != socket)) return;
            active = peer;
            if (peer == pipe) {
                loser = socket;
                socket = null;
            } else {
                loser = pipe;
                pipe = null;
                startWriting(peer);
            }
        }
        closeQuietly(loser);
        Log.i(TAG, "connected via " + peer.getClass().getSimpleName() + ", protocol v" + version);
        while (active == peer) {
            HostProtocol.Command command = HostProtocol.read(peer.input());
            if (debug()) Log.d(TAG, "recv " + command);
            if (command.type == HostProtocol.HELLO) continue;
            main.post(() -> {
                if (active == peer) listener.onHostCommand(command);
            });
        }
    }

    private boolean disconnect(Transport peer) {
        boolean wasActive;
        synchronized (lock) {
            if (peer == pipe) pipe = null;
            if (peer == socket) socket = null;
            if (peer == outgoing) outgoing = null;
            wasActive = peer == active;
            if (wasActive) {
                active = null;
                lock.notifyAll();
            }
        }
        closeQuietly(peer);
        return wasActive;
    }

    /** Called under lock. Never redirect a queued write to a later connection. */
    private void startWriting(Transport peer) {
        outgoing = peer;
        State s = state;
        submit(() -> {
            if (outgoing != peer) return;
            write(peer, HostProtocol.focus(s.active, s.inputType, s.imeOptions));
            if (s.cursor != null) write(peer, HostProtocol.cursor(s.cursor[0], s.cursor[1], s.cursor[2], s.cursor[3]));
        });
    }

    private void send(byte[] frame) {
        synchronized (lock) {
            Transport peer = outgoing;
            if (peer == null || stopped) return;
            submit(() -> {
                if (outgoing == peer) write(peer, frame);
            });
        }
    }

    private void submit(Runnable task) {
        try {
            writer.execute(task);
        } catch (RejectedExecutionException e) {
            // stop() has already been called
        }
    }

    /** Write thread. Close on failure to wake the reader. */
    private void write(Transport p, byte[] frame) {
        try {
            p.write(frame);
            if (debug()) Log.d(TAG, "send " + HostProtocol.describe(frame));
        } catch (IOException e) {
            if (!stopped) Log.i(TAG, "write failed: " + e);
            disconnect(p);
        }
    }

    private static void closeQuietly(Closeable p) {
        if (p == null) return;
        try {
            p.close();
        } catch (IOException e) {
            // Already disconnected; nothing to do
        }
    }

    private static boolean debug() {
        return Log.isLoggable(TAG, Log.DEBUG);
    }
}
