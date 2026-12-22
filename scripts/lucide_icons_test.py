"""lucide_icons.py's element conversion and its check rules."""

import json
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

import lucide_icons as li


class PathDataTest(unittest.TestCase):
    def test_converts_shapes_to_the_same_outline(self):
        cases = {
            '<circle cx="12" cy="11" r="4"/>': "M8,11 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0",
            '<rect x="15" y="9" width="7" height="12" rx="2"/>': (
                "M17,9 h3 a2,2 0 0,1 2,2 v8 a2,2 0 0,1 -2,2 h-3 a2,2 0 0,1 -2,-2 v-8"
                " a2,2 0 0,1 2,-2 Z"
            ),
            '<rect x="2" y="3" width="20" height="14"/>': "M2,3 h20 v14 h-20 Z",
            '<line x1="2" y1="3" x2="20" y2="21"/>': "M2,3 L20,21",
            '<polygon points="6 3 20 12 6 21"/>': "M6,3 L20,12 L6,21 Z",
        }
        for svg, path in cases.items():
            with self.subTest(svg):
                self.assertEqual(li.path_data(ET.fromstring(svg)), path)


class CheckTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.drawable = self.root / "res/drawable"
        self.drawable.mkdir(parents=True)
        self.listing = self.root / "lucide-icons.json"
        self.listing.write_text(json.dumps({"version": "1.0.0", "icons": ["house", "tv"]}))
        (self.drawable / "ic_back.xml").touch()

    def problems(self, unused=False):
        return li.problems(self.listing, self.drawable, [self.root / "src"], unused)

    def test_passes_when_output_matches_the_list(self):
        (self.drawable / "ic_lucide_house.xml").touch()
        (self.drawable / "ic_lucide_tv.xml").touch()
        self.assertEqual(self.problems(), [])

    def test_fails_on_missing_and_extra_output(self):
        (self.drawable / "ic_lucide_house.xml").touch()
        (self.drawable / "ic_lucide_wrench.xml").touch()
        self.assertEqual(
            self.problems(),
            [
                "missing ic_lucide_tv.xml for listed icon tv; run make icons",
                "ic_lucide_wrench.xml is not in the list; run make icons",
            ],
        )

    def test_unused_rule_is_off_by_default(self):
        (self.drawable / "ic_lucide_house.xml").touch()
        (self.drawable / "ic_lucide_tv.xml").touch()
        src = self.root / "src/Home.kt"
        src.parent.mkdir()
        src.write_text("Icon(painterResource(R.drawable.ic_lucide_house), null)")
        self.assertEqual(self.problems(), [])
        self.assertEqual(self.problems(unused=True), ["tv is listed but unused"])


if __name__ == "__main__":
    unittest.main()
