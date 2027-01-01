#!/usr/bin/env python3
"""Metrolist Bridge 24: copy over USB with the app's one-time transfer screen."""
import argparse
import contextlib
import getpass
import hashlib
import json
from pathlib import Path
import re
import socket
import struct
import subprocess
import sys

MAX_HEADER = 65536
MAX_SONG = 2**31
MAX_COUNT = 50000


def check(ok, message):
    if not ok:
        raise ValueError(message)


def adb(*args):
    return subprocess.run(["adb", *args], check=True, timeout=20,
                          stdout=subprocess.PIPE, text=True).stdout.strip()


def devices():
    found = {}
    for line in adb("devices", "-l").splitlines():
        fields = line.split()
        if len(fields) < 2 or fields[1] != "device":
            continue
        serial = fields[0]
        if (not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", serial)
                or serial.startswith("emulator-") or "_adb-tls" in serial):
            continue
        # Windows platform-tools may omit usb: from "devices -l".
        if adb("-s", serial, "get-devpath") in ("unknown", "") and "-" in serial and serial.startswith("adb-"):
            continue
        found[serial] = next((s[6:] for s in fields if s.startswith("model:")), "Android")
    return found


def exact(conn, n):
    result = bytearray()
    while len(result) < n:
        data = conn.recv(n - len(result))
        if not data:
            raise EOFError("Device disconnected or the transfer was cancelled")
        result.extend(data)
    return bytes(result)


def header(conn):
    length, = struct.unpack(">I", exact(conn, 4))
    check(0 < length <= MAX_HEADER, "Invalid frame size")
    value = json.loads(exact(conn, length).decode("utf-8"))
    check(isinstance(value, dict), "Invalid frame")
    return value


def write_header(conn, value):
    data = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")
    check(0 < len(data) <= MAX_HEADER, "Invalid header length")
    conn.sendall(struct.pack(">I", len(data)) + data)


def expect(conn, kind):
    data = header(conn)
    check(data.get("type") == kind, "Expected " + kind)
    return data


@contextlib.contextmanager
def link(serial, code, send):
    check(re.fullmatch("[0-9]{8}", code), "Expected an eight-digit code")
    port = int(adb("-s", serial, "forward", "tcp:0", "localabstract:metrolist.bridge.move." + code))
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=10) as conn:
            conn.settimeout(190)
            write_header(conn, {"send": send, "code": code})
            yield conn
    finally:
        try:
            adb("-s", serial, "forward", "--remove", "tcp:" + str(port))
        except (OSError, subprocess.SubprocessError):
            print("Could not remove temporary forward on port", port, file=sys.stderr)


def validate_song(data):
    check(data["type"] == "song" and 0 < data["size"] <= MAX_SONG, "Invalid track")
    song = json.loads(data["song"])
    check(isinstance(song["id"], str) and 1 <= len(song["id"]) <= 256
          and not song.get("isLocal") and data["mime"].startswith("audio/"), "Invalid song metadata")
    return song


def name_for(number, song, mime):
    ext = next((ext for key, ext in [("webm", ".webm"), ("mpeg", ".mp3"), ("ogg", ".ogg"),
                                     ("flac", ".flac")] if key in mime), ".m4a")
    title = re.sub(r'[\\/:*?"<>|\x00-\x1f]', "_", song["title"])[:70].strip(" .")
    return f"{number:05d} - {title or 'Track'}{ext}"


def body(source, size, output):
    digest = hashlib.sha256()
    while size:
        block = exact(source, min(65536, size))
        output(block)
        digest.update(block)
        size -= len(block)
    check(digest.digest() == exact(source, 32), "Checksum mismatch")
    return digest.digest()


def collect(source, target=None, folder=None):
    start = expect(source, "start")
    mask, count = start["mask"], start["count"]
    check(1 <= mask <= 31 and 0 <= count <= MAX_COUNT and (mask & 16 or count == 0), "Bad selection")
    if target:
        write_header(target, start)
        print("Confirm the selection on the receiving phone.", flush=True)
        expect(target, "accept")
    else:
        check(mask == 16, "For pull select only Downloaded tracks on the sending phone")
        folder.mkdir(parents=True, exist_ok=False)
    write_header(source, {"type": "accept"})
    if mask != 16:
        data = expect(source, "profile")
        check(0 < data["size"] <= 2**30, "Invalid profile size")
        write_header(target, data)
        target.sendall(body(source, data["size"], target.sendall))
    index = []
    for n in range(1, count + 1):
        data = expect(source, "song")
        song = validate_song(data)
        if target:
            write_header(target, data)
            target.sendall(body(source, data["size"], target.sendall))
        else:
            name = name_for(n, song, data["mime"])
            with (folder / name).open("xb") as stream:
                sha = body(source, data["size"], stream.write)
            index.append({"file": name, "header": data, "sha256": sha.hex()})
        print(f"{n}/{count}", flush=True)
    expect(source, "end")
    if target:
        write_header(target, {"type": "end"})
        expect(target, "ok")
    else:
        with (folder / "index.json").open("x", encoding="utf-8") as stream:
            json.dump(index, stream, ensure_ascii=False, indent=2)
    write_header(source, {"type": "ok"})
    return count


def restore(target, folder):
    folder = folder.resolve(strict=True)
    manifest = folder / "index.json"
    check(not manifest.is_symlink() and manifest.stat().st_size <= 128 * 1024**2, "Bad index")
    index = json.loads(manifest.read_text(encoding="utf-8"))
    check(isinstance(index, list) and len(index) <= MAX_COUNT, "Bad track list")
    write_header(target, {"type": "start", "name": "Metrolist Bridge · PC", "mask": 16, "count": len(index)})
    print("Confirm the selection on the receiving phone.", flush=True)
    expect(target, "accept")
    for n, row in enumerate(index, 1):
        data = row["header"]
        name = name_for(n, validate_song(data), data["mime"])
        path = folder / name
        check(name == row["file"] and not path.is_symlink() and path.resolve().parent == folder
              and path.is_file() and path.stat().st_size == data["size"], "Invalid track file")
        write_header(target, data)
        digest = hashlib.sha256()
        with path.open("rb") as stream:
            for block in iter(lambda: stream.read(65536), b""):
                target.sendall(block)
                digest.update(block)
        check(digest.hexdigest() == row["sha256"], "Track has changed since export")
        target.sendall(digest.digest())
        print(f"{n}/{len(index)}", flush=True)
    write_header(target, {"type": "end"})
    expect(target, "ok")
    return len(index)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    cmds = parser.add_subparsers(required=True, dest="command")
    cmds.add_parser("devices", help="List authorized USB devices")
    for cmd in ("pull", "push", "copy"):
        action = cmds.add_parser(cmd)
        for role in (["source", "target"] if cmd == "copy" else ["source" if cmd == "pull" else "target"]):
            action.add_argument("--" + role, required=True, metavar="SERIAL")
            action.add_argument("--" + role + "-code" if cmd == "copy" else "--code",
                                dest=role + "_code", help="One-time code (prompted if omitted)")
        if cmd == "pull":
            action.add_argument("--out", required=True, type=Path, help="New folder for tracks and index")
        if cmd == "push":
            action.add_argument("--from", dest="folder", required=True, type=Path)
    args = parser.parse_args()
    phones = devices()
    if args.command == "devices":
        print(json.dumps(phones, ensure_ascii=False))
        return
    if args.command == "copy":
        check(args.source != args.target, "Choose two different phones")
    with contextlib.ExitStack() as stack:
        connections = {}
        for role in ("source", "target"):
            serial = getattr(args, role, None)
            if serial is not None:
                check(serial in phones, "USB device is not authorized or not connected: " + serial)
                code = getattr(args, role + "_code") or getpass.getpass(role + " code: ")
                connections[role] = stack.enter_context(link(serial, code, role == "source"))
        if args.command == "push":
            count = restore(connections["target"], args.folder)
        else:
            count = collect(**connections, folder=getattr(args, "out", None))
        print(json.dumps({"status": "ok", "tracks": count}))


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, TypeError, EOFError, KeyError, subprocess.SubprocessError) as exc:
        sys.exit("Transfer failed: " + str(exc))
