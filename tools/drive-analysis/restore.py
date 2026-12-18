#!/usr/bin/env python3
"""Reconstruct one verified database/files snapshot from a full ZIP and ordered increments."""
import argparse
import hashlib
import json
import shutil
import tempfile
from pathlib import Path, PurePosixPath
from zipfile import ZipFile

FORMAT = "Gadgetbridge-analysis-backup-v1"


def safe_relative(path):
    part = PurePosixPath(path)
    if (
        not path
        or part.is_absolute()
        or any(p in {"", ".", ".."} for p in path.split("/"))
        or "\\" in path
        or "\x00" in path
    ):
        raise ValueError("Invalid archive path")
    return Path(*part.parts)


def hash_file(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def copy_member(archive, member, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    with archive.open(member) as source, target.open("wb") as out:
        shutil.copyfileobj(source, out, length=1024 * 1024)


def restore_chain(archives, output):
    if not archives or output.exists():
        raise ValueError("Pass a full backup and a new output directory")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".gb-restore-", dir=output.parent) as work_dir:
        stage = Path(work_dir) / "snapshot"
        external = stage / "files"
        external.mkdir(parents=True)
        db = stage / "database.sqlite"
        last = None
        for index, backup in enumerate(archives):
            with ZipFile(backup) as zipfile:
                manifest = json.loads(zipfile.read("manifest.json"))
                if manifest.get("format") != FORMAT or manifest.get("blockSize") != 65536:
                    raise ValueError("Unsupported archive format")
                if index == 0:
                    if manifest["kind"] != "full" or manifest["baseId"] != manifest["id"] or manifest["parentId"] is not None:
                        raise ValueError("The first archive must be its full baseline")
                    copy_member(zipfile, "database.sqlite", db)
                else:
                    if manifest["kind"] != "delta" or manifest["parentId"] != last["id"] or manifest["baseId"] != last["baseId"]:
                        raise ValueError("Missing or out-of-order incremental archive")
                    chunk_size = manifest["blockSize"]
                    count = (manifest["dbSize"] + chunk_size - 1) // chunk_size
                    with db.open("r+b") as target:
                        for i in manifest["changedDbBlocks"]:
                            if type(i) != int or i < 0 or i >= count:
                                raise ValueError("Unexpected database block index")
                            expected = min(chunk_size, manifest["dbSize"] - i * chunk_size)
                            with zipfile.open(f"db-blocks/{i}.bin") as source:
                                blob = source.read(chunk_size + 1)
                            if len(blob) != expected or hashlib.sha256(blob).hexdigest() != manifest["dbBlocks"][i]:
                                raise ValueError("Database block integrity check failed")
                            target.seek(i * chunk_size)
                            target.write(blob)
                        target.truncate(manifest["dbSize"])

                for path in manifest["deletedFiles"]:
                    (external / safe_relative(path)).unlink(missing_ok=True)
                # A removed directory may now be replaced by a file.
                for folder in sorted((p for p in external.rglob("*") if p.is_dir()), key=lambda p: -len(p.parts)):
                    if not any(folder.iterdir()):
                        folder.rmdir()
                for path in manifest["changedFiles"]:
                    copy_member(zipfile, "files/" + path, external / safe_relative(path))
                if db.stat().st_size != manifest["dbSize"] or hash_file(db) != manifest["dbSha256"]:
                    raise ValueError("Database snapshot integrity check failed")
                if {f.relative_to(external).as_posix() for f in external.rglob("*") if f.is_file()} != set(manifest["files"]):
                    raise ValueError("External file inventory does not match")
                for path, expected in manifest["files"].items():
                    f = external / safe_relative(path)
                    if not f.is_file() or f.stat().st_size != expected["size"] or hash_file(f) != expected["sha256"]:
                        raise ValueError("External file integrity check failed")
                last = manifest
        (stage / "manifest.json").write_text(json.dumps(last, indent=2), encoding="utf-8")
        stage.rename(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archives", nargs="+", type=Path)
    parser.add_argument("-o", "--output", required=True, type=Path)
    args = parser.parse_args()
    restore_chain(args.archives, args.output)
