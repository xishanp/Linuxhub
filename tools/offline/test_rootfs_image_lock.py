import hashlib
import json
import os
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOCK = ROOT / "tools/offline/rootfs-image.lock.json"
MANAGER = ROOT / "app/src/main/java/com/doro/terminal/shell/linux/LinuxContainerManager.kt"
IMAGE = ROOT / "app/src/main/assets/offline/rootfs-gnome-arm64.bin"


class RootfsImageLockTest(unittest.TestCase):
    def setUp(self):
        self.lock = json.loads(LOCK.read_text())
        self.manager = MANAGER.read_text()

    def test_hash_and_size_are_valid(self):
        self.assertRegex(self.lock["sha256"], r"^[0-9a-f]{64}$")
        self.assertGreater(self.lock["size"], 0)
        self.assertGreater(self.lock["uncompressed_size"], self.lock["size"])
        self.assertGreater(self.lock["archive_entries"], 0)

    def test_manager_constants_match_lock(self):
        size = re.search(r"SYSTEM_IMAGE_SIZE\s*=\s*(\d+)L", self.manager)
        digest = re.search(
            r'SYSTEM_IMAGE_SHA256\s*=\s*"([0-9a-f]{64})"', self.manager
        )
        self.assertIsNotNone(size)
        self.assertIsNotNone(digest)
        self.assertEqual(int(size.group(1)), self.lock["size"])
        self.assertEqual(digest.group(1), self.lock["sha256"])

    @unittest.skipIf(
        os.environ.get("LINUXHUB_SKIP_IGNORED_IMAGE_BYTES") == "1",
        "ignored 1.5 GiB shipping image is not checked into git",
    )
    def test_shipping_image_matches_lock(self):
        self.assertTrue(IMAGE.is_file(), f"missing {IMAGE}")
        self.assertEqual(IMAGE.stat().st_size, self.lock["size"])
        digest = hashlib.sha256()
        with IMAGE.open("rb") as handle:
            for chunk in iter(lambda: handle.read(8 * 1024 * 1024), b""):
                digest.update(chunk)
        self.assertEqual(digest.hexdigest(), self.lock["sha256"])

    def test_apt_and_husk_assets_are_required(self):
        required = set(self.lock["required_entries"])
        apt = [p for p in required if "/var/lib/apt/lists/" in p]
        self.assertEqual(len(apt), 20)
        self.assertIn("./etc/apt/sources.list", required)
        self.assertIn("./usr/bin/husk-init", required)
        self.assertIn("./usr/sbin/husk-ldconfig", required)
        self.assertEqual(self.lock["runtime_version"], "0.0.45")
        self.assertEqual(self.lock["release"], "Myth-NewYearsDay")
        self.assertEqual(self.lock["version_code"], 209)


if __name__ == "__main__":
    unittest.main()
