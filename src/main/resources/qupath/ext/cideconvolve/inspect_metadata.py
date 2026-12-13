"""Inspect input headers without loading the image array or applying PSF defaults."""
import json
import math
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

from importlib.util import find_spec
import runpy

# Import only the backend's pure-Python helpers, avoiding GPU initialization.
helpers = runpy.run_path(str(Path(find_spec("core").origin).with_name("_meta_helpers.py")))
_apply_map_metadata = helpers["_apply_map_metadata"]
_calculate_pinhole_airy_units = helpers["_calculate_pinhole_airy_units"]


def length(value, unit, nm=False):
    if value is None:
        return None
    scale = {"nm": .001, "um": 1, "mm": 1000, "m": 1e6, "pm": 1e-6}
    unit = (unit or ("nm" if nm else "um")).replace("µ", "u").replace("μ", "u")
    if unit not in scale:
        raise ValueError(f"Unknown length unit {unit}")
    return float(value) * scale[unit] * (1000 if nm else 1)


def inspect(item):
    path = Path(item["path"]) if item.get("path") else None
    values, sources, warnings = {}, {}, []
    def put(key, value, source):
        if value is not None and value != "":
            if isinstance(value, float) and not math.isfinite(value):
                raise ValueError(f"Invalid {key}")
            values[key], sources[key] = str(value), source

    xml = None
    series_index = None
    if path and path.is_dir() and (path.name.lower().endswith(".zarr") or (path/".zattrs").is_file()):
        import zarr
        attrs = dict(zarr.open_group(str(path), mode="r").attrs)
        attrs = attrs.get("ome", attrs)
        scales = attrs.get("multiscales", [])
        if scales:
            ms = scales[0]
            dataset = ms["datasets"][0]
            for t in dataset.get("coordinateTransformations", []):
                if t.get("type") == "scale":
                    for axis, value in zip(ms.get("axes", []), t["scale"]):
                        if isinstance(axis, dict) and axis.get("name") in ("x", "y", "z") and axis.get("unit"):
                            unit = {"micrometer":"um", "nanometer":"nm", "millimeter":"mm", "meter":"m"}.get(axis["unit"], axis["unit"])
                            put("pixel_size_" + axis["name"], length(value, unit), "NGFF · level 0 scale")
        side = path / "OME" / "METADATA.ome.xml"
        if item.get("fieldXml"):
            xml = item["fieldXml"]
        elif side.exists():
            xml = side.read_bytes()
        elif not path.name.lower().endswith(".zarr"):
            for plate in path.parents:
                if not plate.name.lower().endswith(".zarr"):
                    continue
                index = plate / "OME" / ".zattrs"
                if index.is_file():
                    series = json.loads(index.read_text(encoding="utf-8")).get("series", [])
                    key = path.relative_to(plate).as_posix()
                    if series.count(key) == 1:
                        series_index = series.index(key)
                        xml = (index.parent / "METADATA.ome.xml").read_bytes()
                break
    elif path and path.is_file():
        if path.suffix.lower() in (".tif", ".tiff"):
            import tifffile
            with tifffile.TiffFile(path) as tif:
                xml = tif.ome_metadata
            for suffix in (".ome.tiff", ".ome.tif"):
                if path.name.endswith(suffix):
                    side = path.with_name(path.name[:-len(suffix)] + ".ome")
                    if side.is_file():
                        xml = side.read_bytes()
        else:
            from bioio import BioImage
            xml = BioImage(str(path)).ome_metadata.to_xml()
    if xml:
        root = ET.fromstring(xml)
        images = root.findall("{*}Image")
        if series_index is not None:
            if len(images) != len(series):
                raise ValueError("Plate OME series count differs from the field index")
            images = [images[series_index]]
        if len(images) != 1:
            raise ValueError("Multiple or unknown image series. Select a single-series input.")
        im = images[0]
        pixels = im.find("{*}Pixels")
        settings = im.find("{*}ObjectiveSettings")
        obj = root.findall(".//{*}Objective")
        objective = next((o for o in obj if settings is not None and o.get("ID") == settings.get("ID")), obj[0] if len(obj) == 1 else None)
        if objective is not None:
            put("na", objective.get("LensNA"), "OME · Objective LensNA")
        if settings is not None:
            put("refractive_index", settings.get("RefractiveIndex"), "OME · ObjectiveSettings")
        for axis in "XYZ":
            k = "PhysicalSize" + axis
            put("pixel_size_" + axis.lower(), length(pixels.get(k), pixels.get(k + "Unit")), "OME · " + k)
        channels = pixels.findall("{*}Channel")
        modes = set()
        meta = {"channels":[{} for _ in channels]}
        refs = {ref.get("ID") for ref in im.findall(".//{*}AnnotationRef")}
        _apply_map_metadata(meta, {el.get("K"): el.text for annotation in root.findall(".//{*}MapAnnotation")
                                  if series_index is None or annotation.get("ID") in refs
                                  for el in annotation.findall("{*}Value/{*}M") if el.get("K") and el.text})
        for key in ("sample_refractive_index", "refractive_index", "na", "microscope_type"):
            put(key, meta.get(key), "OME · MapAnnotation")
        for i, ch in enumerate(channels):
            mode = ch.get("AcquisitionMode","").lower()
            if "confocal" in mode:
                modes.add("confocal")
            elif "widefield" in mode:
                modes.add("widefield")
            for key, field in (("excitation_wavelength","ExcitationWavelength"),("emission_wavelength","EmissionWavelength")):
                put(f"{key}:{i}", length(ch.get(field), ch.get(field+"Unit"), True), "OME · " + field)
            airy = meta["channels"][i].get("pinhole_airy_units")
            if airy is not None:
                put(f"pinhole_airy_units:{i}", airy, "OME · MapAnnotation")
            elif ch.get("PinholeSize"):
                au = _calculate_pinhole_airy_units(ch.get("PinholeSize"), ch.get("PinholeSizeUnit","µm"),
                        values.get(f"emission_wavelength:{i}"), values.get("na"),
                        objective.get("NominalMagnification") if objective is not None else None)
                put(f"pinhole_airy_units:{i}", au, "OME · PinholeSize converted to Airy units")
                if au is None:
                    warnings.append(f"Channel {i+1}: cannot convert pinhole to Airy units.")
        if len(modes)==1:
            put("microscope_type", modes.pop(), "OME · AcquisitionMode")
        elif len(modes)>1:
            warnings.append("Mixed acquisition modes. Choose a microscope explicitly.")
    return dict(values=values, sources=sources, warnings=warnings)


if __name__ == "__main__":
    if len(sys.argv) != 4 or sys.argv[1] != "--inspect-metadata":
        raise SystemExit("Use --inspect-metadata input.json output.json")
    results = []
    for item in json.loads(Path(sys.argv[2]).read_text(encoding="utf-8")):
        try:
            results.append(inspect(item))
        except Exception as exc:
            results.append(dict(values={}, sources={}, warnings=["Header unavailable: " + str(exc)]))
    Path(sys.argv[3]).write_text(json.dumps(results), encoding="utf-8")
