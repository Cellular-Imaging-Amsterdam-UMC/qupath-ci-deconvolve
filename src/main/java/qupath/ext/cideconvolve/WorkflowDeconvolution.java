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
    public static String previewMetadata(List<ProjectImageEntry<BufferedImage>> images, JsonObject settings) throws Exception {
        var options = workflowSettings(settings);
        BooleanSupplier cancel = Thread.currentThread()::isInterrupted;
        var reports = MetadataPlan.inspect(MetadataPlan.python(), MetadataPlan.inputs(images, cancel), cancel)
                .stream().map(img -> MetadataPlan.forRun(img, options)).toList();
        long invalid = reports.stream().filter(r -> !r.errors().isEmpty()).count();
        long review = reports.stream().filter(MetadataPlan.Report::review).count();
        if (invalid > 0) return invalid + " invalid · check metadata";
        long fallback = reports.stream().filter(r -> r.count("Fallback") > 0).count();
        return fallback > 0 ? fallback + " of " + images.size() + " using fallbacks"
                : review > 0 ? "Review metadata · " + review : "Metadata ready · " + images.size();
    }

    public static JsonObject configure(QuPathGUI gui, ImageData<BufferedImage> image, JsonObject old) {
        return configure(gui, gui.getStage(), image, old);
    }

    public static JsonObject configure(QuPathGUI gui, javafx.stage.Window owner,
                                       ImageData<BufferedImage> image, JsonObject old) {
        return configureInputs(gui,owner,image,old,List.of(),image==null);
    }

    public static JsonObject configureInputs(QuPathGUI gui, javafx.stage.Window owner,
            ImageData<BufferedImage> image, JsonObject old, List<ProjectImageEntry<BufferedImage>> entries, boolean pending) {
        var gson = new Gson();
        var directory = gui.getProject().getPath().getParent();
        var dialog = new CIDeconvolveRunDialog(gui, directory, directory.resolve("ci-workflows/deconvolve-settings"));
        dialog.metadataInputs(() -> {
            if (!entries.isEmpty()) return MetadataPlan.inputs(entries, Thread.currentThread()::isInterrupted);
            if (image == null) return List.of();
            return List.of(MetadataPlan.input(image.getServer().getMetadata().getName(), image));
        },pending);
        dialog.forWorkflow(old.isEmpty() ? CIDeconvolve.defaultParameters() : workflowSettings(old));
        return dialog.show(owner).map(request -> gson.toJsonTree(request.getParameters()).getAsJsonObject()).orElse(null);
    }

    public static List<ProjectImageEntry<BufferedImage>> run(QuPathGUI gui, Project<BufferedImage> project,
            List<ProjectImageEntry<BufferedImage>> images, JsonObject config, Path folder,
            BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        if (config.isEmpty()) throw new IllegalArgumentException("Configure the deconvolution step before running.");
        var options = workflowSettings(config);
        options.setOutputFormat(CIDeconvolveParameters.FORMAT_OME_ZARR);
        options.setRoiMode(CIDeconvolveParameters.ROI_FULL_IMAGE);
        options.normalize();
        var command = new CIDeconvolveCommand(gui);
        var results = new ArrayList<ProjectImageEntry<BufferedImage>>();
        progress.accept(0.0, "Checking metadata for " + images.size() + " images");
        var inputs = MetadataPlan.inputs(images, cancelled);
        List<MetadataPlan.Image> inspected;
        try {
            inspected = MetadataPlan.inspect(MetadataPlan.python(), inputs, cancelled);
        } catch (java.io.IOException | JsonParseException e) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var missing = new MetadataPlan.Header(Map.of(),Map.of(),List.of("Inspection unavailable: "+e.getMessage()));
            inspected = inputs.stream().map(input -> new MetadataPlan.Image(input.withoutXml(),missing)).toList();
        }
        var plans = inspected.stream().map(img->MetadataPlan.forRun(img,options)).toList();
        java.nio.file.Files.createDirectories(folder);
        java.nio.file.Files.writeString(folder.resolve("metadata-report.json"), MetadataPlan.JSON.toJson(plans));
        long fallbacks=plans.stream().filter(r->r.count("Fallback")>0).count();
        progress.accept(0.0, images.size()+" checked · "+fallbacks+" using fallbacks");
        for (int i = 0; i < images.size(); i++) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var entry = images.get(i);
            var data = entry.readImageData();
            progress.accept((double)i/images.size(), entry.getImageName() + " · Deconvolving");
            try (var server = data.getServer()) {
                results.addAll(command.runWorkflowImage(project, data, options, folder.resolve(Integer.toString(i + 1)),
                        cancelled, plans.get(i)));
            }
            progress.accept((double)(i+1)/images.size(), entry.getImageName() + " · Saved");
        }
        return List.copyOf(results);
    }

    private static CIDeconvolveParameters workflowSettings(JsonObject config) {
        var settings = new Gson().fromJson(config, CIDeconvolveParameters.class);
        // A strict preset is meaningful only for an interactive, single-image run.
        if (MetadataPlan.STRICT.equals(settings.metadataPolicy)) settings.metadataPolicy=MetadataPlan.AUTO;
        return settings;
    }

    private WorkflowDeconvolution() {}
}
