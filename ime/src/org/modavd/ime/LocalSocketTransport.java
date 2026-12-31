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

import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.Closeable;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Guest-side abstract socket. Never send even the greeting before checking the kernel credentials. */
final class LocalSocketTransport implements Transport {
    private static final String NAME = "modavd_ime";
    private final DataInputStream in;
    private final OutputStream out;
    private Closeable connection;
    private long socketInode;

    LocalSocketTransport(InputStream in, OutputStream out, Closeable connection) {
        this.in = new DataInputStream(in);
        this.out = out;
        this.connection = connection;
    }

    static boolean allowed(int uid) {
        return uid == 2000 || uid == 0; // shell or root
    }

    long socketInode() { return socketInode; }

    static final class Server implements Closeable {
        private final LocalServerSocket server;
        private boolean closed;

        private static long inode(FileDescriptor fd) {
            try {
                return fd != null && fd.valid() ? Os.fstat(fd).st_ino : 0;
            } catch (ErrnoException | SecurityException error) {
                return 0;
            }
        }

        Server() throws IOException {
            server = new LocalServerSocket(NAME);
        }

        synchronized long listenerInode() {
            return closed ? 0 : inode(server.getFileDescriptor());
        }

        LocalSocketTransport accept(String tag) throws IOException {
            LocalSocket peer = server.accept();
            boolean handedOff = false;
            try {
                Credentials credentials = peer.getPeerCredentials();
                if (credentials == null || !allowed(credentials.getUid())) return null;
                if (Log.isLoggable(tag, Log.DEBUG)) {
                    Log.d(tag, "allowed local peer uid=" + credentials.getUid());
                }
                LocalSocketTransport channel = new LocalSocketTransport(
                        peer.getInputStream(), peer.getOutputStream(), () -> {
                            shutdown(peer.getFileDescriptor());
                            peer.close();
                        });
                channel.socketInode = inode(peer.getFileDescriptor());
                handedOff = true;
                return channel;
            } catch (IOException | SecurityException e) {
                // A failed credential lookup or a disappearing peer must not tear down the listener.
                return null;
            } finally {
                if (!handedOff) peer.close();
            }
        }

        @Override
        public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            shutdown(server.getFileDescriptor());
            server.close();
        }

        // Wake a concurrent accept/read/write before releasing the file descriptor.
        private static void shutdown(FileDescriptor fd) {
            if (fd == null) return;
            try {
                Os.shutdown(fd, OsConstants.SHUT_RDWR);
            } catch (ErrnoException e) {
                // Already disconnected.
            }
        }
    }

    @Override
    public DataInput input() {
        return in;
    }

    @Override
    public void write(byte[] bytes) throws IOException {
        out.write(bytes);
    }

    @Override
    public synchronized void close() throws IOException {
        if (connection == null) return;
        connection.close();
        connection = null;
    }
}
