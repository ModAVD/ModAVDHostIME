#!/usr/bin/env python3
# Copyright 2026 qiyinxi
# SPDX-License-Identifier: AGPL-3.0-or-later
"""在宿主通过已有的实例专用 adb 转发探测 IME v1。仅使用测试文字。

    adb -P <实例专用服务端口> -s <实例串号> forward tcp:0 localabstract:modavd_ime
    python scripts/ime_socket_probe.py <返回的端口> --listen 10
    python scripts/ime_socket_probe.py <返回的端口> --preedit ni --commit 你 --delete 1 0
    adb -P <实例专用服务端口> -s <实例串号> forward --remove tcp:<返回的端口>

脚本只连 127.0.0.1，不调用 adb。先让测试编辑框获得焦点。按参数顺序发帧，可重复。
收到 F 才能确定文字模式，未激活时拒绝发送输入。只打印客体帧，v1 没有输入回执。
"""

import argparse
import math
import select
import socket
import struct
import sys
import time


def frame(kind, data):
    size = 1 + len(data)
    if size > 65536:
        raise ValueError("超过单帧上限 / frame too large")
    return struct.pack("<I", size) + kind + data


class Command(argparse.Action):
    def __call__(self, parser, args, values, option_string=None):
        try:
            if option_string == "--delete":
                before, after = map(int, values)
                if not (0 <= before <= 0x7fffffff and 0 <= after <= 0x7fffffff):
                    raise ValueError()
                packet = frame(b"D", struct.pack("<ii", before, after))
            elif option_string == "--preedit":
                packet = frame(b"P", struct.pack("<i", -1) + values.encode("utf-8"))
            else:
                packet = frame(b"C", values.encode("utf-8"))
        except ValueError:
            parser.error(f"{option_string} 参数无效或过长 / invalid or oversized argument")
        args.commands.append(packet)


def read_exact(sock, count):
    data = bytearray()
    while len(data) < count:
        part = sock.recv(count - len(data))
        if not part:
            raise EOFError("连接已断开 / disconnected")
        data.extend(part)
    return data


def receive(sock):
    size, = struct.unpack("<I", read_exact(sock, 4))
    if not 1 <= size <= 65536:
        raise ValueError("帧长度越界 / invalid frame length")
    data = read_exact(sock, size)
    if data[0] == ord("V") and size == 5:
        version, = struct.unpack_from("<I", data, 1)
        print(f"V version={version}", flush=True)
        return "V", version
    if data[0] == ord("F") and size == 10 and data[1] in (0, 1):
        active, input_type, options = struct.unpack_from("<BII", data, 1)
        print(f"F active={active} inputType={input_type:#x} imeOptions={options:#x}", flush=True)
        return "F", active
    if data[0] == ord("R") and size == 17:
        print("R", *struct.unpack_from("<iiii", data, 1), flush=True)
        return "R", None
    raise ValueError("客体帧无效 / invalid guest frame")


def probe(sock, commands, listen):
    if receive(sock) != ("V", 1):
        raise ValueError("需要 v1 握手 / expected v1 greeting")
    sock.sendall(frame(b"V", struct.pack("<I", 1)))
    kind, active = receive(sock)
    if kind != "F":
        raise ValueError("缺少焦点状态 / expected focus state")
    if commands and not active:
        raise ValueError("未进入文字模式 / text mode inactive")
    for packet in commands:
        sock.sendall(packet)

    end = time.monotonic() + listen
    while True:
        remaining = end - time.monotonic()
        if remaining <= 0 or not select.select([sock], [], [], remaining)[0]:
            return
        receive(sock)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
                                     allow_abbrev=False)
    parser.add_argument("port", type=int)
    parser.add_argument("--listen", type=float, default=1, help="发送后继续读帧的秒数，默认 1")
    parser.set_defaults(commands=[])
    parser.add_argument("--preedit", action=Command, metavar="TEXT")
    parser.add_argument("--commit", action=Command, metavar="TEXT")
    parser.add_argument("--delete", nargs=2, action=Command, metavar=("BEFORE", "AFTER"),
                        help="删除光标前后的 UTF-16 单元数")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535 or not math.isfinite(args.listen) or args.listen < 0:
        parser.error("端口或等待时间无效 / invalid port or listen time")
    try:
        with socket.create_connection(("127.0.0.1", args.port), timeout=5) as sock:
            probe(sock, args.commands, args.listen)
    except (OSError, EOFError, ValueError, OverflowError) as exc:
        sys.exit(f"探测失败 / probe failed ({exc})")


if __name__ == "__main__":
    main()
