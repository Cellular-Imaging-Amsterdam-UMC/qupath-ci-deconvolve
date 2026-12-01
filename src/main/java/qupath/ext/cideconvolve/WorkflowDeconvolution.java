package qupath.ext.cideconvolve;

import com.google.gson.*;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.*;

public final class WorkflowDeconvolution {
    public static JsonObject configure(QuPathGUI gui, ImageData<BufferedImage> image, JsonObject old) {
        return configure(gui, gui.getStage(), image, old);
    }

    public static JsonObject configure(QuPathGUI gui, javafx.stage.Window owner,
                                       ImageData<BufferedImage> image, JsonObject old) {
        var gson = new Gson();
        var directory = gui.getProject().getPath().getParent();
        var dialog = new CIDeconvolveRunDialog(gui, directory, directory.resolve("ci-workflows/deconvolve-settings"));
        dialog.forWorkflow(old.isEmpty() ? CIDeconvolve.defaultParameters() : gson.fromJson(old, CIDeconvolveParameters.class));
        return dialog.show(owner).map(request -> gson.toJsonTree(request.getParameters()).getAsJsonObject()).orElse(null);
    }

    public static List<ProjectImageEntry<BufferedImage>> run(QuPathGUI gui, Project<BufferedImage> project,
            List<ProjectImageEntry<BufferedImage>> images, JsonObject config, Path folder,
            BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        if (config.isEmpty()) throw new IllegalArgumentException("Configure the deconvolution step before running.");
        var options = new Gson().fromJson(config, CIDeconvolveParameters.class);
        options.setOutputFormat(CIDeconvolveParameters.FORMAT_OME_ZARR);
        options.setRoiMode(CIDeconvolveParameters.ROI_FULL_IMAGE);
        options.normalize();
        var command = new CIDeconvolveCommand(gui);
        var results = new ArrayList<ProjectImageEntry<BufferedImage>>();
        for (int i = 0; i < images.size(); i++) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var entry = images.get(i);
            var data = entry.readImageData();
            progress.accept((double)i/images.size(), entry.getImageName() + " · Deconvolving");
            try (var server = data.getServer()) {
                results.addAll(command.runWorkflowImage(project, data, options, folder.resolve(Integer.toString(i + 1)),
                        cancelled));
            }
            progress.accept((double)(i+1)/images.size(), entry.getImageName() + " · Saved");
        }
        return List.copyOf(results);
    }

    private WorkflowDeconvolution() {}
}
