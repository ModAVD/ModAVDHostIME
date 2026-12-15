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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.ProtocolException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;

/** 在 JVM 上用临时文件和内存流分别跑两个实际传输类，不需要 Android 运行时。 */
public final class TransportTest {
    private static final HexFormat HEX = HexFormat.of();
    private static final String V = "050000005601000000";
    private static final String TEXT = "e4b8adf09f9880f0a08080";
    private static final String FRAMES = V + "0c00000043" + TEXT + "100000005005000000" + TEXT
            + "0100000045" + "0a0000004b1d0000000110000002" + "09000000440200000003000000";

    public static void main(String[] args) throws IOException {
        check(LocalSocketTransport.allowed(2000) && LocalSocketTransport.allowed(0), "shell/root");
        for (int uid : new int[]{-1, 1000, 10000, 102000}) {
            check(!LocalSocketTransport.allowed(uid), "uid " + uid);
        }
        try (Transport peer = new LocalSocketTransport(new ByteArrayInputStream(HEX.parseHex("0100000045")),
                new ByteArrayOutputStream(), () -> {})) {
            try {
                HostProtocol.readHello(peer.input());
                throw new AssertionError("accepted E before V");
            } catch (ProtocolException expected) {
                // 未握手前不接收输入。
            }
        }
        Path path = Files.createTempFile("ime-pipe", ".bin");
        try {
            for (int chunk : new int[]{1, 3, 65536}) {
                both(path, chunk, FRAMES, EOFException.class);
                for (String invalid : new String[]{"00000000", "01000100", "ffffffff"}) {
                    both(path, chunk, FRAMES + invalid, ProtocolException.class);
                }
                for (String partial : new String[]{"0100", "0500000043f09f"}) {
                    both(path, chunk, FRAMES + partial, EOFException.class);
                }

            }
        } finally {
            Files.delete(path);
        }
        System.out.println("TransportTest: pipe and local socket passed");
    }

    // 每次读取最多 chunk 字节。同一串帧先后经过两种传输，只有管道带服务名前缀。
    private static void both(Path path, int chunk, String hex, Class<? extends IOException> error) throws IOException {
        byte[] bytes = HEX.parseHex(hex);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ByteArrayInputStream input = new ByteArrayInputStream(bytes) {
            @Override
            public int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(chunk, len));
            }
        };
        try (Transport socket = new LocalSocketTransport(input, output, input)) {
            exercise(socket, error);
        }
        check(HEX.formatHex(output.toByteArray()).equals(V + "0a00000046010100000002000000"
                + "110000005201000000020000000300000004000000"), "V/F/R");

        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw") {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return super.read(b, off, Math.min(chunk, len));
            }
        }; Transport pipe = new PipeTransport(file)) {
            int prefix = 16 + output.size();
            file.setLength(prefix);
            file.seek(prefix);
            file.write(bytes);
            file.seek(0);
            exercise(pipe, error);
            file.seek(0);
            byte[] written = new byte[prefix];
            file.readFully(written);
            check(HEX.formatHex(written).equals("706970653a6d6f646176645f696d6500"
                    + HEX.formatHex(output.toByteArray())), "pipe prefix + V/F/R");
        }
    }

    private static void exercise(Transport transport, Class<? extends IOException> error) throws IOException {
        transport.greet();
        transport.write(HostProtocol.focus(true, 1, 2));
        transport.write(HostProtocol.cursor(1, 2, 3, 4));
        DataInput in = transport.input();
        check(HostProtocol.readHello(in) == 1, "V");
        HostProtocol.Command c = HostProtocol.read(in);
        check(c.type == 'C' && "中😀𠀀".equals(c.text), "C");
        HostProtocol.Command p = HostProtocol.read(in);
        check(p.type == 'P' && p.arg0 == 5 && c.text.equals(p.text), "P");
        check(HostProtocol.read(in).type == 'E', "E");
        HostProtocol.Command k = HostProtocol.read(in);
        check(k.type == 'K' && k.arg0 == 29 && k.arg1 == 4097 && k.arg2 == 2, "K");
        HostProtocol.Command d = HostProtocol.read(in);
        check(d.type == 'D' && d.arg0 == 2 && d.arg1 == 3, "D");
        try {
            HostProtocol.read(in);
            throw new AssertionError("expected stream failure");
        } catch (IOException e) {
            if (e.getClass() != error) throw e;
        }
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
