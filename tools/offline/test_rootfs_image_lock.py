import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOCK = ROOT / "tools/offline/rootfs-image.lock.json"
MANAGER = ROOT / "app/src/main/java/com/doro/terminal/shell/linux/LinuxContainerManager.kt"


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

    def test_electron_apps_and_markers_are_locked(self):
        self.assertEqual(set(self.lock["included_apps"]), {
            "code", "claude-desktop", "chromium", "chromium-common"
        })
        self.assertIn(".doro-electron-apps-v1", self.lock["markers"])
        self.assertIn("./usr/bin/code", self.lock["required_entries"])
        self.assertIn("./usr/bin/claude-desktop", self.lock["required_entries"])
        self.assertIn("./usr/bin/chromium", self.lock["required_entries"])


if __name__ == "__main__":
    unittest.main()
