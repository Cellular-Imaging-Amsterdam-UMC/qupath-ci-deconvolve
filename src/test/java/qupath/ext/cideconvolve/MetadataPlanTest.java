package qupath.ext.cideconvolve;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.cideconvolve.MetadataPlan.*;

class MetadataPlanTest {
    @Test void workflowMetadataIssuesUseRecordedFallbacksEvenWithAnOldStrictPreset() {
        var options = new CIDeconvolveParameters();
        options.metadataPolicy=STRICT;
        options.setExcitationWavelength("405,488,550");
        var image = new Image(sample().input(), new Header(Map.of("na","2.7","refractive_index","1.1",
                "pixel_size_x","-0.01","emission_wavelength:0","0"),Map.of(),List.of()));
        var report=forRun(image,options);
        assertTrue(report.errors().isEmpty());
        assertTrue(report.warnings().size() >= 3);
        var used=report.effective(options);
        assertEquals(options.getNa(),used.getNa());
        assertEquals(options.getPixelSizeX(),used.getPixelSizeX());
        assertEquals("405,488",used.getExcitationWavelength());
        assertEquals("520,520",used.getEmissionWavelength());
    }
    @Test void independentCalibrationAndLegacySettings() {
        var p = JSON.fromJson("{\"pixelSizeXy\":0.17}", CIDeconvolveParameters.class);
        assertEquals(.17,p.getPixelSizeX());
        assertEquals(.17,p.getPixelSizeY());
        p.setPixelSizeY(.24);
        p.metadataPolicy=MANUAL;
        p.metadataOverrides.add("pixel_size_y");
        var r=resolve(sample(),p).effective(p);
        assertEquals(.10,r.getPixelSizeX());
        assertEquals(.24,r.getPixelSizeY());
        var args=CIDeconvolveCli.buildRunCommand(java.nio.file.Path.of("python"),java.nio.file.Path.of("in.ome.tif"),
                java.nio.file.Path.of("out"),r);
        assertEquals("0.1",args.get(args.indexOf("--pixel-size-x")+1));
        assertEquals("0.24",args.get(args.indexOf("--pixel-size-y")+1));
    }

    @Test void outputNamesPreserveProjectNames() {
        assertEquals("Pancreatic Islet (1)", CIDeconvolveCommand.outputStem("Pancreatic Islet.tif (1)"));
        assertEquals("Skin.v2", CIDeconvolveCommand.outputStem("Skin.v2.ome.tiff"));
        assertEquals("Müller 1", CIDeconvolveCommand.outputStem("Müller 1.ome.zarr"));
        assertEquals("Name_A", CIDeconvolveCommand.outputStem("Name/A.nd2"));
    }
    private Image sample() {
        var input=new Input("test",null,1,List.of("Blue","Green"), Map.of("pixel_size_x","0.20","pixel_size_y","0.20"));
        return new Image(input, new Header(Map.of("pixel_size_x","0.10","pixel_size_y","0.10",
                "na","1.25","microscope_type","widefield","emission_wavelength:0","461","emission_wavelength:1","509"),
                Map.of(),List.of()));
    }
    @Test void preferFileAndReportConflict() {
        var p=new CIDeconvolveParameters();
        var r=resolve(sample(),p);
        assertEquals(3,r.count("N/A"));
        assertEquals(2,r.warnings().stream().filter(w->w.contains("differs")).count());
        assertTrue(r.warnings().stream().anyMatch(w->w.contains("excitation")));
        assertEquals(.10,r.effective(p).getPixelSizeXy());
        assertEquals(1.25,r.effective(p).getNa());
        assertFalse(p.isOverruleMetadata());
        p.calibrationSource=QP;
        assertEquals(.20,resolve(sample(),p).effective(p).getPixelSizeXy());
    }
    @Test void selectiveAndLegacyOverrides() {
        var p=new CIDeconvolveParameters();
        p.metadataPolicy=MANUAL;
        p.setEmissionWavelength("440,540");
        p.metadataOverrides.add("emission_wavelength:1");
        var copy=JSON.fromJson(JSON.toJson(p),CIDeconvolveParameters.class);
        assertEquals("461,540",resolve(sample(),copy).effective(copy).getEmissionWavelength());
        p.setOverruleMetadata(true);
        assertEquals("440,540",resolve(sample(),p).effective(p).getEmissionWavelength());
    }
    @Test void strictAndInvalidInputs() {
        var p=new CIDeconvolveParameters();
        p.metadataPolicy=STRICT;
        assertThrows(IllegalArgumentException.class,()->resolve(sample(),p).requireValid());
        p.metadataPolicy=AUTO;
        p.setRefractiveIndex(1.1);
        assertTrue(resolve(sample(),p).errors().contains("NA exceeds immersion RI"));
        p.setExcitationWavelength("405,488,550");
        assertTrue(resolve(sample(),p).errors().stream().anyMatch(e->e.contains("channel values")));
    }
}
