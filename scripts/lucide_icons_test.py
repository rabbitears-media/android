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


def svg(body):
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none"'
        ' stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">'
        f"{body}</svg>"
    )


def paths(xml):
    """The generated drawable's <path> elements, each as its attributes."""
    ns = "{http://schemas.android.com/apk/res/android}"
    root = ET.fromstring(xml)
    return [{k.removeprefix(ns): v for k, v in e.attrib.items()} for e in root.iter("path")]


class FilledTest(unittest.TestCase):
    LOCK = svg(
        '<rect width="18" height="11" x="3" y="11" rx="2" ry="2"/>'
        '<path d="M7 11V7a5 5 0 0 1 10 0v4"/>'
    )
    SKIP = svg(
        '<polygon points="5 4 15 12 5 20 5 4"/><line x1="19" x2="19" y1="5" y2="19"/>'
        '<polyline points="3 3 9 9"/><path d="M5 5a2 2 0 0 1 3 -1z"/>'
    )
    CONTRAST = svg('<circle cx="12" cy="12" r="10"/><path d="M12 18a6 6 0 0 0 0-12v12z"/>')

    def test_outline_form_fills_nothing(self):
        for p in paths(li.drawable(self.LOCK, "1.0.0")):
            self.assertNotIn("fillColor", p)

    def test_filled_fills_closed_shapes_and_keeps_their_stroke(self):
        body, shackle = paths(li.drawable(self.LOCK, "1.0.0", filled=True))
        self.assertEqual(body["fillColor"], "#FFFFFFFF")
        self.assertEqual(body["strokeColor"], "#FFFFFFFF")
        self.assertNotIn("fillColor", shackle)

    def test_filled_leaves_lines_polylines_and_open_paths_stroked(self):
        polygon, line, polyline, closed_path = paths(li.drawable(self.SKIP, "1.0.0", filled=True))
        self.assertIn("fillColor", polygon)
        self.assertNotIn("fillColor", line)
        self.assertNotIn("fillColor", polyline)
        self.assertIn("fillColor", closed_path)

    def test_filled_leaves_the_outline_that_encloses_another_closed_shape(self):
        circle, half = paths(li.drawable(self.CONTRAST, "1.0.0", filled=True))
        self.assertNotIn("fillColor", circle)
        self.assertIn("fillColor", half)

    def test_mirrored_flips_every_path_about_the_vertical_middle(self):
        xml = li.drawable(self.CONTRAST, "1.0.0", mirrored=True)
        group = ET.fromstring(xml).find("group")
        ns = "{http://schemas.android.com/apk/res/android}"
        self.assertEqual((group.get(ns + "pivotX"), group.get(ns + "scaleX")), ("12", "-1"))
        self.assertEqual(len(group.findall("path")), 2)
        self.assertIsNone(ET.fromstring(li.drawable(self.CONTRAST, "1.0.0")).find("group"))

    def test_entries_name_their_forms(self):
        self.assertEqual(li.parse("play"), ("play", False, False, None))
        self.assertEqual(li.parse("play:filled"), ("play", True, False, None))
        self.assertEqual(li.parse("contrast:filled:mirrored"), ("contrast", True, True, None))
        self.assertEqual(li.parse("circle:pie-35"), ("circle", False, False, 35))
        self.assertEqual(li.file_name("play"), "ic_lucide_play.xml")
        self.assertEqual(li.file_name("play:filled"), "ic_lucide_play_filled.xml")
        self.assertEqual(
            li.file_name("contrast:filled:mirrored"), "ic_lucide_contrast_filled_mirrored.xml"
        )
        self.assertEqual(li.file_name("circle:pie-5"), "ic_lucide_circle_pie_5.xml")

    def test_rejects_unknown_or_misordered_forms(self):
        for entry in (
            "play:solid",
            "contrast:mirrored:filled",
            "play:filled:filled",
            "circle:pie-0",
            "circle:pie-7",
            "circle:pie-05",
            "circle:pie-100",
            "circle:filled:pie-5",
            "circle:pie-5:pie-10",
        ):
            with self.subTest(entry), self.assertRaises(ValueError):
                li.parse(entry)


class PieTest(unittest.TestCase):
    CIRCLE = svg('<circle cx="12" cy="12" r="10"/>')

    def test_adds_a_filled_unstroked_wedge_of_the_share_left_over_the_ring(self):
        ring, wedge = paths(li.drawable(self.CIRCLE, "1.0.0", pie=25))
        self.assertEqual(ring["strokeColor"], "#FFFFFFFF")
        self.assertNotIn("fillColor", ring)
        self.assertEqual(wedge["pathData"], "M12 12 L22 12 A10 10 0 1 1 12 2 Z")
        self.assertEqual(wedge["fillColor"], "#FFFFFFFF")
        self.assertNotIn("strokeColor", wedge)
        self.assertNotIn("strokeWidth", wedge)

    def test_the_wedge_takes_the_short_arc_once_half_or_more_is_cleared(self):
        cases = {
            5: "M12 12 L15.0902 2.4894 A10 10 0 1 1 12 2 Z",
            50: "M12 12 L12 22 A10 10 0 0 1 12 2 Z",
            75: "M12 12 L2 12 A10 10 0 0 1 12 2 Z",
        }
        for step, data in cases.items():
            with self.subTest(step):
                wedge = paths(li.drawable(self.CIRCLE, "1.0.0", pie=step))[-1]
                self.assertEqual(wedge["pathData"], data)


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

    def test_a_form_is_listed_beside_its_outline_and_checked_apart(self):
        self.listing.write_text(
            json.dumps({"version": "1.0.0", "icons": ["house", "house:filled", "tv"]})
        )
        (self.drawable / "ic_lucide_house.xml").touch()
        (self.drawable / "ic_lucide_tv.xml").touch()
        self.assertEqual(
            self.problems(),
            ["missing ic_lucide_house_filled.xml for listed icon house:filled; run make icons"],
        )
        (self.drawable / "ic_lucide_house_filled.xml").touch()
        src = self.root / "src/Home.kt"
        src.parent.mkdir()
        src.write_text("R.drawable.ic_lucide_house_filled R.drawable.ic_lucide_tv")
        self.assertEqual(self.problems(unused=True), ["house is listed but unused"])

    def test_fails_on_an_unsorted_list_and_on_a_bad_form(self):
        self.listing.write_text(
            json.dumps({"version": "1.0.0", "icons": ["tv", "house:solid", "house"]})
        )
        found = self.problems()
        self.assertIn("lucide-icons.json: icons must be sorted and unique", found)
        self.assertTrue(any("house:solid" in f for f in found), found)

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
