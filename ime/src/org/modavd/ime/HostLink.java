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
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The connections to the host: either the classic pipe or authenticated local peers, whichever answers V first.
 * Local peers share the field (the emulator's window, the manager, modavd_extras): all of them are told the focus,
 * and what they send is applied in the order it arrives.
 */
final class HostLink {
    interface Listener {
        /** Called on the main thread. False when the command reached no text field. */
        boolean onHostCommand(HostProtocol.Command command);
    }

    private static final String TAG = HostImeService.TAG;
    private static final long FIRST_RETRY_MS = 1000;
    private static final long MAX_RETRY_MS = 30000;
    /** After this many failures in a row (the backoff has reached its 30 s cap), the same error is logged only once per QUIET_EVERY failures, so an old emulator does not flood the log. */
    private static final int QUIET_AFTER = 6;
    private static final int QUIET_EVERY = 20;
    /** Local peers at a time, those still shaking hands included. More are closed rather than queued for later. */
    private static final int MAX_SOCKETS = 8;

    /** The current state to tell the host. Replaced only on the main thread; a write thread reads all of it when its peer connects. */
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

    /** One connection. It writes on a thread of its own, so a host that stops reading holds up nobody else. */
    private static final class Peer {
        final Transport transport;
        final ScheduledExecutorService writer =
                Executors.newSingleThreadScheduledExecutor(r -> daemon("ModAVDIme-write", r));
        /** V was answered: its commands count. Written under lock. */
        volatile boolean connected;
        /** It gets F and R. The classic pipe does from right after its V, as before. Written under lock. */
        volatile boolean told;
        /** Main thread: commands since the last Q that reached no field. */
        int lost;

        Peer(Transport transport) {
            this.transport = transport;
        }

        void submit(Runnable task) {
            try {
                writer.execute(task);
            } catch (RejectedExecutionException e) {
                // Already disconnected.
            }
        }

        void close() {
            closeQuietly(transport);
            writer.shutdownNow();
        }
    }

    private final Listener listener;
    private final Handler main;
    /** Tells this input method from an app that took the socket's name: only a dump of the service and A frames show it. */
    private final byte[] identity = new byte[HostProtocol.IDENTITY_SIZE];
    private final Thread reader = daemon("ModAVDIme-pipe", this::pipeLoop);
    private final Thread acceptor = daemon("ModAVDIme-accept", this::listen);
    private final Object lock = new Object();
    private volatile boolean stopped;
    private LocalSocketTransport.Server server;
    // All transitions are under lock. A connected pipe has no sockets beside it, and a connected socket no pipe.
    private Peer pipe;
    private final List<Peer> sockets = new ArrayList<>();
    private volatile State state = new State(false, 0, 0, null);

    HostLink(Listener listener, Handler main) {
        this.listener = listener;
        this.main = main;
        new SecureRandom().nextBytes(identity);
    }

    private static Thread daemon(String name, Runnable run) {
        Thread thread = new Thread(run, name);
        thread.setDaemon(true);
        return thread;
    }

    /** For a dump of the service, which apps may not ask for. */
    String identity() {
        StringBuilder hex = new StringBuilder();
        for (byte b : identity) hex.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        return hex.toString();
    }

    void start() {
        reader.start();
        acceptor.start();
    }

    void stop() {
        Peer lastPipe;
        List<Peer> lastSockets;
        LocalSocketTransport.Server lastServer;
        synchronized (lock) {
            if (stopped) return;
            stopped = true;
            lastPipe = pipe;
            lastSockets = new ArrayList<>(sockets);
            lastServer = server;
            if (lastPipe != null) lastPipe.connected = false;
            for (Peer peer : lastSockets) peer.connected = false;
            lock.notifyAll();
        }
        closeQuietly(lastServer);
        for (Peer peer : lastSockets) peer.close();
        if (lastPipe != null && lastPipe.told) {
            lastPipe.submit(() -> {
                write(lastPipe, HostProtocol.focus(false, 0, 0));
                lastPipe.close();
            });
        } else if (lastPipe != null) {
            lastPipe.close();
        }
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
    // With several connections it is the newest one, those still shaking hands first.
    String socketIdentity() {
        synchronized (lock) {
            Peer newest = null;
            for (Peer peer : sockets) {
                if (newest == null || newest.connected || !peer.connected) newest = peer;
            }
            if (stopped || server == null || newest == null) return null;
            long listener = server.listenerInode();
            long peer = ((LocalSocketTransport) newest.transport).socketInode();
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
                    Transport transport = bound.accept(TAG);
                    if (transport == null) continue;
                    synchronized (lock) {
                        if (!stopped && !pipeConnected() && sockets.size() < MAX_SOCKETS) {
                            Peer peer = new Peer(transport);
                            sockets.add(peer);
                            daemon("ModAVDIme-socket", () -> readSocket(peer)).start();
                            continue;
                        }
                    }
                    closeQuietly(transport);
                }
            } catch (IOException | RuntimeException e) {
                if (stopped) return;
                Log.i(TAG, "local listener unavailable: " + e);
                retryMs = backoff(retryMs);
            }
        }
    }

    private void readSocket(Peer peer) {
        try {
            // Bound even a partial handshake, without timing out an idle text field.
            peer.writer.schedule(() -> {
                synchronized (lock) {
                    if (peer.connected || !sockets.remove(peer)) return;
                }
                closeQuietly(peer.transport);
            }, 5, TimeUnit.SECONDS);
            peer.transport.greet();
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
            Peer p = null;
            String error;
            boolean greeted;
            try {
                synchronized (lock) {
                    while (!stopped && anyConnected()) lock.wait();
                    if (stopped) return;
                }
                p = new Peer(PipeTransport.open());
                synchronized (lock) {
                    if (stopped || anyConnected()) continue;
                    pipe = p;
                }
                p.transport.greet();
                synchronized (lock) {
                    if (stopped || pipe != p) continue;
                    startTelling(p);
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

    /** Under lock. */
    private boolean pipeConnected() {
        return pipe != null && pipe.connected;
    }

    /** Under lock. */
    private boolean anyConnected() {
        if (pipeConnected()) return true;
        for (Peer peer : sockets) {
            if (peer.connected) return true;
        }
        return false;
    }

    private void readFrames(Peer peer) throws IOException {
        int version = HostProtocol.readHello(peer.transport.input());
        List<Peer> losers = new ArrayList<>();
        synchronized (lock) {
            if (stopped) return;
            if (peer == pipe) {
                if (anyConnected()) return;
                losers.addAll(sockets);
                sockets.clear();
            } else {
                if (!sockets.contains(peer) || pipeConnected()) return;
                if (pipe != null) losers.add(pipe);
                pipe = null;
                startTelling(peer);
            }
            peer.connected = true;
        }
        for (Peer loser : losers) loser.close();
        Log.i(TAG, "connected via " + peer.transport.getClass().getSimpleName() + ", protocol v" + version);
        while (peer.connected) {
            HostProtocol.Command command = HostProtocol.read(peer.transport.input());
            if (debug()) Log.d(TAG, "recv " + command);
            if (command.type == HostProtocol.HELLO) continue;
            main.post(() -> run(peer, command));
        }
    }

    /** Main thread. Q is answered here, so everything its peer sent before it has been applied. */
    private void run(Peer peer, HostProtocol.Command command) {
        if (!peer.connected) return;
        if (command.type != HostProtocol.QUERY) {
            // Without a field Android still has a connection that takes everything and types nothing, so go by the focus.
            if (!state.active || !listener.onHostCommand(command)) peer.lost++;
            return;
        }
        byte[] answer = HostProtocol.answer(command.arg0, peer.lost, identity);
        peer.lost = 0;
        peer.submit(() -> write(peer, answer));
    }

    private boolean disconnect(Peer peer) {
        boolean wasConnected;
        synchronized (lock) {
            if (peer == pipe) pipe = null;
            sockets.remove(peer);
            wasConnected = peer.connected;
            peer.connected = false;
            peer.told = false;
            if (wasConnected) lock.notifyAll();
        }
        peer.close();
        return wasConnected;
    }

    /** Called under lock. A new connection starts with the latest state, never with what was queued for another one. */
    private void startTelling(Peer peer) {
        peer.told = true;
        State s = state;
        peer.submit(() -> {
            write(peer, HostProtocol.focus(s.active, s.inputType, s.imeOptions));
            if (s.cursor != null) write(peer, HostProtocol.cursor(s.cursor[0], s.cursor[1], s.cursor[2], s.cursor[3]));
        });
    }

    private void send(byte[] frame) {
        synchronized (lock) {
            if (stopped) return;
            if (pipe != null && pipe.told) tell(pipe, frame);
            for (Peer peer : sockets) {
                if (peer.told) tell(peer, frame);
            }
        }
    }

    private void tell(Peer peer, byte[] frame) {
        peer.submit(() -> write(peer, frame));
    }

    /** The peer's write thread. Close on failure to wake its reader, which ends the connection. */
    private void write(Peer peer, byte[] frame) {
        try {
            peer.transport.write(frame);
            if (debug()) Log.d(TAG, "send " + HostProtocol.describe(frame));
        } catch (IOException e) {
            if (!stopped && peer.told) Log.i(TAG, "write failed: " + e);
            closeQuietly(peer.transport);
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
