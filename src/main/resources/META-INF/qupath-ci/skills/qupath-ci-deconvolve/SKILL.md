---
name: qupath-ci-deconvolve
description: Run calibrated microscopy deconvolution through QuPath and the ci-deconvolve Python runtime.
---

# Deconvolve

Use Python ci-deconvolve 3.1.3 or later. Set pixelSizeX and pixelSizeY independently in µm. For an explicit override add pixel_size_x or pixel_size_y separately. Older pixelSizeXy settings supply both axes. The output uses the source image name with the _decon suffix.

Metadata is resolved per image before processing. For workflows use `metadataPolicy` values `Automatic` or `Manual overrides`. Previously saved strict policies run as Automatic and record fallback warnings. The latter reads `metadataOverrides`, e.g. ["na","emission_wavelength:1"] for NA and the second channel's emission. Use `calibrationSource` = `Prefer file` or `Prefer QuPath`. Supply wavelengths in nm, sizes in µm and pinhole in Airy units. Never reuse a previous image's detected metadata as manual settings without a user request. Inspect metadata-report.json for fallback values, conflicts and errors.

Use a `DECONVOLVE` step before generating objects. Configure iterations, microscope type, optics, dimensional options and device in the native Deconvolve window. The workflow runs on whole images and assigns the destination folder. Use linked image outputs for the following step.

## Reference

https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/extensions.html#deconvolve

- DECONVOLVE (IMAGES → IMAGES) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-deconvolve
