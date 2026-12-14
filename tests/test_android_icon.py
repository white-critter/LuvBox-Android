"""The app's icon on the phone's home screen: the heart has to look centred, not merely be centred."""

from tests import app_data_isolation  # noqa: F401  (kept first in every test module)

import math
import re
import unittest
import xml.etree.ElementTree as ElementTree
from pathlib import Path

_ANDROID = "{http://schemas.android.com/apk/res/android}"
_FOREGROUND = (Path(__file__).resolve().parents[1] / "android" / "app" / "src" / "main" / "res"
               / "drawable" / "ic_launcher_foreground.xml")
_MIDDLE = 54.0  # the middle of the 108-unit canvas of an adaptive icon


def _outline(path_data: str, shift: float) -> list[tuple[float, float]]:
    """Points along the heart's path (M, L, C and Z only), moved down by ``shift``."""
    tokens = re.findall(r"[MLCZ]|-?\d+(?:\.\d+)?", path_data)
    points, here, start, index = [], (0.0, 0.0), (0.0, 0.0), 0

    def numbers(count):
        nonlocal index
        values = [float(value) for value in tokens[index:index + count]]
        index += count
        return [(values[i], values[i + 1]) for i in range(0, count, 2)]

    def line(a, b):
        return [(a[0] + (b[0] - a[0]) * i / 200, a[1] + (b[1] - a[1]) * i / 200) for i in range(201)]

    while index < len(tokens):
        command = tokens[index]
        index += 1
        if command == "M":
            here = start = numbers(2)[0]
        elif command == "L":
            target = numbers(2)[0]
            points += line(here, target)
            here = target
        elif command == "C":
            c1, c2, target = numbers(6)
            for i in range(201):
                t = i / 200
                points.append(tuple((1 - t) ** 3 * p0 + 3 * (1 - t) ** 2 * t * p1 + 3 * (1 - t) * t ** 2 * p2
                                    + t ** 3 * p3 for p0, p1, p2, p3 in zip(here, c1, c2, target)))
            here = target
        elif command == "Z":
            points += line(here, start)
            here = start
    return [(x, y + shift) for x, y in points]


def _heart() -> list[tuple[float, float]]:
    root = ElementTree.parse(_FOREGROUND).getroot()
    shift, path = 0.0, None
    for group in root.iter("group"):
        shift += float(group.get(_ANDROID + "translateY", "0"))
    path = next(root.iter("path")).get(_ANDROID + "pathData")
    return _outline(path, shift)


class IconTest(unittest.TestCase):
    def test_the_heart_looks_centred_on_the_home_screen(self):
        points = _heart()
        # Where the eye puts it: the middle of the line itself, weighed by its length. The two
        # round tops hold most of it, so a heart whose outline is centred still looks too high.
        length = weighted_y = 0.0
        for (x0, y0), (x1, y1) in zip(points, points[1:]):
            piece = math.hypot(x1 - x0, y1 - y0)
            length += piece
            weighted_y += piece * (y0 + y1) / 2
        seen = weighted_y / length
        top, bottom = min(y for _x, y in points), max(y for _x, y in points)

        self.assertLess(abs(seen - _MIDDLE), 2.0, f"the heart's weight sits at {seen:.1f}, the middle is {_MIDDLE}")
        # ...and it is not pushed down so far that its outline sits clearly low.
        self.assertLess(abs((top + bottom) / 2 - _MIDDLE), 2.5)

    def test_the_heart_stays_the_desktop_programs_heart(self):
        root = ElementTree.parse(_FOREGROUND).getroot()
        path = next(root.iter("path"))

        self.assertEqual(path.get(_ANDROID + "pathData"),
                         "M54,68.5 L39.5,54 C34.5,49 34.5,42 39.5,38.5 C44,35.3 50,36.5 54,41.5 "
                         "C58,36.5 64,35.3 68.5,38.5 C73.5,42 73.5,49 68.5,54 Z")
        self.assertEqual(path.get(_ANDROID + "strokeColor"), "#FF4D4F")


if __name__ == "__main__":
    unittest.main()
