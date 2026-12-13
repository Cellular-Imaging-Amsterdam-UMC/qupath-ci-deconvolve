package qupath.ext.cideconvolve;

import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.geometry.Pos;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import static qupath.ext.cideconvolve.MetadataPlan.*;

final class MetadataPane extends VBox {
    interface Loader { List<Input> load() throws Exception; }
    private final ComboBox<String> policy = new ComboBox<>(), calibration = new ComboBox<>(), selection = new ComboBox<>();
    private final Label summary = text("Reading image headers…"), details = text("");
    private final GridPane table = grid();
    private final Set<String> overrides = new LinkedHashSet<>();
    private final List<CheckBox> checks = new ArrayList<>();
    private final List<Control> fields;
    private final Supplier<CIDeconvolveParameters> settings;
    private final Loader loader;
    private final boolean pending;
    private final boolean workflow;
    private List<MetadataPlan.Image> images = List.of();
    private List<Report> reports = List.of();
    private Thread worker;
    final javafx.beans.property.BooleanProperty reading = new javafx.beans.property.SimpleBooleanProperty(true);
    private boolean changing;
    private String problem;
    private final VBox channels = new VBox(4);

    MetadataPane(List<Control> controls, Supplier<CIDeconvolveParameters> settings, Loader loader, boolean pending, boolean workflow) {
        super(9);
        this.fields=controls;
        this.settings=settings;
        this.loader=loader;
        this.pending=pending;
        this.workflow=workflow;
        policy.getItems().setAll(AUTO,STRICT,MANUAL);
        if (workflow) policy.getItems().remove(STRICT);
        policy.setValue(AUTO);
        calibration.getItems().setAll(FILE,QP);
        calibration.setValue(FILE);
        policy.setTooltip(new Tooltip("Automatic uses available metadata, then settings. Strict rejects missing required values. Manual replaces checked fields only."));
        if (workflow) policy.setTooltip(new Tooltip("Missing metadata uses settings automatically. Manual replaces checked fields only."));
        calibration.setTooltip(new Tooltip("Choose the preferred calibration when file and QuPath values differ. Missing values use the other source."));
        selection.setMaxWidth(Double.MAX_VALUE);
        selection.setId("metadata-images");
        selection.setOnAction(e -> refresh());
        var inspect = CiUi.button("Check metadata");
        inspect.setOnAction(e -> start());
        var reset = CiUi.button("Use image metadata");
        reset.setOnAction(e -> { overrides.clear(); calibration.setValue(FILE); policy.setValue(AUTO); refresh(); });
        var all = CiUi.button("Override all");
        all.setOnAction(e -> {overrides.clear(); overrides.addAll(KEYS); policy.setValue(MANUAL); refresh();});
        summary.setStyle("-fx-font-weight:bold;");
        var bar = new FlowPane(8,6,new Label("Policy"),policy,new Label("Calibration"),calibration,inspect);
        bar.setAlignment(Pos.CENTER_LEFT);
        if (pending) {
            var explanation = text("Source preview · The values below come from the original images. "
                    + "Upstream steps may change calibration or channels. The actual inputs are checked again at run time.");
            explanation.setId("metadata-source-preview");
            explanation.setStyle("-fx-border-color: transparent transparent transparent #29977e; -fx-border-width: 0 0 0 4; -fx-padding: 3 6 3 9;");
            getChildren().add(explanation);
        }
        getChildren().addAll(selection,bar,summary,table);
        for(int i=0;i<5;i++) {
            var col=new ColumnConstraints();
            col.setPercentWidth(new int[]{24,18,22,25,11}[i]);
            table.getColumnConstraints().add(col);
            table.add(header(List.of("Parameter","File","Setting",pending ? "Preview · source" : "Used · source","Override").get(i)),i,0);
        }
        for (int i=0;i<KEYS.size();i++) {
            var key=KEYS.get(i);
            var box=new CheckBox();
            box.setAccessibleText("Override " + LABELS.get(i));
            box.setId("override-"+key);
            box.setOnAction(e -> {
                overrides.removeIf(s -> s.startsWith(key+":"));
                if (box.isSelected()) overrides.add(key); else overrides.remove(key);
                policy.setValue(MANUAL);
                refresh();
            });
            checks.add(box);
            var control=controls.get(i);
            if(control instanceof TextField field) field.textProperty().addListener((o,a,b)->refresh());
            if(control instanceof ComboBox<?> combo) combo.valueProperty().addListener((o,a,b)->refresh());
            control.setMinWidth(0);
            control.setMaxWidth(Double.MAX_VALUE);
            table.addRow(i+1,text(LABELS.get(i)),text("—"),control,text("—"),box);
        }
        var hint=text("X and Y are independent. Enter one value per channel field or a comma-separated list. Hover over values for sources and QuPath calibration.");
        var toolbar = new FlowPane(8,5,reset,all);
        getChildren().addAll(hint,channels,toolbar,details);
        policy.setOnAction(e->refresh());
        calibration.setOnAction(e->refresh());
    }

    private static GridPane grid() {
        var g=new GridPane();
        g.setHgap(8); g.setVgap(5);
        return g;
    }
    private static Label text(String value) {
        var label=new Label(value); label.setWrapText(true); label.setMinWidth(0);
        return label;
    }
    private static Label header(String s) {
        var label=text(s); label.setStyle("-fx-font-weight:bold;"); return label;
    }
    void load(CIDeconvolveParameters p) {
        overrides.clear();
        if(p.metadataOverrides!=null) overrides.addAll(p.metadataOverrides);
        if(p.isOverruleMetadata()) overrides.addAll(KEYS);
        policy.setValue(p.isOverruleMetadata()?MANUAL:workflow && STRICT.equals(p.metadataPolicy)?AUTO:p.metadataPolicy);
        calibration.setValue(p.calibrationSource);
        refresh();
    }
    void save(CIDeconvolveParameters p) {
        p.metadataPolicy=policy.getValue();
        p.calibrationSource=calibration.getValue();
        p.metadataOverrides=new LinkedHashSet<>(overrides);
        p.inspectMetadata=true;
        p.setOverruleMetadata(false);
    }
    void stop() { if(worker!=null)worker.interrupt(); worker=null; }
    void start() {
        stop();
        images=List.of(); reports=List.of(); problem=null;
        int previous = selection.getSelectionModel().getSelectedIndex();
        reading.set(true);
        selection.setDisable(true);
        selection.getItems().clear();
        channels.getChildren().clear();
        details.setText("");
        for(int k=0;k<KEYS.size();k++){
            paint(at(k,1),"—","");
            paint(at(k,3),"—","");
        }
        summary.setText("Reading image headers…");
        worker=Thread.ofVirtual().unstarted(()->{
            var self=Thread.currentThread();
            try {
                var inputs=loader.load();
                var result=inputs.isEmpty() ? List.<MetadataPlan.Image>of() : inspect(python(),inputs,self::isInterrupted);
                Platform.runLater(()->{
                    if(worker!=self)return;
                    worker=null; images=result;
                    selection.setVisible(!images.isEmpty());
                    selection.setManaged(!images.isEmpty());
                    if(images.size()>1) selection.getItems().add((pending?"All source images (":"All input images (")+images.size()+")");
                    for(int i=0;i<images.size();i++)selection.getItems().add((i+1)+" · "+images.get(i).input().name());
                    if(!images.isEmpty()) selection.getSelectionModel().select(previous >= 0 && previous < selection.getItems().size() ? previous : 0);
                    selection.setDisable(false);
                    refresh();
                    reading.set(false);
                });
            } catch(Exception error) {
                Platform.runLater(()->{
                    if(worker!=self)return;
                    worker=null; problem=error.getMessage(); summary.setText("Check failed · "+problem);reading.set(false);
                });
            }
        });
        worker.start();
    }

    private static String display(Collection<String> raw) {
        var values=raw.stream().distinct().toList();
        return values.size()==1 ? Objects.toString(values.getFirst(),"—") : "Mixed";
    }
    private static String used(Row row) {
        return row.used()==null?"N/A":row.used()+" · "+row.source();
    }
    private static void paint(Label label,String value,String tooltip) {
        label.setText(value);
        label.setTooltip(new Tooltip(tooltip));
        String color=value.contains("Fallback") || value.contains("Mixed")?"#b98124":
                value.contains("Manual")?"#438dcc":value.contains("Invalid")?"#d85454":value.contains("Image") || value.contains("QuPath")?"#29977e":null;
        label.setStyle(color==null?"":"-fx-border-color: transparent transparent transparent "+color+"; -fx-border-width: 0 0 0 4; -fx-padding: 0 0 0 6;");
    }
    private Label at(int k,int column) {return (Label)table.getChildren().get((k+1)*5+column);}
    private void refresh() {
        if(changing || worker!=null)return;
        changing=true;
        try {
            var p=settings.get();
            save(p);
            for (int k=0;k<checks.size();k++) {
                var check=checks.get(k);
                check.setDisable(STRICT.equals(p.metadataPolicy));
                check.setSelected(MANUAL.equals(p.metadataPolicy) && overrides.contains(KEYS.get(k)));
                check.setIndeterminate(MANUAL.equals(p.metadataPolicy) && overrides.stream().anyMatch(s->s.startsWith(check.getId().substring(9)+":")));
            }
            if(images.isEmpty()){
                if(problem==null) summary.setText("No source image available. Choose project images or open an image to preview metadata.");
                return;
            }
            reports=images.stream().map(img->workflow ? forRun(img,p) : resolve(img,p)).toList();
            int idx=selection.getSelectionModel().getSelectedIndex()-(images.size()>1?1:0);
            var shown=idx<0?reports:List.of(reports.get(idx));
            var rows=shown.stream().flatMap(r->r.rows().stream()).toList();
            long failed=reports.stream().filter(r->!r.errors().isEmpty()).count();
            long fallback=reports.stream().filter(r->r.count("Fallback")>0).count();
            summary.setText((reports.size()==1 ? "1 image" : reports.size()+" images · "+fallback+" using fallbacks")
                    +" · "+failed+" invalid   |   Selection: "
                    +rows.stream().filter(r->r.source().equals("Image")||r.source().equals("QuPath")).count()+" detected · "
                    +rows.stream().filter(r->r.source().equals("Fallback")).count()+" fallback · "
                    +rows.stream().filter(r->r.source().equals("Manual")).count()+" manual");
            for(int k=0;k<KEYS.size();k++) {
                var key=KEYS.get(k);
                var matched=rows.stream().filter(r->r.key().equals(key)||r.key().startsWith(key+":")).toList();
                var raw=matched.stream().map(Row::image).toList();
                String info=matched.stream().map(r->Objects.toString(r.origin(),"No file value")+" · QuPath: "+Objects.toString(r.qupath(),"—")).distinct().collect(Collectors.joining("\n"));
                String availability=shown.size()>1 ? " ("+raw.stream().filter(Objects::nonNull).count()+"/"+raw.size()+")" : "";
                boolean perChannel=k>=7 && shown.size()==1;
                String rawText=perChannel ? raw.stream().map(v->Objects.toString(v,"—")).collect(Collectors.joining(", ")) : display(raw);
                paint(at(k,1),rawText+availability,info);
                var values=matched.stream().map(MetadataPane::used).distinct().toList();
                paint(at(k,3),perChannel && values.size()>1 ? "See channels below" : display(values),String.join("\n",values)+"\n"+info);
            }
            channels.getChildren().clear();
            if(shown.size()==1) {
                var report=shown.getFirst();
                var names=report.input().channels();
                var g=grid();
                for(int i=0;i<4;i++){var col=new ColumnConstraints();col.setPercentWidth(25);g.getColumnConstraints().add(col);}
                g.addRow(0,header("Channel"),header("Excitation"),header("Emission"),header("Pinhole"));
                for(int i=0;i<names.size();i++){
                    g.add(text("C"+(i+1)+" · "+names.get(i)),0,i+1);
                    for(int k=0;k<3;k++){
                        var r=report.rows().get(7+k*names.size()+i);
                        var label=text("");
                        paint(label,used(r),"File: "+Objects.toString(r.image(),"—")+" · "+Objects.toString(r.origin(),"Missing")+"\nSetting: "+r.setting());
                        var box=new CheckBox();
                        String key=KEYS.get(k+7);
                        box.setAccessibleText("Override "+names.get(i)+" "+key);
                        box.setSelected(r.source().equals("Manual"));
                        box.setDisable(r.used()==null||STRICT.equals(p.metadataPolicy));
                        box.setOnAction(e->{
                            if(overrides.remove(key))for(int j=0;j<names.size();j++) overrides.add(key+":"+j);
                            if(box.isSelected())overrides.add(r.key());else overrides.remove(r.key());
                            policy.setValue(MANUAL); refresh();
                        });
                        g.add(new HBox(4,box,label),k+1,i+1);
                    }
                }
                channels.getChildren().add(g);
            } else {
                for(int k=0;k<KEYS.size();k++){
                    var key=KEYS.get(k);
                    var lines=shown.stream().map(r->r.input().name()+" · "+r.rows().stream()
                            .filter(v->v.key().equals(key)||v.key().startsWith(key+":"))
                            .map(v->Objects.toString(v.image(),"—")+" → "+used(v)).collect(Collectors.joining(", "))).toList();
                    if(at(k,1).getText().startsWith("Mixed")||at(k,3).getText().equals("Mixed")){
                        var pane=new TitledPane(LABELS.get(k)+" · inspect differences",text(String.join("\n",lines)));
                        pane.setExpanded(false); pane.setAnimated(false); channels.getChildren().add(pane);
                    }
                }
            }
            details.setText(shown.stream().filter(r->!r.errors().isEmpty()||!r.warnings().isEmpty())
                    .map(r->r.input().name()+" · "+String.join(" · ",r.errors())+" "+String.join(" · ",r.warnings()))
                    .collect(Collectors.joining("\n")));
            details.setStyle(failed>0?"-fx-font-weight:bold; -fx-text-fill:#d75959;":"");
        } catch(IllegalArgumentException ex) {
            reports=List.of(); summary.setText(ex.getMessage());
        } finally {changing=false;}
    }

    Report current() { return reports.size()==1 ? reports.getFirst() : null; }

    boolean confirm(boolean workflow) {
        refresh();
        if(worker!=null)throw new IllegalArgumentException("Reading metadata. Please wait for the results.");
        // A preview never blocks a workflow when upstream images are not available yet.
        if(pending && workflow)return true;
        if(reports.isEmpty())throw new IllegalArgumentException(problem!=null?problem:"Check the metadata and settings first.");
        for(var report:reports)report.requireValid();
        if(workflow || reports.stream().noneMatch(Report::review))return true;
        return qupath.fx.dialogs.Dialogs.showConfirmDialog("Review microscope metadata",
                summary.getText()+"\n"+details.getText()+"\nContinue with the displayed values?");
    }
}
