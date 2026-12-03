package com.rabby.sheetsage2;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tiny ABC-notation reader for SheetSage2's machine-generated scores:
 *  header fields (K:, M:, Q:, L:) plus chord annotations in the body. */
public class Abc {

    public String key = null;      // e.g. "C", "Bmaj", "Emin" — as written
    public String meter = null;    // e.g. "4/4"
    public Double bpm = null;      // from Q:1/4=122 or Q:=122
    public String unitLength = "1/8"; // L: field
    public final List<String> bodyLines = new ArrayList<String>();
    public final List<String> chordsInOrder = new ArrayList<String>();

    private static final Pattern CHORD = Pattern.compile("\"([A-G][#b]?[A-Za-z0-9+dimajugsus°ø-]*)\"");
    private static final Pattern TEMPO_NUM = Pattern.compile("=\\s*([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern TEMPO_BARE = Pattern.compile("^\\s*([0-9]+(?:\\.[0-9]+)?)\\s*$");

    public static Abc parse(String abcText) {
        Abc abc = new Abc();
        if (abcText == null) return abc;
        String[] lines = abcText.split("\\r?\\n");
        boolean inBody = false;
        for (String raw : lines) {
            String line = raw.trim();
            if (!inBody) {
                if (line.startsWith("K:")) {
                    abc.key = line.substring(2).trim();
                    inBody = true; // body starts after K:
                    continue;
                }
                if (line.startsWith("M:")) abc.meter = line.substring(2).trim();
                else if (line.startsWith("L:")) abc.unitLength = line.substring(2).trim();
                else if (line.startsWith("Q:")) {
                    String q = line.substring(2).trim();
                    Matcher m = TEMPO_NUM.matcher(q);
                    if (m.find()) {
                        try { abc.bpm = Double.parseDouble(m.group(1)); } catch (Exception ignored) {}
                    } else {
                        Matcher b = TEMPO_BARE.matcher(q);
                        if (b.find()) {
                            try { abc.bpm = Double.parseDouble(b.group(1)); } catch (Exception ignored) {}
                        }
                    }
                }
            } else {
                abc.bodyLines.add(raw);
                Matcher cm = CHORD.matcher(raw);
                while (cm.find()) abc.chordsInOrder.add(cm.group(1));
            }
        }
        return abc;
    }

    public String bpmText() {
        if (bpm == null) return "—";
        double v = bpm.doubleValue();
        return (Math.abs(v - Math.round(v)) < 0.05)
                ? String.format(java.util.Locale.US, "%.0f", v)
                : String.format(java.util.Locale.US, "%.1f", v);
    }

    public String keyText() { return key == null || key.isEmpty() ? "—" : key; }
    public String meterText() { return meter == null || meter.isEmpty() ? "—" : meter; }
}
