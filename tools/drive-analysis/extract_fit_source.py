#!/usr/bin/env python3
"""Extract and verify a Gadgetbridge source archive inside an original .fit file."""
import argparse
import io
import json
from pathlib import Path
import zipfile


def fit_crc(data):
    result = 0
    for value in data:
        result ^= value
        for _ in range(8):
            result = (result >> 1) ^ (0xA001 if result & 1 else 0)
    return result


def records(fit):
    if len(fit) < 14 or fit[8:12] != b".FIT" or fit[0] not in (12, 14):
        raise ValueError("Not a supported FIT file")
    i = fit[0]
    stop = i + int.from_bytes(fit[4:8], "little")
    if stop + 2 != len(fit) or fit_crc(fit[:stop]) != int.from_bytes(fit[stop:], "little"):
        raise ValueError("Incorrect FIT length or CRC")
    if i == 14 and fit[12:14] != b"\0\0" and fit_crc(fit[:12]) != int.from_bytes(fit[12:14], "little"):
        raise ValueError("Incorrect FIT header CRC")
    definitions = {}

    def take(size):
        nonlocal i
        if i + size > stop:
            raise ValueError("Truncated FIT record")
        value = fit[i:i + size]
        i += size
        return value

    while i < stop:
        flags = take(1)[0]
        compressed = bool(flags & 0x80)
        local = (flags >> 5) & 3 if compressed else flags & 15
        if not compressed and flags & 0x40:
            _, architecture, a, b, n = take(5)
            if architecture not in (0, 1):
                raise ValueError("Invalid FIT definition")
            endian = "big" if architecture else "little"
            number = int.from_bytes(bytes((a, b)), endian)
            fields = [tuple(take(3)) for _ in range(n)]
            dev = [tuple(take(3)) for _ in range(take(1)[0])] if flags & 0x20 else []
            definitions[local] = number, fields, dev, endian
            continue
        if local not in definitions:
            raise ValueError("Undefined FIT message")
        number, fields, dev, endian = definitions[local]
        values = {index: take(size) for index, size, _ in fields if not (compressed and index == 253)}
        for _, size, _ in dev:
            take(size)
        yield number, values, endian


def extract(fit):
    data = bytearray()
    n = 0
    previous_length = 240
    for number, values, endian in records(fit):
        if number != 0xFFA7 or values.get(0) != b"GBW1":
            continue
        if set(values) != {0, 1, 2, 3} or not all(len(values[i]) == size for i, size in [(1, 4), (2, 2), (3, 240)]):
            raise ValueError("Invalid Gadgetbridge source record fields")
        sequence = int.from_bytes(values[1], endian)
        length = int.from_bytes(values[2], endian)
        if sequence != n or previous_length != 240 or not 0 < length <= 240:
            raise ValueError("Missing or invalid Gadgetbridge source record")
        data += values[3][:length]
        previous_length = length
        n += 1
    if n == 0:
        raise ValueError("This FIT does not contain a Gadgetbridge source archive")
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        if archive.testzip() is not None:
            raise ValueError("Invalid embedded workout archive")
        manifest = json.loads(archive.read("workout-source.json"))
        if manifest.get("schema") != "gadgetbridge.workout-source/v1":
            raise ValueError("Unsupported workout source schema")
        for name, state in manifest["attachments"].items():
            if state == "present" and name not in archive.namelist():
                raise ValueError("A workout attachment is missing")
    return bytes(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fit", type=Path)
    parser.add_argument("archive_out", type=Path, help="A new local .zip file containing only this workout")
    args = parser.parse_args()
    data = extract(args.fit.read_bytes())
    with args.archive_out.open("xb") as out:
        out.write(data)


if __name__ == "__main__":
    main()
