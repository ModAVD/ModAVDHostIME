"""Compare a release APK with a tag build outside the APK signing block."""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import re
import struct
import subprocess
from pathlib import Path

MAGIC = b"APK Sig Block 42"
V2_ID = 0x7109871A
V3_ID = 0xF05368C0
VERITY_ID = 0x42726577


@dataclass(frozen=True)
class Layout:
    block_start: int
    block_end: int
    central_directory: int
    eocd: int


def parse_layout(data: bytes) -> Layout:
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0 or eocd + 22 > len(data):
        raise ValueError("找不到 EOCD / EOCD not found")
    disk, cd_disk, disk_entries, entries, cd_size, cd_offset = struct.unpack_from("<HHHHII", data, eocd + 4)
    if disk or cd_disk or disk_entries != entries:
        raise ValueError("不支持多磁盘 ZIP / multi-disk ZIP is not supported")
    if eocd + 22 + struct.unpack_from("<H", data, eocd + 20)[0] != len(data):
        raise ValueError("EOCD 不是文件末尾 / EOCD is not at the end of the file")
    if cd_offset + cd_size != eocd:
        raise ValueError("中央目录与 EOCD 不相邻 / central directory is not adjacent to EOCD")
    if cd_offset < 24:
        raise ValueError("签名块空间不足 / not enough space for the signing block")
    if data[cd_offset - 16:cd_offset] != MAGIC:
        raise ValueError("APK Sig Block 42 魔数不对 / APK Sig Block 42 magic is invalid")
    last_size = struct.unpack_from("<Q", data, cd_offset - 24)[0]
    block_start = cd_offset - last_size - 8
    if block_start < 0 or block_start + 8 > cd_offset - 24:
        raise ValueError("APK 签名块长度不对 / APK signing-block length is invalid")
    first_size = struct.unpack_from("<Q", data, block_start)[0]
    if first_size != last_size or block_start + first_size + 8 != cd_offset:
        raise ValueError("APK 签名块首尾长度不一致 / APK signing-block lengths do not match")
    pair_start = block_start + 8
    pair_end = cd_offset - 24
    ids = set()
    while pair_start < pair_end:
        if pair_start + 8 > pair_end:
            raise ValueError("APK 签名块 pair 长度缺失 / APK signing-block pair length is missing")
        pair_size = struct.unpack_from("<Q", data, pair_start)[0]
        pair_data = pair_start + 8
        pair_limit = pair_data + pair_size
        if pair_limit > pair_end or pair_size < 4:
            raise ValueError("APK 签名块 pair 越界 / APK signing-block pair is out of bounds")
        ids.add(struct.unpack_from("<I", data, pair_data)[0])
        pair_start = pair_limit
    if pair_start != pair_end or not {V2_ID, V3_ID, VERITY_ID}.issubset(ids):
        raise ValueError("APK 签名块缺少 v2/v3/verity pair / APK signing block has no v2/v3/verity pair")
    return Layout(block_start, cd_offset, cd_offset, eocd)


def normalized_central_and_eocd(data: bytes, layout: Layout) -> bytes:
    tail = bytearray(data[layout.central_directory:])
    eocd_in_tail = layout.eocd - layout.central_directory
    # The EOCD central-directory offset necessarily changes with the signing block.
    struct.pack_into("<I", tail, eocd_in_tail + 16, 0)
    return bytes(tail)


def compare_apks(built_signed: bytes, release: bytes) -> None:
    built_layout = parse_layout(built_signed)
    release_layout = parse_layout(release)
    built_block_length = built_layout.block_end - built_layout.block_start
    release_block_length = release_layout.block_end - release_layout.block_start
    if built_block_length != release_block_length or built_block_length != 8192:
        raise ValueError("RSA-4096 签名块长度不是双方相同的 8192 字节 / the RSA-4096 signing block is not 8192 bytes on both sides")
    if built_signed[:built_layout.block_start] != release[:release_layout.block_start]:
        raise ValueError("签名块之前的 APK 条目字节不同 / APK entry bytes before the signing block differ")
    if normalized_central_and_eocd(built_signed, built_layout) != normalized_central_and_eocd(release, release_layout):
        raise ValueError("APK 中央目录或 EOCD 不同 / APK central directory or EOCD differs")


def verify_certificate(apksigner: str, apk: Path, expected_sha256: str) -> str:
    result = subprocess.run(
        [apksigner, "verify", "--verbose", "--print-certs", "--min-sdk-version", "30", str(apk)],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    output = result.stdout + result.stderr
    if result.returncode != 0:
        raise ValueError(f"apksigner verify 失败：\n{output}")
    if not re.search(r"Verified using v3 scheme \(APK Signature Scheme v3\): true", output, re.I):
        raise ValueError("发布 APK 没有通过 v3 验证 / release APK did not pass v3 verification")
    digests = [m.replace(":", "").lower() for m in re.findall(r"Signer #\d+ certificate SHA-256 digest:\s*([0-9a-f:]+)", output, re.I)]
    if len(digests) != 1:
        raise ValueError(f"发布 APK 的签名者数量不是 1 / release APK does not have exactly one signer：{digests}")
    expected = expected_sha256.replace(":", "").lower()
    if digests[0] != expected:
        raise ValueError(f"证书摘要不符 / certificate digest does not match：{digests[0]} != {expected}")
    return digests[0]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--built-apk", type=Path)
    mode.add_argument("--certificate-only", action="store_true")
    parser.add_argument("--release-apk", type=Path, required=True)
    parser.add_argument("--apksigner", required=True)
    parser.add_argument("--certificate-sha256", required=True)
    args = parser.parse_args()
    if args.built_apk is not None:
        compare_apks(args.built_apk.read_bytes(), args.release_apk.read_bytes())
        print("签名以外的 APK 字节和中央目录一致 / APK bytes outside the signature match")
    digest = verify_certificate(args.apksigner, args.release_apk, args.certificate_sha256)
    print(f"证书 SHA-256 / Certificate SHA-256: {digest}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
