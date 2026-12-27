import unittest

from release_notes import release_notes


class ReleaseNotesTest(unittest.TestCase):
    def test_exact_version(self):
        log = "# 更新紀錄\n## 1.2.3-preview.1\n- 預覽\n\n## 1.2.3\n- 新增\n- 修復\n"
        self.assertEqual(release_notes("v1.2.3-preview.1", log), "- 預覽")
        self.assertEqual(release_notes("v1.2.3", log), "- 新增\n- 修復")

    def test_invalid_sections(self):
        for section in ["", "- ", "純文字", "- 更新\n## 1.2.3\n- 重複", "## 1.2.4\n- 其他"]:
            with self.subTest(section=section), self.assertRaises(ValueError):
                release_notes("v1.2.3", "## 1.2.3\n" + section)
        with self.assertRaises(ValueError):
            release_notes("v1.2.3", "## 1.2.30\n- 其他")
