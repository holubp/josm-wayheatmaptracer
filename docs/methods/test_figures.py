"""Regressions for the public paper renderer's evidence boundary."""
import numpy as np
import pytest

import figures


def test_refusal_cannot_publish_old_geometry(tmp_path):
    scene = tmp_path / "strands"
    scene.mkdir()
    (scene / "B.csv").write_text("0,0\n1,1\n")
    (scene / "B.txt").write_text("Inference NO_ROUTE\nChoices 0\n")
    with pytest.raises(ValueError, match="no preview"):
        figures.coords(tmp_path, "strands", "B")


@pytest.mark.parametrize("points", ["0,0\n", "0,0\n1,nan\n", "0,0,0\n1,1,1\n"])
def test_invalid_coordinates_do_not_make_a_figure(tmp_path, points):
    scene = tmp_path / "bend"
    scene.mkdir()
    (scene / "input.csv").write_text(points)
    with pytest.raises(ValueError, match="finite coordinate pairs"):
        figures.coords(tmp_path, "bend", "input")


def test_available_route_loads_exported_points(tmp_path):
    scene = tmp_path / "bend"
    scene.mkdir()
    (scene / "A.csv").write_text("3,4\n5,6\n")
    (scene / "A.txt").write_text("Inference COMPLETE\nChoices 1\ncorridor-1 REVIEW_REQUIRED\n")
    np.testing.assert_array_equal(figures.coords(tmp_path, "bend", "A"), [[3, 4], [5, 6]])
