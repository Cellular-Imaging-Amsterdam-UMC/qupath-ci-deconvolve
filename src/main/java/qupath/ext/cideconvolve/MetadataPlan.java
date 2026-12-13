package qupath.ext.cideconvolve;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import qupath.lib.images.ImageData;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/** Shared by preview, project preflight and launch. Only the policy is stored in a preset. */
final class MetadataPlan {
    static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    static final String AUTO = "Automatic", STRICT = "Require complete metadata", MANUAL = "Manual overrides";
    static final String FILE = "Prefer file", QP = "Prefer QuPath";
    static final List<String> KEYS = List.of("microscope_type","na","refractive_index","sample_refractive_index",
            "pixel_size_x","pixel_size_y","pixel_size_z","excitation_wavelength","emission_wavelength","pinhole_airy_units");
    static final List<String> LABELS = List.of("Microscope","Numerical aperture","Immersion RI","Sample RI",
            "Pixel X (µm)","Pixel Y (µm)","Z spacing (µm)","Excitation (nm)","Emission (nm)","Pinhole (Airy)");
    record Input(String name, String path, int planes, List<String> channels, Map<String,String> calibration, String fieldXml) {
        Input(String name, String path, int planes, List<String> channels, Map<String,String> calibration) {
            this(name,path,planes,channels,calibration,null);
        }
        Input withoutXml() { return new Input(name,path,planes,channels,calibration); }
    }
    record Header(Map<String,String> values, Map<String,String> sources, List<String> warnings) {}
    record Image(Input input, Header header) {}
    record Row(String key, String image, String qupath, String setting, String used, String source, String origin) {}
    record Report(Input input, List<Row> rows, List<String> warnings, List<String> errors) {
        long count(String source) { return rows.stream().filter(r -> r.source.equals(source)).count(); }
        boolean review() { return count("Fallback") > 0 || !warnings.isEmpty(); }
        void requireValid() {
            if (!errors.isEmpty()) throw new IllegalArgumentException(input.name + " · " + String.join(" · ", errors));
        }
        String joined(String key) {
            return rows.stream().filter(r -> r.key.equals(key) || r.key.startsWith(key + ":"))
                    .map(r -> r.used == null ? r.setting : r.used).collect(Collectors.joining(","));
        }
        CIDeconvolveParameters effective(CIDeconvolveParameters source) {
            requireValid();
            var out = JSON.fromJson(JSON.toJson(source), CIDeconvolveParameters.class);
            out.setOverruleMetadata(true);
            out.setMicroscopeType(joined("microscope_type"));
            out.setNa(Double.parseDouble(joined("na")));
            out.setRefractiveIndex(Double.parseDouble(joined("refractive_index")));
            out.setSampleRi(Double.parseDouble(joined("sample_refractive_index")));
            out.setPixelSizeX(Double.parseDouble(joined("pixel_size_x")));
            out.setPixelSizeY(Double.parseDouble(joined("pixel_size_y")));
            out.setPixelSizeZ(Double.parseDouble(joined("pixel_size_z")));
            out.setExcitationWavelength(joined("excitation_wavelength"));
            out.setEmissionWavelength(joined("emission_wavelength"));
            out.setPinholeAiry(joined("pinhole_airy_units"));
            return out;
        }
    }

    static Input input(String name, ImageData<BufferedImage> data) {
        return input(name, data.getServer());
    }

    static Input input(String name, qupath.lib.images.servers.ImageServer<BufferedImage> server) {
        var cal = server.getPixelCalibration();
        var sizes = new LinkedHashMap<String,String>();
        if (cal.hasPixelSizeMicrons()) {
            sizes.put("pixel_size_x", Double.toString(cal.getPixelWidthMicrons()));
            sizes.put("pixel_size_y", Double.toString(cal.getPixelHeightMicrons()));
        }
        if (Double.isFinite(cal.getZSpacingMicrons())) sizes.put("pixel_size_z", Double.toString(cal.getZSpacingMicrons()));
        String path = null;
        var uris = server.getURIs();
        if (uris.size() == 1) {
            var uri = uris.iterator().next();
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                try { path = Path.of(uri).toString(); } catch (IllegalArgumentException ignored) {}
            }
        }
        var field = hcsField(server);
        String fieldXml = null;
        if (field != null) {
            path = field.toString();
            try {
                var bridge = server.getClass().getClassLoader().loadClass("qupath.ext.cihcs.HcsServerBuilder");
                fieldXml = (String)bridge.getMethod("acquisitionXml",qupath.lib.images.servers.ImageServer.class).invoke(null,server);
            } catch (ReflectiveOperationException ignored) { /* Older HCS versions still supply a field path. */ }
        }
        return new Input(name, path, server.nZSlices(), server.getMetadata().getChannels().stream()
                .map(c -> c.getName()).toList(), sizes,fieldXml);
    }

    static Path hcsField(qupath.lib.images.servers.ImageServer<?> server) {
        if (!"CI HCS".equals(server.getServerType()) || server.getURIs().size()!=1) return null;
        try {
            var root=Path.of(server.getURIs().iterator().next()).toRealPath();
            var field=Path.of(java.net.URI.create(server.getPath())).toRealPath();
            if (!field.equals(root) && field.startsWith(root) && Files.isRegularFile(field.resolve(".zattrs"))) return field;
        } catch (IllegalArgumentException | IOException ignored) { }
        return null;
    }

    static List<Input> inputs(List<ProjectImageEntry<BufferedImage>> entries, BooleanSupplier cancel) throws Exception {
        var result = new ArrayList<Input>();
        for (var entry : entries) {
            if (cancel.getAsBoolean()) throw new CancellationException();
            var data = entry.readImageData();
            try (var server = data.getServer()) { result.add(input(entry.getImageName(), data)); }
        }
        return result;
    }

    static Path python() throws IOException {
        String exe = CIDeconvolvePrefs.pythonPathProperty().get();
        if (exe == null || exe.isBlank()) exe = System.getenv("QUPATH_FULL_PYTHON");
        if (exe == null || !Files.isRegularFile(Path.of(exe))) throw new IOException("Set the CI Deconvolve Python executable.");
        return Path.of(exe);
    }

    static List<Image> inspect(Path python, List<Input> inputs, BooleanSupplier cancel) throws Exception {
        if (inputs.isEmpty()) return List.of();
        var dir = Files.createTempDirectory("ci-headers-");
        try {
            var script = dir.resolve("inspect_metadata.py");
            try (var stream = MetadataPlan.class.getResourceAsStream("inspect_metadata.py")) {
                Files.copy(Objects.requireNonNull(stream), script);
            }
            Files.writeString(dir.resolve("input.json"), JSON.toJson(inputs));
            var log = dir.resolve("log.txt");
            var builder = new ProcessBuilder(python.toString(), "-X", "utf8", script.toString(),
                    "--inspect-metadata", "input.json", "output.json").directory(dir.toFile())
                    .redirectErrorStream(true).redirectOutput(log.toFile());
            var process = builder.start();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(45L + 10L * inputs.size());
            try {
                while (!process.waitFor(150, TimeUnit.MILLISECONDS)) {
                    if (cancel.getAsBoolean()) throw new CancellationException();
                    if (System.nanoTime() > until) throw new IOException("Timed out reading image headers.");
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
            if (process.exitValue()!=0) throw new IOException("Metadata inspection failed: " + Files.readString(log).strip());
            var headers = JSON.fromJson(Files.readString(dir.resolve("output.json")), Header[].class);
            if (headers.length != inputs.size()) throw new IOException("Missing image metadata response.");
            var result = new ArrayList<Image>();
            for (int i=0; i<inputs.size(); i++) result.add(new Image(inputs.get(i).withoutXml(), headers[i]));
            return result;
        } finally {
            try (var paths = Files.list(dir)) {
                for (var path : paths.toList()) Files.deleteIfExists(path);
            }
            Files.deleteIfExists(dir);
        }
    }

    static String setting(CIDeconvolveParameters p, int index) {
        return switch (index) {
            case 0 -> p.getMicroscopeType();
            case 1 -> Double.toString(p.getNa());
            case 2 -> Double.toString(p.getRefractiveIndex());
            case 3 -> Double.toString(p.getSampleRi());
            case 4 -> Double.toString(p.getPixelSizeX());
            case 5 -> Double.toString(p.getPixelSizeY());
            case 6 -> Double.toString(p.getPixelSizeZ());
            case 7 -> p.getExcitationWavelength();
            case 8 -> p.getEmissionWavelength();
            default -> p.getPinholeAiry();
        };
    }

    static double number(String value) {
        try { return Double.parseDouble(value); } catch (RuntimeException e) { return Double.NaN; }
    }
    static boolean different(String a, String b) {
        return Math.abs(number(a)-number(b)) > 1e-5 * Math.max(number(a),number(b));
    }
    static Report forRun(Image image, CIDeconvolveParameters p) {
        return resolve(image,p,true);
    }

    static Report resolve(Image image, CIDeconvolveParameters p) {
        return resolve(image,p,false);
    }

    private static Report resolve(Image image, CIDeconvolveParameters p, boolean workflow) {
        var defaults = new CIDeconvolveParameters();
        var rows = new ArrayList<Row>();
        var errors = new LinkedHashSet<String>();
        var warnings = new LinkedHashSet<>(image.header.warnings);
        int n = image.input.channels.size();
        boolean manual = MANUAL.equals(p.metadataPolicy);
        boolean strict = !workflow && STRICT.equals(p.metadataPolicy);
        for (int k=0;k<KEYS.size();k++) {
            var key = KEYS.get(k);
            var label = LABELS.get(k);
            var fields = setting(p,k).strip().split("\\s*[,;]\\s*", -1);
            boolean skip = k==6 && image.input.planes==1 || k==9 && "widefield".equals(rows.getFirst().used);
            if (!skip && k>=7 && fields.length!=1 && fields.length!=n) {
                if (workflow) warnings.add(label + " · channel count differs. Extra values ignored, missing entries use the last setting.");
                else errors.add(label + " · enter one value or " + n + " channel values");
            }
            for (int c=0;c<(k>=7?n:1);c++) {
                String id = k>=7 ? key+":"+c : key;
                String field = fields[Math.min(c,fields.length-1)];
                String raw = image.header.values.get(id), qp = image.input.calibration.get(id);
                boolean override = p.isOverruleMetadata() || manual && p.metadataOverrides != null
                        && (p.metadataOverrides.contains(key) || p.metadataOverrides.contains(id));
                boolean calibrated = qp!=null && (raw==null || QP.equals(p.calibrationSource));
                String used = override ? field : calibrated ? qp : raw!=null ? raw : field;
                String source = override ? "Manual" : calibrated ? "QuPath" : raw!=null ? "Image" : "Fallback";
                if (!skip && different(raw,qp)) warnings.add(label + " differs between the file and QuPath");
                if (!skip && strict && source.equals("Fallback")) {
                    errors.add(label + " missing" + (k>=7?" · C"+(c+1):""));
                    source="Invalid";
                }
                double value = number(used);
                if (!skip && (k==0 ? !List.of("widefield","confocal").contains(used) :
                        !(value>0 && Double.isFinite(value)))) {
                    String issue = "Invalid " + label + (k>=7?" · C"+(c+1):"");
                    if(workflow) {
                        boolean usable = k==0 ? List.of("widefield","confocal").contains(field)
                                : number(field)>0 && Double.isFinite(number(field));
                        used = usable ? field : setting(defaults,k);
                        value = number(used);
                        source="Fallback";
                        warnings.add(issue + " · using " + used);
                    } else {
                        errors.add(issue);
                        source="Invalid";
                    }
                }
                if (!skip && k>=4 && k<=6 && (value<0.001 || value>100)) warnings.add("Check " + label + " and units");
                if (!skip && k>=7 && k<=8 && (value<200 || value>2000)) warnings.add("Check wavelength units (nm)");
                rows.add(new Row(id,raw,qp,field,skip?null:used,skip?"N/A":source,image.header.sources.get(id)));
            }
        }
        if (number(rows.get(1).used)>number(rows.get(2).used)) {
            if(workflow) {
                boolean valid=p.getNa()>0 && p.getNa()<=p.getRefractiveIndex() && Double.isFinite(p.getRefractiveIndex());
                warnings.add("NA exceeds immersion RI · using " + (valid?"configured":"default") + " optical settings.");
                for(int k=1;k<=2;k++) {
                    var old=rows.get(k);
                    rows.set(k,new Row(old.key,old.image,old.qupath,old.setting,setting(valid?p:defaults,k),"Fallback",old.origin));
                }
            } else errors.add("NA exceeds immersion RI");
        }
        for(int i=0;i<n;i++) if(number(rows.get(7+i).used)>=number(rows.get(7+n+i).used))
            warnings.add("C"+(i+1)+" · verify excitation and emission order");
        return new Report(image.input, rows, List.copyOf(warnings), List.copyOf(errors));
    }
}
