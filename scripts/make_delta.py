#!/usr/bin/env python3
"""Делает дельта-обновление BekBrowser: из старого APK (уже стоит у пользователя) получить новый.

Почти весь APK — это GeckoView (~90 МБ), который между нашими сборками обычно не меняется. Поэтому вместо
целого APK можно передать только изменившиеся записи архива, а всё остальное скопировать из старого APK.

Формат (весь поток сжат gzip):
    b"BKD1"                      магия
    u64  размер нового APK
    32 б sha256 нового APK
    операции:
      0x01 u64 offset u64 len    скопировать len байт из старого APK начиная с offset
      0x02 u64 len <len байт>    вставить байты как есть
      0x00                       конец
Все числа — big-endian (как DataInputStream.readLong в Java).

Использование: make_delta.py old.apk new.apk out.delta [макс. доля от размера нового APK, по умолчанию 0.5]
Если дельта получается больше этой доли (например, сменилась версия GeckoView), файл не создаётся.
"""
import gzip
import hashlib
import struct
import sys
import zipfile

LOCAL_HEADER = struct.Struct("<IHHHHHIIIHH")
LOCAL_SIG = 0x04034B50


def entries(path, data):
    """(имя, crc, сжатый размер, метод) -> (начало данных, конец данных) для каждой записи архива."""
    out = []
    with zipfile.ZipFile(path) as z:
        for info in z.infolist():
            off = info.header_offset
            sig, _ver, _flags, _method, _t, _d, _crc, _cs, _us, fnlen, extralen = LOCAL_HEADER.unpack_from(data, off)
            if sig != LOCAL_SIG:
                raise ValueError(f"bad local header for {info.filename}")
            start = off + LOCAL_HEADER.size + fnlen + extralen
            key = (info.filename, info.CRC, info.compress_size, info.compress_type)
            out.append((off, start, start + info.compress_size, key))
    return out


def main() -> int:
    old_path, new_path, out_path = sys.argv[1:4]
    max_ratio = float(sys.argv[4]) if len(sys.argv) > 4 else 0.5
    old = open(old_path, "rb").read()
    new = open(new_path, "rb").read()

    old_index = {key: (start, end) for _off, start, end, key in entries(old_path, old)}
    ops = []  # ("C", old_off, len) | ("L", new_off, len)

    def literal(a, b):
        if b <= a:
            return
        if ops and ops[-1][0] == "L" and ops[-1][1] + ops[-1][2] == a:
            ops[-1] = ("L", ops[-1][1], ops[-1][2] + (b - a))
        else:
            ops.append(("L", a, b - a))

    def copy(old_off, length):
        if ops and ops[-1][0] == "C" and ops[-1][1] + ops[-1][2] == old_off:
            ops[-1] = ("C", ops[-1][1], ops[-1][2] + length)
        else:
            ops.append(("C", old_off, length))

    cursor = 0
    copied = 0
    for _off, start, end, key in sorted(entries(new_path, new)):
        literal(cursor, start)
        match = old_index.get(key)
        if match and end > start and old[match[0]:match[1]] == new[start:end]:
            copy(match[0], end - start)
            copied += end - start
        else:
            literal(start, end)
        cursor = end
    literal(cursor, len(new))

    raw = bytearray(b"BKD1")
    raw += struct.pack(">Q", len(new))
    raw += hashlib.sha256(new).digest()
    for op in ops:
        if op[0] == "C":
            raw += struct.pack(">BQQ", 1, op[1], op[2])
        else:
            raw += struct.pack(">BQ", 2, op[2])
            raw += new[op[1]:op[1] + op[2]]
    raw += b"\x00"
    packed = gzip.compress(bytes(raw), compresslevel=9)

    # Самопроверка: собираем новый APK из старого по дельте и сравниваем
    rebuilt = bytearray()
    for op in ops:
        rebuilt += old[op[1]:op[1] + op[2]] if op[0] == "C" else new[op[1]:op[1] + op[2]]
    if bytes(rebuilt) != new:
        print("delta self-check FAILED", file=sys.stderr)
        return 1

    ratio = len(packed) / len(new)
    print(f"{out_path}: {len(packed) / 1048576:.2f} MB ({ratio:.1%} of {len(new) / 1048576:.1f} MB), "
          f"reused {copied / 1048576:.1f} MB from old APK")
    if ratio > max_ratio:
        print("delta too large, skipped")
        return 0
    with open(out_path, "wb") as f:
        f.write(packed)
    return 0


if __name__ == "__main__":
    sys.exit(main())
