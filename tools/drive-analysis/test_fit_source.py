"""Run with Python 3 and a JDK. Exercises the production FIT extension writer."""
import io
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import unittest
import zipfile

from extract_fit_source import extract, fit_crc, records

JAVA = Path(__file__).resolve().parents[2] / "app/src/main/java/nodomain/freeyourgadget/gadgetbridge"


def fit_file(messages):
    header = struct.pack("<BBHI4s", 14, 16, 21117, len(messages), b".FIT")
    file = header + struct.pack("<H", fit_crc(header)) + messages
    return file + struct.pack("<H", fit_crc(file))


class FitSourceTest(unittest.TestCase):
    def test_production_writer_preserves_records_and_binary_source(self):
        cadences = [(1000000, 0), (1000001, 171), (1000007, 197)]
        payload = b"\x40\x00\x00\x14\x00\x02\xfd\x04\x86\x04\x01\x02"
        payload += b"".join(struct.pack("<BIB", 0, stamp, cadence) for stamp, cadence in cadences)
        original = fit_file(payload)
        source_array = bytes(range(256)) * 6
        source = io.BytesIO()
        with zipfile.ZipFile(source, "w") as archive:
            archive.writestr("workout-source.json", json.dumps({
                "schema": "gadgetbridge.workout-source/v1",
                "attachments": {"attachments/gps.bin": "present", "attachments/track.gpx": "missing"},
                "tables": {"HUAWEI_WORKOUT_DATA_SAMPLE": [
                    {"TIMESTAMP": stamp, "CADENCE": cadence, "HUAWEI_ONLY_METRIC": index + 11}
                    for index, (stamp, cadence) in enumerate(cadences)
                ]},
            }))
            archive.writestr("attachments/gps.bin", source_array)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            source_fit, source_zip, result = tuple(path / n for n in ("plain.fit", "src.zip", "result.fit"))
            source_fit.write_bytes(original)
            source_zip.write_bytes(source.getvalue())
            main = path / "Check.java"
            main.write_text("""
                import java.nio.file.*;
                import nodomain.freeyourgadget.gadgetbridge.export.FitSourceRecords;
                public class Check {
                    public static void main(String[] a) throws Exception {
                        Files.write(Path.of(a[2]), FitSourceRecords.append(
                            Files.readAllBytes(Path.of(a[0])), Files.readAllBytes(Path.of(a[1]))));
                    }
                }
            """)
            java_home = os.environ.get("JAVA_HOME")
            javac = str(Path(java_home) / "bin/javac") if java_home else shutil.which("javac")
            java = str(Path(java_home) / "bin/java") if java_home else shutil.which("java")
            subprocess.run([javac, "-d", str(path), str(main), str(JAVA / "export/FitSourceRecords.java"),
                            str(JAVA / "service/devices/garmin/ChecksumCalculator.java")], check=True)
            subprocess.run([java, "-cp", tmp, "Check", str(source_fit), str(source_zip), str(result)], check=True)
            extended = result.read_bytes()
            self.assertEqual(extract(extended), source.getvalue())
            standard_samples = [(int.from_bytes(row[253], endian), row[4][0])
                                for number, row, endian in records(extended) if number == 20]
            self.assertEqual(standard_samples, cadences)
            corrupted = bytearray(extended)
            corrupted[-22] ^= 255
            with self.assertRaisesRegex(ValueError, "CRC"):
                extract(bytes(corrupted))
            with self.assertRaisesRegex(ValueError, "does not contain"):
                extract(original)


if __name__ == "__main__":
    unittest.main()
