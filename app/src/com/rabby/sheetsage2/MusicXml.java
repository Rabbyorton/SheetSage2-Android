package com.rabby.sheetsage2;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** ABC -> MusicXML 3.1 (partwise) generator. Pure Java (depends only
 *  on Abc) so it is unit-tested on the VM. Exports the first voice as
 *  one part with chord symbols (<harmony>), key/meter including
 *  mid-song changes, rests, ties and dotted durations. Opens in
 *  MuseScore / Dorico / Sibelius. */
public class MusicXml {

    static class Ev {
        boolean rest; int stepLetter; int octave; int alter; boolean hasAcc;
        double startQ, durQ; boolean tieStart, tieStop; String chord; // chord name at this position
    }
    static class Seg { double atQ; String key; int meterNum = -1, meterDen = -1; }

    public static boolean convert(String abcText, File out, String title) {
        try {
            String xml = generate(abcText, title);
            if (xml == null) return false;
            FileOutputStream fos = new FileOutputStream(out);
            fos.write(xml.getBytes("UTF-8"));
            fos.close();
            return true;
        } catch (Exception e) { return false; }
    }

    public static String generate(String abcText, String title) {
        Abc abc = Abc.parse(abcText);
        String key = abc.key == null ? "C" : abc.key;
        int[] meter = parseMeter(abc.meter);
        double barQ = meter[0] * (4.0 / meter[1]);
        double unitQ = 4.0 * frac(abc.unitLength, 0.125);
        double bpm = abc.bpm == null ? 120 : abc.bpm.doubleValue();

        // First voice body, with K:/M: lines turned into segments.
        StringBuilder sb = new StringBuilder();
        List<Seg> segs = new ArrayList<Seg>();
        String firstId = null; boolean inFirst = true;
        for (String line : abc.bodyLines) {
            String t = line.trim();
            if (t.startsWith("V:")) {
                String rest = t.substring(2).trim();
                String id = rest.isEmpty() ? "" : rest.split("\\s+")[0];
                if (firstId == null) firstId = id;
                inFirst = id.equals(firstId);
                continue;
            }
            if (!inFirst) continue;
            if (t.startsWith("K:") || t.startsWith("M:")) { sb.append('\u0001').append(t).append('\n'); continue; }
            if (t.matches("^[A-Za-z]:.*")) continue;
            sb.append(line).append('\n');
        }

        List<Ev> evs = new ArrayList<Ev>();
        Map<Character, Integer> keyAlter = keyAlterMap(fifthsFor(key));
        String curKey = key;
        double tick = 0, nextFactor = 1.0;
        boolean pendingTie = false;
        String s = sb.toString();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\u0001') {
                int j = s.indexOf('\n', i); if (j < 0) j = n;
                String f = s.substring(i + 1, j).trim();
                Seg seg = new Seg(); seg.atQ = tick;
                if (f.startsWith("K:")) { seg.key = f.substring(2).trim(); curKey = seg.key; keyAlter = keyAlterMap(fifthsFor(curKey)); }
                if (f.startsWith("M:")) { int[] m = parseMeter(f.substring(2).trim()); seg.meterNum = m[0]; seg.meterDen = m[1]; }
                segs.add(seg);
                i = j + 1; continue;
            }
            if (c == '%') { while (i < n && s.charAt(i) != '\n') i++; continue; }
            if (c == '"') {
                int j = s.indexOf('"', i + 1); if (j < 0) break;
                String name = s.substring(i + 1, j).trim();
                if (!name.isEmpty() && Character.isLetter(name.charAt(0))) {
                    Ev e = new Ev(); e.rest = true; e.startQ = tick; e.durQ = 0; e.chord = name; evs.add(e);
                }
                i = j + 1; continue;
            }
            if (c == '{') { int j = s.indexOf('}', i + 1); i = (j < 0 ? n : j + 1); continue; }
            if (c == '!' || c == '+') { int j = s.indexOf(c, i + 1); if (j > 0) { i = j + 1; continue; } i++; continue; }
            if (c == '[') {
                int j = s.indexOf(']', i + 1); if (j < 0) break;
                String inner = s.substring(i + 1, j).trim();
                if (inner.startsWith("K:") || inner.startsWith("M:")) {
                    Seg seg = new Seg(); seg.atQ = tick;
                    if (inner.startsWith("K:")) { seg.key = inner.substring(2).trim(); curKey = seg.key; keyAlter = keyAlterMap(fifthsFor(curKey)); }
                    else { int[] m = parseMeter(inner.substring(2).trim()); seg.meterNum = m[0]; seg.meterDen = m[1]; }
                    segs.add(seg);
                    i = j + 1; continue;
                }
                // chord of notes: emit as one note (first) with full duration — MusicXML chord tones share a start
                double[] dur = new double[]{1.0};
                int after = readDur(s, j + 1, dur);
                double len = dur[0] * unitQ * nextFactor; nextFactor = 1.0;
                boolean first = true;
                int k = 0;
                while (k < inner.length()) {
                    char nc = inner.charAt(k);
                    int acc = 0; boolean has = false;
                    if (nc == '^') { acc = 1; has = true; k++; if (k < inner.length() && inner.charAt(k) == '^') { acc = 2; k++; } }
                    else if (nc == '_') { acc = -1; has = true; k++; if (k < inner.length() && inner.charAt(k) == '_') { acc = -2; k++; } }
                    else if (nc == '=') { acc = 0; has = true; k++; }
                    if (k >= inner.length()) break;
                    nc = inner.charAt(k);
                    if (!Character.isLetter(nc) || "CDEFGABcdefgab".indexOf(nc) < 0) { k++; continue; }
                    Ev e = noteEv(nc, acc, has, keyAlter);
                    e.startQ = tick; e.durQ = len; e.tieStop = pendingTie && first;
                    evs.add(e);
                    first = false;
                    k++;
                    while (k < inner.length() && (inner.charAt(k) == '\'' || inner.charAt(k) == ',')) {
                        e.octave += inner.charAt(k) == '\'' ? 1 : -1; k++;
                    }
                    while (k < inner.length() && (Character.isDigit(inner.charAt(k)) || inner.charAt(k) == '/')) k++;
                }
                pendingTie = after < n && s.charAt(after) == '-';
                // mark tie start on last ev
                tick += len; i = after; continue;
            }
            if (c == '|' || c == ':') { i++; continue; }
            if (c == '>') { if (!evs.isEmpty()) { Ev last = lastNoteEv(evs); if (last != null) last.durQ *= 1.5; } nextFactor = 0.5; i++; continue; }
            if (c == '<') { if (!evs.isEmpty()) { Ev last = lastNoteEv(evs); if (last != null) last.durQ *= 2.0 / 3.0; } nextFactor = 1.5; i++; continue; }
            int acc = 0; boolean has = false; int p = i;
            if (c == '^') { acc = 1; has = true; p++; if (p < n && s.charAt(p) == '^') { acc = 2; p++; } }
            else if (c == '_') { acc = -1; has = true; p++; if (p < n && s.charAt(p) == '_') { acc = -2; p++; } }
            else if (c == '=') { acc = 0; has = true; p++; }
            if (p < n && Character.isLetter(s.charAt(p))) {
                char nc = s.charAt(p);
                if (nc == 'Z') {
                    double[] zd = new double[]{1.0};
                    int za = readDur(s, p + 1, zd);
                    Ev e = new Ev(); e.rest = true; e.startQ = tick; e.durQ = zd[0] * barQ;
                    evs.add(e); tick += e.durQ; i = za; continue;
                }
                boolean isRest = nc == 'z' || nc == 'x';
                if (isRest || "CDEFGABcdefgab".indexOf(nc) >= 0) {
                    int after = p + 1;
                    int octDelta = 0;
                    while (after < n && (s.charAt(after) == '\'' || s.charAt(after) == ',')) {
                        octDelta += s.charAt(after) == '\'' ? 1 : -1; after++;
                    }
                    double[] dur = new double[]{1.0};
                    after = readDur(s, after, dur);
                    double len = dur[0] * unitQ * nextFactor; nextFactor = 1.0;
                    Ev e;
                    if (isRest) { e = new Ev(); e.rest = true; }
                    else { e = noteEv(nc, acc, has, keyAlter); e.octave += octDelta; e.tieStop = pendingTie; }
                    e.startQ = tick; e.durQ = len;
                    evs.add(e);
                    pendingTie = after < n && s.charAt(after) == '-' && !isRest;
                    if (!isRest && pendingTie) { /* tie start noted on next note via tieStop */ }
                    if (pendingTie) after++;
                    tick += len; i = after; continue;
                }
            }
            i++;
        }
        // Remove zero-duration chord markers from note flow (kept separately)
        List<Ev> notes = new ArrayList<Ev>();
        Map<Double, String> chordAt = new HashMap<Double, String>();
        for (Ev e : evs) {
            if (e.chord != null) chordAt.put(e.startQ, e.chord);
            else if (e.durQ > 0) notes.add(e);
        }
        if (notes.isEmpty()) return null;

        StringBuilder x = new StringBuilder();
        x.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        x.append("<score-partwise version=\"3.1\">\n");
        if (title != null && !title.isEmpty()) x.append("  <work><work-title>").append(esc(title)).append("</work-title></work>\n");
        x.append("  <part-list><score-part id=\"P1\"><part-name>Melody</part-name></score-part></part-list>\n");
        x.append("  <part id=\"P1\">\n");
        // Build measures by walking notes with current bar length
        int measureNo = 1;
        double measureStart = 0;
        double curBarQ = barQ;
        int idx = 0;
        boolean firstMeasure = true;
        while (idx < notes.size()) {
            // apply segment at/before this measure start for bar length + attributes
            Seg segHere = null;
            for (Seg sg : segs) if (Math.abs(sg.atQ - measureStart) < 0.01) segHere = sg;
            x.append("    <measure number=\"").append(measureNo).append("\">\n");
            if (firstMeasure || segHere != null) {
                x.append("      <attributes>");
                if (firstMeasure) x.append("<divisions>4</divisions>");
                String kForMeasure = segHere != null && segHere.key != null ? segHere.key : (firstMeasure ? key : null);
                if (kForMeasure != null) {
                    x.append("<key><fifths>").append(fifthsFor(kForMeasure)).append("</fifths>");
                    if (isMinor(kForMeasure)) x.append("<mode>minor</mode>");
                    x.append("</key>");
                }
                int[] mForMeasure = segHere != null && segHere.meterNum > 0
                        ? new int[]{segHere.meterNum, segHere.meterDen}
                        : (firstMeasure ? meter : null);
                if (mForMeasure != null) {
                    x.append("<time><beats>").append(mForMeasure[0]).append("</beats><beat-type>")
                     .append(mForMeasure[1]).append("</beat-type></time>");
                    curBarQ = mForMeasure[0] * (4.0 / mForMeasure[1]);
                }
                if (firstMeasure) x.append("<clef><sign>G</sign><line>2</line></clef>");
                x.append("</attributes>\n");
                if (firstMeasure) {
                    x.append("      <direction><direction-type><metronome><beat-unit>quarter</beat-unit><per-minute>")
                     .append(String.format(java.util.Locale.US, "%.0f", bpm)).append("</per-minute></metronome></direction-type></direction>\n");
                }
            }
            double measureEnd = measureStart + curBarQ;
            boolean wroteAny = false;
            while (idx < notes.size() && notes.get(idx).startQ < measureEnd - 1e-6) {
                Ev e = notes.get(idx);
                String chord = chordAt.get(e.startQ);
                if (chord != null) x.append(harmony(chord));
                x.append(noteXml(e));
                wroteAny = true;
                idx++;
            }
            if (!wroteAny) {
                // gap: whole-measure rest
                x.append("      <note><rest/><duration>").append((int) Math.round(curBarQ * 4))
                 .append("</duration><voice>1</voice><type>").append(typeFor(curBarQ)[0]).append("</type></note>\n");
                // advance measureStart past gap notes will be caught next loop; but avoid infinite loop:
                // skip notes are none — notes all start >= measureEnd, fine.
            }
            x.append("    </measure>\n");
            measureStart = measureEnd;
            measureNo++;
            firstMeasure = false;
            if (measureNo > 10000) break;
        }
        x.append("  </part>\n</score-partwise>\n");
        return x.toString();
    }

    private static Ev lastNoteEv(List<Ev> evs) {
        for (int k = evs.size() - 1; k >= 0; k--) if (evs.get(k).chord == null) return evs.get(k);
        return null;
    }

    private static Ev noteEv(char nc, int acc, boolean has, Map<Character, Integer> keyAlter) {
        Ev e = new Ev();
        e.rest = false;
        e.stepLetter = "CDEFGAB".indexOf(Character.toUpperCase(nc));
        e.octave = Character.isLowerCase(nc) ? 5 : 4;
        if (has) { e.alter = acc; e.hasAcc = true; }
        else {
            Integer ka = keyAlter.get(Character.toUpperCase(nc));
            e.alter = ka == null ? 0 : ka.intValue();
            e.hasAcc = false;
        }
        return e;
    }

    private static String noteXml(Ev e) {
        StringBuilder b = new StringBuilder();
        b.append("      <note>");
        if (e.rest) {
            b.append("<rest/>");
        } else {
            char letter = "CDEFGAB".charAt(e.stepLetter);
            b.append("<pitch><step>").append(letter).append("</step>");
            if (e.alter != 0) b.append("<alter>").append(e.alter).append("</alter>");
            b.append("<octave>").append(e.octave).append("</octave></pitch>");
        }
        int dur = Math.max(1, (int) Math.round(e.durQ * 4));
        b.append("<duration>").append(dur).append("</duration>");
        if (e.tieStop) b.append("<tie type=\"stop\"/>");
        b.append("<voice>1</voice>");
        String[] td = typeFor(e.durQ);
        b.append("<type>").append(td[0]).append("</type>");
        for (int d = 0; d < Integer.parseInt(td[1]); d++) b.append("<dot/>");
        if (!e.rest && e.hasAcc) {
            b.append("<accidental>").append(e.alter > 0 ? (e.alter == 2 ? "double-sharp" : "sharp")
                    : e.alter < 0 ? (e.alter == -2 ? "flat-flat" : "flat") : "natural").append("</accidental>");
        }
        b.append("</note>\n");
        return b.toString();
    }

    /** {type, dots} for a duration in quarter beats. */
    private static String[] typeFor(double q) {
        double[][] table = {
            {4, 0}, {6, 1}, {2, 0}, {3, 1}, {1, 0}, {1.5, 1}, {0.5, 0}, {0.75, 1}, {0.25, 0}, {0.375, 1}, {0.125, 0}
        };
        String[] names = {"whole", "whole", "half", "half", "quarter", "quarter", "eighth", "eighth", "16th", "16th", "32nd"};
        int best = 4; double bestErr = 1e9;
        for (int k = 0; k < table.length; k++) {
            double err = Math.abs(table[k][0] - q);
            if (err < bestErr) { bestErr = err; best = k; }
        }
        return new String[]{names[best], "" + (int) table[best][1]};
    }

    private static String harmony(String chord) {
        // root: letter + optional #/b; kind text: remainder kept as text
        char root = Character.toUpperCase(chord.charAt(0));
        int pos = 1; int alter = 0;
        if (pos < chord.length() && chord.charAt(pos) == '#') { alter = 1; pos++; }
        else if (pos < chord.length() && chord.charAt(pos) == 'b') { alter = -1; pos++; }
        String rest = chord.substring(pos);
        String kind = "major";
        if (rest.startsWith("maj7")) kind = "major-seventh";
        else if (rest.startsWith("m7")) kind = "minor-seventh";
        else if (rest.startsWith("m") && !rest.startsWith("maj")) kind = "minor";
        else if (rest.startsWith("7")) kind = "dominant";
        else if (rest.startsWith("dim")) kind = "diminished";
        else if (rest.startsWith("aug")) kind = "augmented";
        else if (rest.startsWith("sus")) kind = "suspended-fourth";
        StringBuilder b = new StringBuilder();
        b.append("      <harmony><root><root-step>").append(root).append("</root-step>");
        if (alter != 0) b.append("<root-alter>").append(alter).append("</root-alter>");
        b.append("</root><kind>").append(kind).append("</kind></harmony>\n");
        return b.toString();
    }

    static int[] parseMeter(String m) {
        if (m == null) return new int[]{4, 4};
        m = m.trim();
        if (m.equals("C")) return new int[]{4, 4};
        if (m.equals("C|")) return new int[]{2, 2};
        String[] p = m.split("/");
        if (p.length == 2) {
            try { return new int[]{Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim())}; }
            catch (Exception ignored) {}
        }
        return new int[]{4, 4};
    }

    static double frac(String s, double dflt) {
        if (s == null) return dflt;
        String[] p = s.trim().split("/");
        try {
            if (p.length == 1) return Double.parseDouble(p[0]);
            return Double.parseDouble(p[0]) / Double.parseDouble(p[1]);
        } catch (Exception e) { return dflt; }
    }

    static boolean isMinor(String key) {
        String k = key.trim();
        int i = 1;
        if (i < k.length() && (k.charAt(i) == '#' || k.charAt(i) == 'b')) i++;
        String rest = k.substring(Math.min(i, k.length())).toLowerCase(java.util.Locale.US);
        return rest.startsWith("m") && !rest.startsWith("maj");
    }

    public static int fifthsFor(String key) {
        if (key == null) return 0;
        String k = key.trim();
        if (k.isEmpty()) return 0;
        char letter = Character.toUpperCase(k.charAt(0));
        int i = 1; String acc = "";
        if (i < k.length() && (k.charAt(i) == '#' || k.charAt(i) == 'b')) { acc = "" + k.charAt(i); i++; }
        String root = "" + letter + acc;
        if (!isMinor(key)) {
            if (root.equals("C")) return 0; if (root.equals("G")) return 1;
            if (root.equals("D")) return 2; if (root.equals("A")) return 3;
            if (root.equals("E")) return 4; if (root.equals("B")) return 5;
            if (root.equals("F#")) return 6; if (root.equals("C#")) return 7;
            if (root.equals("F")) return -1; if (root.equals("Bb")) return -2;
            if (root.equals("Eb")) return -3; if (root.equals("Ab")) return -4;
            if (root.equals("Db")) return -5; if (root.equals("Gb")) return -6;
            return 0;
        }
        if (root.equals("A")) return 0; if (root.equals("E")) return 1;
        if (root.equals("B")) return 2; if (root.equals("F#")) return 3;
        if (root.equals("C#")) return 4; if (root.equals("G#")) return 5;
        if (root.equals("D")) return -1; if (root.equals("G")) return -2;
        if (root.equals("C")) return -3; if (root.equals("F")) return -4;
        if (root.equals("Bb")) return -5; if (root.equals("Eb")) return -6;
        return 0;
    }

    static Map<Character, Integer> keyAlterMap(int fifths) {
        Map<Character, Integer> m = new HashMap<Character, Integer>();
        char[] sharps = {'F', 'C', 'G', 'D', 'A', 'E', 'B'};
        char[] flats = {'B', 'E', 'A', 'D', 'G', 'C', 'F'};
        if (fifths > 0) for (int k = 0; k < Math.min(fifths, 7); k++) m.put(sharps[k], 1);
        if (fifths < 0) for (int k = 0; k < Math.min(-fifths, 7); k++) m.put(flats[k], -1);
        return m;
    }

    private static int readDur(String s, int pos, double[] out) {
        int n = s.length(), i = pos;
        StringBuilder num = new StringBuilder(), den = new StringBuilder();
        while (i < n && Character.isDigit(s.charAt(i))) { num.append(s.charAt(i)); i++; }
        int slashes = 0;
        while (i < n && s.charAt(i) == '/') { slashes++; i++; }
        if (slashes > 0) while (i < n && Character.isDigit(s.charAt(i))) { den.append(s.charAt(i)); i++; }
        if (num.length() == 0 && slashes == 0) { out[0] = 1.0; return pos; }
        double numerator = num.length() == 0 ? 1.0 : Double.parseDouble(num.toString());
        double denominator = slashes == 0 ? 1.0 : (den.length() > 0 ? Double.parseDouble(den.toString()) : Math.pow(2, slashes));
        out[0] = numerator / denominator;
        return i;
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
