#!/usr/bin/env python3
from __future__ import annotations

import unittest
from pathlib import Path

from tools.offline import build_vendor_apps as vendor


class AppRootsTest(unittest.TestCase):
    def test_desktop_manifest_is_the_vendor_application_source(self):
        roots = vendor.read_app_roots()
        self.assertEqual(38, len(roots))
        self.assertEqual(len(roots), len(set(roots)))
        for package in (
            "libreoffice",
            "evince",
            "rhythmbox",
            "totem",
            "shotwell",
            "gnome-disk-utility",
            "gnome-system-monitor",
            "file-roller",
        ):
            self.assertIn(package, roots)


class VendorMetadataTest(unittest.TestCase):
    def test_electron_and_thunderbird_are_real_offline_debs(self):
        packages = {
            "code_1.149.0-1796167586_arm64.deb": "code",
            "claude-desktop_18.35363.2_arm64.deb": "claude-desktop",
            "chromium_150.0.7871.100-1~deb12u1_arm64.deb": "chromium",
            "thunderbird_140.7.1+build1-0ubuntu0.22.04.1_arm64.deb": "thunderbird",
        }
        for filename, expected in packages.items():
            path = vendor.find_vendor_input(filename)
            self.assertEqual(expected, vendor.deb_control(path)["Package"])

    def test_manifest_has_no_apt_or_dpkg_install_script(self):
        script = vendor.INSTALL_SCRIPT.read_text(encoding="utf-8")
        self.assertIn('dpkg-deb --fsys-tarfile "$deb"', script)
        self.assertIn("--keep-directory-symlink", script)
        self.assertIn("/etc/ca-certificates.conf", script)
        self.assertIn("update-ca-certificates --fresh", script)
        self.assertNotIn("apt-get", script)
        self.assertNotIn("dpkg -i", script)
        self.assertNotIn("dpkg --configure", script)

    def test_application_tasks_are_one_visible_group_per_app(self):
        tasks = vendor.TASKS.read_text(encoding="utf-8").splitlines()
        dependencies = vendor.DEPENDENCIES.read_text(encoding="utf-8").splitlines()
        self.assertEqual(37, len(tasks))
        self.assertEqual(319, len(dependencies))
        self.assertTrue(any(line.startswith("libreoffice\tLibreOffice\t") for line in tasks))
        self.assertTrue(any(line.startswith("code\tVisual Studio Code\t") for line in tasks))
        self.assertTrue(any(line.startswith("claude-desktop\tClaude Desktop\t") for line in tasks))
        self.assertTrue(any(line.startswith("chromium\tChromium\t") for line in tasks))
        self.assertTrue(any(line.startswith("thunderbird\tThunderbird\t") for line in tasks))


if __name__ == "__main__":
    unittest.main()
