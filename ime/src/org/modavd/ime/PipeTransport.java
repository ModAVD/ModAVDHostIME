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

import java.io.DataInput;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Android's RandomAccessFile.close() wakes a blocked goldfish read, unlike a plain close(2). */
final class PipeTransport implements Transport {
    private final RandomAccessFile pipe;

    PipeTransport(RandomAccessFile pipe) {
        this.pipe = pipe;
    }

    static PipeTransport open() throws IOException {
        return new PipeTransport(new RandomAccessFile(HostProtocol.DEVICE, "rw"));
    }

    @Override
    public void greet() throws IOException {
        // The host connector reads only up to the \0. Keep the two writes separate.
        write(HostProtocol.CONNECT);
        Transport.super.greet();
    }

    @Override
    public DataInput input() {
        return pipe;
    }

    @Override
    public void write(byte[] bytes) throws IOException {
        pipe.write(bytes);
    }

    @Override
    public void close() throws IOException {
        pipe.close();
    }
}
