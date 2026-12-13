package qupath.ext.cideconvolve;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.cideconvolve.MetadataPlan.*;

class MetadataPlanTest {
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
