# CI Deconvolve for QuPath

Use the selected HCS field directly, including its acquisition metadata, instead of passing the whole plate to Python. Requires ci-deconvolve 3.1.3. [Storage guide](https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#compact-storage)

[QuPath CI catalog and documentation](https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/)

Run microscopy deconvolution from QuPath and open the result in the viewer.

CIDeconvolve is a Python/PyTorch deconvolution tool for microscopy images. This
QuPath extension provides a graphical dialog, settings management, ROI
processing, project import, and a Groovy scripting API around the Python
`ci-deconvolve` package.

The full CIDeconvolve Python project is maintained at
[Cellular-Imaging-Amsterdam-UMC/cideconvolve](https://github.com/Cellular-Imaging-Amsterdam-UMC/cideconvolve).
This repository contains the QuPath extension that calls that Python package.

## What It Does

- Runs `ci-deconvolve` on the active QuPath image.
- Supports whole-image deconvolution.
- Supports ROI deconvolution from selected annotations.
- Supports batch ROI deconvolution from all annotations with a chosen class.
- Preserves full Z and T extent for ROI exports while cropping only in XY.
- Writes OME-Zarr or OME-TIFF output.
- Preserves the source's QuPath channel colors in both export formats.
- Opens compatible output images in QuPath after processing.
- Adds multi-ROI outputs to the current QuPath project when possible.
- Logs image metadata sources, fallback values, Python output, and generated
  files.

## Requirements

- QuPath 0.7.0
- Python 3.12
- PyTorch installed in that Python environment
- `ci-deconvolve>=3.1.3`

The extension does not include Python, PyTorch, or CIDeconvolve. You install
those separately, then tell QuPath which Python executable to use.

## Install Python Package

Create or activate a Python 3.12 environment, then install CIDeconvolve from
the [Python CLI release](https://github.com/Cellular-Imaging-Amsterdam-UMC/cideconvolve/releases/tag/ci-deconvolve-v3.1.3):

```powershell
python -m pip install "https://github.com/Cellular-Imaging-Amsterdam-UMC/cideconvolve/releases/download/ci-deconvolve-v3.1.3/ci_deconvolve-3.1.3-py3-none-any.whl#sha256=49da2290ca11b6ad58da0a7379ad0a1032b176fd632dc76a4a6389c6c95d86b4"
```

Install PyTorch using the command recommended for your system at:

```text
https://pytorch.org/get-started/locally/
```

You can verify the environment from a terminal:

```powershell
python -m ci_deconvolve.cli --validate-env
```

The output should include:

```text
CIDECONVOLVE_OK
ci_deconvolve=3.1.3
```

or a newer version.

## Install The QuPath Extension

1. Download `qupath-ci-deconvolve-x.x.x.jar` from the [latest GitHub release](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-deconvolve/releases/latest).
2. Copy the downloaded jar into your QuPath extensions folder. When upgrading,
   replace the previous CI Deconvolve jar, including releases named `qupath-extension-cideconvolve-*.jar`.
3. Restart QuPath.
4. Open `Edit > Preferences > CI Deconvolve`.
5. Set `Python executable` to the `python.exe` from your Python 3.12
   environment.
6. Optional: choose whether outputs go next to the QuPath project or next to the
   original image file.
7. Run `Extensions > CI Deconvolve > Validate Python environment`.

If validation succeeds, the extension is ready to use.

## Run From The Dialog

Open an image in QuPath, then choose:

```text
Extensions > CI Deconvolve > Run deconvolution…
```

Important controls:

- `Output format`: choose OME-Zarr or OME-TIFF.
- `Create max-Z`: write a max-Z projection instead of full 3D output.
- `Region`: choose full image, selected annotations, or annotations by class.
- `Settings`: save/load reusable parameter sets in the project settings folder.
- `Microscope and image metadata`: review file values, settings and the values used. Override individual parameters or channels, or choose Override all.
- `Advanced settings`: stabilization, convergence, 2D widefield, QC, and temporary file
  options.
- `SNR mode`: `none`, `auto`, or `manual`. `SNR value` is used only for
  manual mode; `Acuity` ranges from -100 (smoother) to +100 (sharper).

For class-based ROI processing, assign a QuPath class to annotations and select
that class in the dialog.

## Output Files

By default, outputs are written to a `cidecon` folder in the QuPath project
folder. If no project is available, the extension falls back to the source image
folder or the user home folder.

Typical output names:

```text
ImageName_decon.ome.zarr
ImageName_decon.ome.tiff
ImageName_Class_001_decon.ome.zarr
```

The extension also writes useful side files when enabled:

- `ci_deconvolve_manifest.json`: run manifest.
- `*.cideconvolve.provenance.json`: ROI/source provenance for exported ROIs.
- MIP/source MIP QC files for OME-TIFF runs when QC MIPs are enabled.

## Output names
The output uses the original image name or project name with the suffix _decon. This also applies when QuPath needs a temporary OME-TIFF. ROI names keep their annotation and index suffix.

## Metadata

The extension bundles a Python header inspector (`inspect_metadata.py --inspect-metadata input.json output.json`) that runs in the configured ci-deconvolve environment. Use ci-deconvolve 3.1.3, tifffile and zarr. OME-TIFF and OME-Zarr headers provide file metadata. Other local formats use BioIO when available. Missing or unreadable headers are flagged. Check the selection before trusting a fallback, particularly with converted images and multi-series files.

Automatic uses metadata first. Prefer QuPath selects calibrated QuPath values over file spacing. Require complete metadata is available in standalone mode. In workflows, missing or inconsistent metadata produces a warning and recorded fallback values, including for previously saved strict policies. Manual overrides use the checked settings only. Supply one channel value for all channels or a comma-separated list in channel order. The PSF uses independent X and Y spacing for rectangular pixels. Each axis has its own override. Existing pixelSizeXy presets supply both values until edited. Legacy Overrule image metadata settings still select all overrides.

The same resolver prepares the preview and the command, including for crops. Resolved settings are passed explicitly to Python. The backend log therefore identifies them as user arguments. See the adjacent `*.metadata-report.json` for their original sources. Settings previews original project inputs before upstream images exist. Workflows check all routed images before the first deconvolution and also write `metadata-report.json` inside the step directory. Presets save policy and settings only.

Pixel size and Z spacing are written to output
metadata. For OME-Zarr output, the extension also reads the NGFF/CIDeconvolve
JSON metadata and applies the calibration when opening the image in QuPath.

OME-Zarr output targets NGFF v0.4 on Zarr v2 for QuPath 0.7 and OMERO-style
compatibility.

## Groovy Scripting

Open:

```text
Extensions > CI Deconvolve > Open example Groovy script
```

The example script includes comments for the available options. For automatic
output import/opening and script log output, use `runBlockingAndImport()` and
print `result.getLogs()`:

```groovy
import qupath.ext.cideconvolve.CIDeconvolve

def outputDir = buildFilePath(PROJECT_BASE_DIR, 'cidecon')
mkdirs(outputDir)

def result = CIDeconvolve.builder(getQuPath())
        .outputDirectory(outputDir)
        .omeZarr()
        .fullImage()
        .iterations(40)
        .runBlockingAndImport()

println result.getStatus()
result.getLogs().each { println it }
```

Use `.selectedObjects()` for selected annotation ROIs, or
`.annotationClass('Class name')` for all annotations with a class.

## Cancellation

The log window Cancel button requests cancellation, terminates the active Python
process tree, and removes the temporary PID file after the process exits. The
Python CLI also checks for cancellation between major processing steps.

The run-log window closes automatically when deconvolution completes successfully.
QuPath adds compatible outputs to the active project and opens the first result.
Without a project, the first compatible result opens directly.

## Troubleshooting

If validation fails, check:

- The configured Python executable is the Python from your intended environment.
- `python -m ci_deconvolve.cli --validate-env` works in a terminal.
- PyTorch is installed and can import.
- `ci-deconvolve` is version `3.1.3` or newer.

If an OME-Zarr output does not open automatically, inspect the log. QuPath 0.7
requires compatible NGFF/Zarr metadata; older Python package versions may write
layouts that QuPath cannot open directly.

Developer/build notes are in [docs/DEVELOPER.md](docs/DEVELOPER.md).

## License

This project is licensed under the MIT License. See [LICENSE](LICENSE).

## CI Workflow

CI Workflow uses the extension's processing settings and runs the step on the
complete set of images routed to it. Install the workflow extension alongside
this build to use the step. [CI Workflow](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-workflow)
