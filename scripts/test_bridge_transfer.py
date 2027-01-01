"""Exercise the USB protocol without touching adb or real user data."""
import hashlib
import json
import socket
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

import bridge_transfer as bt


class TransferTest(unittest.TestCase):
    payload = bytes(range(256)) * 535

    def exchange(self, phone, pc):
        errors = []
        a, b = socket.socketpair()
        a.settimeout(4)
        b.settimeout(4)

        def run():
            with a:
                try:
                    phone(a)
                except Exception as error:
                    errors.append(error)

        worker = threading.Thread(target=run)
        worker.start()
        with b:
            result = pc(b)
        worker.join()
        if errors:
            raise errors[0]
        return result

    def send(self, stream, mask=16, broken=False):
        bt.write_header(stream, dict(type="start", name="Test", mask=mask, count=1))
        bt.expect(stream, "accept")
        if mask != 16:
            bt.write_header(stream, dict(type="profile", size=3))
            stream.sendall(b"abc" + hashlib.sha256(b"abc").digest())
        song = json.dumps({"title": "../../<>|track", "id": "1"})
        bt.write_header(stream, dict(type="song", size=len(self.payload), song=song, mime="audio/webm"))
        stream.sendall(self.payload + (bytes(32) if broken else hashlib.sha256(self.payload).digest()))
        bt.write_header(stream, dict(type="end"))
        bt.expect(stream, "ok")

    def receive(self, stream):
        start = bt.expect(stream, "start")
        bt.write_header(stream, {"type": "accept"})
        if start["mask"] != 16:
            bt.expect(stream, "profile")
            self.assertEqual(bt.body(stream, 3, lambda _: None), hashlib.sha256(b"abc").digest())
        data = bt.expect(stream, "song")
        self.assertEqual(bt.body(stream, data["size"], lambda _: None), hashlib.sha256(self.payload).digest())
        bt.expect(stream, "end")
        bt.write_header(stream, {"type": "ok"})

    def test_pull_push(self):
        with tempfile.TemporaryDirectory() as parent:
            folder = Path(parent) / "new"
            self.assertEqual(self.exchange(self.send, lambda s: bt.collect(s, folder=folder)), 1)
            self.assertEqual(next(folder.glob("*.webm")).read_bytes(), self.payload)
            self.assertEqual(self.exchange(self.receive, lambda s: bt.restore(s, folder)), 1)
            with self.assertRaises(FileExistsError):
                self.exchange(self.send, lambda s: bt.collect(s, folder=folder))
            index = folder / "index.json"
            manifests = json.loads(index.read_text())
            manifests[0]["file"] = "../outside"
            index.write_text(json.dumps(manifests))
            with self.assertRaises(ValueError):
                self.exchange(self.receive, lambda s: bt.restore(s, folder))

    def test_copy(self):
        self.assertEqual(self.exchange(lambda s: self.send(s, mask=31),
                         lambda old: self.exchange(self.receive, lambda new: bt.collect(old, new))), 1)

    def test_broken(self):
        with tempfile.TemporaryDirectory() as parent:
            folder = Path(parent) / "new"
            with self.assertRaises(ValueError):
                self.exchange(lambda s: self.send(s, broken=True), lambda s: bt.collect(s, folder=folder))
            self.assertFalse((folder / "index.json").exists())

    def test_profile_refused_for_pc(self):
        with tempfile.TemporaryDirectory() as parent:
            folder = Path(parent) / "new"
            with self.assertRaises(ValueError):
                self.exchange(lambda s: self.send(s, mask=31), lambda s: bt.collect(s, folder=folder))
            self.assertFalse(folder.exists())

    def test_usb(self):
        with patch.object(bt, "adb", side_effect=[
            "List of devices attached\nabc123 device model:S25\nemulator-5554 device\n"
            "192.168.1.2:5555 device\nadb-xyz._adb-tls-connect._tcp device\nother unauthorized",
            "usb:123"]):
            self.assertEqual(bt.devices(), {"abc123": "S25"})


if __name__ == "__main__":
    unittest.main()
