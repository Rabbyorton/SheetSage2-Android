package com.rabby.sheetsage2;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** Renders an ABC score as real staff notation on a white card —
 *  the score panel style Rabby picked (SCORE (ABC) screenshot):
 *  chord symbols above the staff, key signature, tempo mark,
 *  beamed notes, rests, and a pink playhead during Listen playback.
 *  The same drawing code feeds the on-screen view and the PDF export. */
public class ScoreView extends View {

    // ------------------------------------------------------------ data
    public static class Note {
        public boolean rest;
        public int step;          // diatonic step: octave*7 + letter(C=0..B=6)
        public int acc;           // explicit accidental -2..2
        public boolean hasAcc;
        public boolean tieIn;
        public double startQ;     // quarter-note beats from start
        public double durQ;
    }

    public static class ChordMark {
        public double atQ; public String name;
        ChordMark(double q, String n) { atQ = q; name = n; }
    }

    /** A mid-song key and/or meter change, at a quarter-beat position. */
    public static class Seg {
        public double atQ; public String key; public int fifths;
        public int meterNum = -1, meterDen = -1;
    }

    public static class Data {
        public String key = "C";
        public int meterNum = 4, meterDen = 4;
        public double bpm = 120;
        public int fifths = 0;
        public double barQ = 4;   // quarter beats per measure
        public double totalQ = 0;
        public final List<Note> notes = new ArrayList<Note>();
        public final List<ChordMark> chords = new ArrayList<ChordMark>();
        // v1.30: second voice (V: Ins) kept separately, drawn on its
        // own staff when the Voice 2 toggle is on; key/meter changes.
        public final List<Note> notes2 = new ArrayList<Note>();
        public final List<Seg> segments = new ArrayList<Seg>();
        public Data voice2Data = null;
        public int measureCount() {
            return Math.max(1, (int) Math.ceil(totalQ / barQ - 1e-6));
        }
    }

    // ------------------------------------------------------------ parsing
    private static int letterIdx(char up) {
        switch (up) {
            case 'C': return 0; case 'D': return 1; case 'E': return 2;
            case 'F': return 3; case 'G': return 4; case 'A': return 5; case 'B': return 6;
            default: return -1;
        }
    }

    private static double frac(String s, double dflt) {
        if (s == null) return dflt;
        String[] p = s.trim().split("/");
        try {
            if (p.length == 1) return Double.parseDouble(p[0]);
            return Double.parseDouble(p[0]) / Double.parseDouble(p[1]);
        } catch (Exception e) { return dflt; }
    }

    private static int fifthsFor(String key) {
        if (key == null) return 0;
        String k = key.trim();
        if (k.isEmpty()) return 0;
        char letter = Character.toUpperCase(k.charAt(0));
        int i = 1; String acc = "";
        if (i < k.length() && (k.charAt(i) == '#' || k.charAt(i) == 'b')) { acc = "" + k.charAt(i); i++; }
        String rest = k.substring(i).toLowerCase(java.util.Locale.US);
        boolean minor = rest.startsWith("m") && !rest.startsWith("maj");
        String root = "" + letter + acc;
        if (!minor) {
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
        if (root.equals("D#")) return 6; if (root.equals("D")) return -1;
        if (root.equals("G")) return -2; if (root.equals("C")) return -3;
        if (root.equals("F")) return -4; if (root.equals("Bb")) return -5;
        if (root.equals("Eb")) return -6;
        return 0;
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
        double denominator = slashes == 0 ? 1.0
                : (den.length() > 0 ? Double.parseDouble(den.toString()) : Math.pow(2, slashes));
        out[0] = numerator / denominator;
        return i;
    }

    public static Data parse(String abcText) {
        Data d = new Data();
        Abc abc = Abc.parse(abcText);
        d.key = abc.key == null ? "C" : abc.key;
        d.fifths = fifthsFor(d.key);
        if (abc.bpm != null) d.bpm = abc.bpm.doubleValue();
        if (abc.meter != null) {
            if (abc.meter.equals("C")) { d.meterNum = 4; d.meterDen = 4; }
            else if (abc.meter.equals("C|")) { d.meterNum = 2; d.meterDen = 2; }
            else {
                String[] p = abc.meter.split("/");
                if (p.length == 2) {
                    try { d.meterNum = Integer.parseInt(p[0].trim()); d.meterDen = Integer.parseInt(p[1].trim()); }
                    catch (Exception ignored) {}
                }
            }
        }
        d.barQ = d.meterNum * (4.0 / d.meterDen);

        // v1.30: BOTH voices are parsed (v1.26 dropped voice 2).
        // Voice 1 -> d.notes, voice 2 -> d.notes2 (own staff when the
        // Voice 2 toggle is on). Standalone K:/M: lines in the body
        // become \u0001 sentinels so key/meter changes land at the
        // right tick in parseInto and are recorded in d.segments.
        StringBuilder sb1 = new StringBuilder();
        StringBuilder sb2 = new StringBuilder();
        String firstVoiceId = null;
        int curVoice = 1;
        java.util.LinkedHashSet<String> seenVoices = new java.util.LinkedHashSet<String>();
        for (String line : abc.bodyLines) {
            String t = line.trim();
            if (t.startsWith("V:")) {
                String rest = t.substring(2).trim();
                String id = rest.isEmpty() ? "" : rest.split("\\s+")[0];
                if (firstVoiceId == null) firstVoiceId = id;
                seenVoices.add(id);
                curVoice = id.equals(firstVoiceId) ? 1 : (seenVoices.size() <= 2 ? 2 : 3);
                continue;
            }
            if (t.startsWith("K:") || t.startsWith("M:")) {
                sb1.append('\u0001').append(t).append('\n');
                sb2.append('\u0001').append(t).append('\n');
                continue;
            }
            if (t.matches("^[A-Za-z]:.*")) continue;
            if (curVoice == 1) sb1.append(line).append('\n');
            else if (curVoice == 2) sb2.append(line).append('\n');
        }
        // parseInto needs the unit length: stash via a static-free route
        // — recompute inside using d's barQ-independent fields.
        currentUnitQ = 4.0 * frac(abc.unitLength, 0.125);
        d.totalQ = parseInto(sb1.toString(), d, d.notes, d.chords, true);
        if (!d.notes2.isEmpty()) d.notes2.clear();
        // Voice 2 parse: barQ may have been changed by segments —
        // reset to the header meter first, segments re-apply in order.
        double headerBarQ = d.meterNum * (4.0 / d.meterDen);
        d.barQ = headerBarQ;
        List<ChordMark> chords2 = new ArrayList<ChordMark>();
        double total2 = sb2.length() == 0 ? 0 : parseInto(sb2.toString(), d, d.notes2, chords2, false);
        d.barQ = headerBarQ;
        if (total2 > d.totalQ) d.totalQ = total2;
        if (!d.notes2.isEmpty()) {
            Data v2 = new Data();
            v2.key = d.key; v2.fifths = d.fifths; v2.bpm = d.bpm;
            v2.meterNum = d.meterNum; v2.meterDen = d.meterDen; v2.barQ = d.barQ;
            v2.notes.addAll(d.notes2);
            v2.segments.addAll(d.segments);
            v2.totalQ = total2;
            d.voice2Data = v2;
        }
        return d;
    }

    private static double currentUnitQ = 0.5;

    private static double parseInto(String s, Data d, List<Note> notes, List<ChordMark> chords, boolean recordSegs) {
        double unitQ = currentUnitQ;
        double tick = 0;
        double nextFactor = 1.0, tupletFactor = 1.0;
        int tupletLeft = 0;
        Note lastNote = null;
        boolean pendingTie = false;

        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\u0001') {
                int j = s.indexOf('\n', i); if (j < 0) j = n;
                String f = s.substring(i + 1, j).trim();
                if (recordSegs) {
                    Seg seg = new Seg(); seg.atQ = tick;
                    if (f.startsWith("K:")) { seg.key = f.substring(2).trim(); seg.fifths = fifthsFor(seg.key); }
                    if (f.startsWith("M:")) {
                        if (f.substring(2).trim().equals("C")) { seg.meterNum = 4; seg.meterDen = 4; }
                        else if (f.substring(2).trim().equals("C|")) { seg.meterNum = 2; seg.meterDen = 2; }
                        else { String[] mp = f.substring(2).trim().split("/");
                            if (mp.length == 2) { try { seg.meterNum = Integer.parseInt(mp[0].trim()); seg.meterDen = Integer.parseInt(mp[1].trim()); } catch (Exception ignored) {} } }
                        if (seg.meterNum > 0) d.barQ = seg.meterNum * (4.0 / seg.meterDen);
                    }
                    d.segments.add(seg);
                } else if (f.startsWith("M:")) {
                    // voice 2 must advance with the same bar length
                    String mv = f.substring(2).trim();
                    if (mv.equals("C")) d.barQ = 4; else if (mv.equals("C|")) d.barQ = 4;
                    else { String[] mp = mv.split("/"); if (mp.length == 2) { try { d.barQ = Integer.parseInt(mp[0].trim()) * (4.0 / Integer.parseInt(mp[1].trim())); } catch (Exception ignored) {} } }
                }
                i = j + 1; continue;
            }
            if (c == '%') { while (i < n && s.charAt(i) != '\n') i++; continue; }
            if (c == '"') {
                int j = s.indexOf('"', i + 1);
                if (j < 0) break;
                String name = s.substring(i + 1, j).trim();
                if (name.length() > 0 && Character.isLetter(name.charAt(0)))
                    chords.add(new ChordMark(tick, name));
                i = j + 1; continue;
            }
            if (c == '{') { int j = s.indexOf('}', i + 1); i = (j < 0 ? n : j + 1); continue; }
            if (c == '!' || c == '+') { int j = s.indexOf(c, i + 1); if (j > 0) { i = j + 1; continue; } i++; continue; }
            if (c == '(' && i + 1 < n && Character.isDigit(s.charAt(i + 1))) {
                int num = s.charAt(i + 1) - '0';
                if (num == 3) { tupletLeft = 3; tupletFactor = 2.0 / 3.0; }
                else if (num == 2) { tupletLeft = 2; tupletFactor = 3.0 / 2.0; }
                else if (num == 4) { tupletLeft = 4; tupletFactor = 3.0 / 4.0; }
                i += 2; continue;
            }
            if (c == '|' || c == ':') { i++; continue; }
            if (c == '>') { if (lastNote != null) lastNote.durQ *= 1.5; nextFactor = 0.5; i++; continue; }
            if (c == '<') { if (lastNote != null) lastNote.durQ *= 2.0 / 3.0; nextFactor = 1.5; i++; continue; }
            if (c == '[') {
                if (i + 2 < n && Character.isLetter(s.charAt(i + 1)) && s.charAt(i + 2) == ':') {
                    int j = s.indexOf(']', i + 1);
                    String fld = j > 0 ? s.substring(i + 1, j) : "";
                    if (recordSegs && (fld.startsWith("K:") || fld.startsWith("M:"))) {
                        Seg seg = new Seg(); seg.atQ = tick;
                        if (fld.startsWith("K:")) { seg.key = fld.substring(2).trim(); seg.fifths = fifthsFor(seg.key); }
                        if (fld.startsWith("M:")) {
                            String mv = fld.substring(2).trim();
                            if (mv.equals("C")) { seg.meterNum = 4; seg.meterDen = 4; }
                            else if (mv.equals("C|")) { seg.meterNum = 2; seg.meterDen = 2; }
                            else { String[] mp = mv.split("/"); if (mp.length == 2) { try { seg.meterNum = Integer.parseInt(mp[0].trim()); seg.meterDen = Integer.parseInt(mp[1].trim()); } catch (Exception ignored) {} } }
                            if (seg.meterNum > 0) d.barQ = seg.meterNum * (4.0 / seg.meterDen);
                        }
                        d.segments.add(seg);
                    }
                    i = (j < 0 ? n : j + 1); continue;
                }
                int j = s.indexOf(']', i + 1);
                if (j < 0) break;
                String inner = s.substring(i + 1, j);
                double[] dur = new double[]{1.0};
                int after = readDur(s, j + 1, dur);
                double len = dur[0] * unitQ * nextFactor; nextFactor = 1.0;
                int k = 0;
                while (k < inner.length()) {
                    char nc = inner.charAt(k);
                    int acc = 0; boolean has = false;
                    if (nc == '^') { acc = 1; has = true; k++; if (k < inner.length() && inner.charAt(k) == '^') { acc = 2; k++; } }
                    else if (nc == '_') { acc = -1; has = true; k++; if (k < inner.length() && inner.charAt(k) == '_') { acc = -2; k++; } }
                    else if (nc == '=') { acc = 0; has = true; k++; }
                    if (k >= inner.length()) break;
                    nc = inner.charAt(k);
                    if (!Character.isLetter(nc) || letterIdx(Character.toUpperCase(nc)) < 0) { k++; continue; }
                    Note nt = new Note();
                    nt.rest = false; nt.acc = acc; nt.hasAcc = has;
                    int oct = Character.isLowerCase(nc) ? 5 : 4;
                    nt.step = oct * 7 + letterIdx(Character.toUpperCase(nc));
                    k++;
                    while (k < inner.length() && (inner.charAt(k) == '\'' || inner.charAt(k) == ',')) {
                        nt.step += (inner.charAt(k) == '\'') ? 7 : -7; k++;
                    }
                    while (k < inner.length() && (Character.isDigit(inner.charAt(k)) || inner.charAt(k) == '/')) k++;
                    nt.startQ = tick; nt.durQ = len; nt.tieIn = pendingTie;
                    notes.add(nt); lastNote = nt;
                }
                pendingTie = after < n && s.charAt(after) == '-';
                if (pendingTie) after++;
                tick += len; i = after; continue;
            }
            int acc = 0; boolean has = false;
            int p = i;
            if (c == '^') { acc = 1; has = true; p++; if (p < n && s.charAt(p) == '^') { acc = 2; p++; } }
            else if (c == '_') { acc = -1; has = true; p++; if (p < n && s.charAt(p) == '_') { acc = -2; p++; } }
            else if (c == '=') { acc = 0; has = true; p++; }
            if (p < n && Character.isLetter(s.charAt(p))) {
                char nc = s.charAt(p);
                if (nc == 'Z') {
                    // multi-measure rest (v1.26): count × whole bars.
                    // v1.25 ignored Z, shifting every later note
                    // early by whole bars.
                    double[] zdur = new double[]{1.0};
                    int zafter = readDur(s, p + 1, zdur);
                    Note znt = new Note();
                    znt.rest = true; znt.acc = 0; znt.hasAcc = false;
                    znt.startQ = tick; znt.durQ = zdur[0] * d.barQ; znt.tieIn = false;
                    notes.add(znt);
                    tick += znt.durQ; i = zafter; continue;
                }
                boolean isRest = (nc == 'z' || nc == 'x');
                if (isRest || letterIdx(Character.toUpperCase(nc)) >= 0) {
                    int after = p + 1;
                    int octDelta = 0;
                    while (after < n && (s.charAt(after) == '\'' || s.charAt(after) == ',')) {
                        octDelta += (s.charAt(after) == '\'') ? 7 : -7; after++;
                    }
                    double[] dur = new double[]{1.0};
                    after = readDur(s, after, dur);
                    double f = dur[0] * nextFactor; nextFactor = 1.0;
                    if (tupletLeft > 0) { f *= tupletFactor; tupletLeft--; }
                    double len = f * unitQ;
                    Note nt = new Note();
                    nt.rest = isRest; nt.acc = acc; nt.hasAcc = has;
                    nt.startQ = tick; nt.durQ = len; nt.tieIn = pendingTie && !isRest;
                    if (!isRest) {
                        int oct = Character.isLowerCase(nc) ? 5 : 4;
                        nt.step = oct * 7 + letterIdx(Character.toUpperCase(nc)) + octDelta;
                        lastNote = nt;
                    }
                    notes.add(nt);
                    pendingTie = after < n && s.charAt(after) == '-' && !isRest;
                    if (pendingTie) after++;
                    tick += len; i = after; continue;
                }
            }
            i++;
        }
        return tick;
    }


    // ------------------------------------------------------------ drawing
    static final int INK = Color.rgb(24, 24, 30);
    public static int PINK = Color.rgb(255, 61, 127); // follows the app accent (Settings)
    private static final int MEASURES_PER_SYSTEM = 2;
    /** v1.36: PDF export lays out 4 measures per system (wide page,
     *  matching Rabby's clean reference lead sheet); the phone view
     *  keeps 2 so dense passages stay readable. */
    public static final int MEASURES_PER_SYSTEM_PDF = 4;
    /** v1.36: reserved left margin (in u, 360u = full width) for the
     *  staff label ("VOC" / "INS" since v1.40; the long "…melody"
     *  names before that). Staff lines, clef and music all start
     *  AFTER this margin, so the label can never overlap or be
     *  clipped by the staff. */
    public static final float LABEL_MARGIN_U = 64f;
    /** v1.37: per-staff vertical layout (in u). A system's height is
     *  headroom + staff (4 gaps = 36u) + bottom padding — nothing
     *  more. In v1.36 EVERY staff reserved 27u of headroom and the
     *  system box was 94u while the staff ended at ~63u, so a pair
     *  had ~58u of blank between the vocal staff's bottom line and
     *  the instrumental staff's top line and the sheet read as
     *  floating fragments ("gibberish", Rabby's screenshot).
     *  Now: the vocal staff (chords + tempo live above it) keeps a
     *  24u headroom; the instrumental staff (no chords, no tempo)
     *  gets only 8u; both get 14u of bottom padding for below-staff
     *  notes and ledger lines. Line-to-line gap inside a pair is
     *  then 14 + 8 = 22u, and the extra gap inserted between pairs
     *  (INTER_PAIR_GAP_U) makes pair-to-pair spacing larger.
     *  v1.38: Rabby's v1.37 main-view screenshot still read as
     *  alternating single staves — intra-pair 22u vs inter-pair
     *  (14 pad + 10 extra + 24 headroom) 48u was not distinct
     *  enough at phone scale. Tightened: instrumental headroom
     *  8u → 6u and bottom pad 14u → 12u give an intra-pair
     *  line-to-line gap of 12 + 6 = 18u, and INTER_PAIR_GAP_U
     *  10u → 20u makes the inter-pair line-to-line separation
     *  12 + 20 + 24 = 56u — unmistakably larger than 18u, so a
     *  pair reads as one unit. */
    public static final float HEADROOM_CHORDS_U = 24f;
    public static final float HEADROOM_PLAIN_U = 6f;
    public static final float STAFF_H_U = 36f;
    public static final float BOTTOM_PAD_U = 12f;
    /** Extra space inserted between one pair and the next (in u),
     *  on top of the bottom pad + headroom that already separate
     *  them. v1.37: 10u. v1.38: 20u (see the layout note above). */
    public static final float INTER_PAIR_GAP_U = 20f;
    private static final int[] SHARP_STEPS = {38, 35, 39, 36, 33, 37, 34};
    private static final int[] FLAT_STEPS = {34, 37, 33, 36, 32, 35, 31};

    public static int systemCount(Data d) {
        return systemCount(d, MEASURES_PER_SYSTEM);
    }

    /** v1.36: systems needed at a given measures-per-system. */
    public static int systemCount(Data d, int measuresPerSystem) {
        int mps = Math.max(1, measuresPerSystem);
        return (d.measureCount() + mps - 1) / mps;
    }

    /** Height of one staff system with the given headroom (in u)
     *  for a given drawing width: headroom + 36u staff + 12u pad. */
    public static float systemHeightFor(float headroomU, float widthPx) {
        return (headroomU + STAFF_H_U + BOTTOM_PAD_U) * (widthPx / 360f);
    }

    /** Height of one single staff system (chords headroom — the
     *  vocal staff, and any lone staff) for a given drawing width.
     *  v1.38: 24 + 36 + 12 = 72u (v1.37: 74u, v1.36: 94u). */
    public static float systemHeight(float widthPx) {
        return systemHeightFor(HEADROOM_CHORDS_U, widthPx);
    }

    /** Height of a plain staff system (instrumental staff: 6u
     *  headroom, no chords/tempo): 6 + 36 + 12 = 54u (v1.37: 58u). */
    public static float systemHeightPlain(float widthPx) {
        return systemHeightFor(HEADROOM_PLAIN_U, widthPx);
    }

    /** Height of one paired unit (vocal staff + instrumental
     *  staff, no extra gap between them — the vocal bottom pad and
     *  the instrumental headroom already give an 18u line-to-line
     *  gap, v1.38) for a given drawing width: 72 + 54 = 126u
     *  (v1.37: 132u, v1.36: 192u). */
    public static float pairHeight(float widthPx) {
        return systemHeight(widthPx) + systemHeightPlain(widthPx);
    }

    /** v1.36: the larger gap after a pair, before the next pair. */
    public static float interPairGap(float widthPx) {
        return INTER_PAIR_GAP_U * (widthPx / 360f);
    }

    private static float yForStep(float staffTop, float gap, int step) {
        // bottom line = E4 = step 30
        return staffTop + 4 * gap - (step - 30) * gap / 2f;
    }

    private static void centerText(Canvas c, Paint p, String text, float cx, float cy) {
        Paint.FontMetrics fm = p.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) / 2f;
        Paint old = new Paint(p);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(text, cx, baseline, p);
        p.setTextAlign(old.getTextAlign());
    }

    /** Draws one system. Returns its height.
     *  v1.36 (Rabby's reference lead sheet): staffLabel is the voice
     *  name — "VOC" or "INS" since v1.40 (the full "Vocal melody" /
     *  "Instrumental melody" before that) — drawn on EVERY system
     *  in the reserved left margin (LABEL_MARGIN_U) at 8.5u bold,
     *  vertically centred on the staff. The staff itself starts
     *  after the margin, so
     *  label and staff can never touch. measuresPerSystem is 2 on
     *  the phone, 4 in the PDF. drawTempo (first system, vocal staff
     *  only) centres the tempo over the whole system width, above
     *  the chord row. */
    public static float drawSystem(Canvas c, Data d, int system, float left, float top,
                                   float widthPx, double playheadQ, boolean showChords,
                                   String staffLabel) {
        return drawSystem(c, d, system, left, top, widthPx, playheadQ, showChords,
                staffLabel, MEASURES_PER_SYSTEM, system == 0);
    }

    public static float drawSystem(Canvas c, Data d, int system, float left, float top,
                                   float widthPx, double playheadQ, boolean showChords,
                                   String staffLabel, int measuresPerSystem,
                                   boolean drawTempo) {
        return drawSystem(c, d, system, left, top, widthPx, playheadQ, showChords,
                staffLabel, measuresPerSystem, drawTempo, HEADROOM_CHORDS_U);
    }

    /** v1.37: full form with an explicit headroom (in u). The vocal
     *  staff passes HEADROOM_CHORDS_U (24u — chord symbols and the
     *  centred tempo live above it); the instrumental staff passes
     *  HEADROOM_PLAIN_U (6u — nothing is drawn above it, so the pair
     *  stays tight). The returned height is headroom + 36u staff +
     *  12u bottom pad, matching systemHeightFor(). */
    public static float drawSystem(Canvas c, Data d, int system, float left, float top,
                                   float widthPx, double playheadQ, boolean showChords,
                                   String staffLabel, int measuresPerSystem,
                                   boolean drawTempo, float headroomU) {
        final int mps = Math.max(1, measuresPerSystem);
        float u = widthPx / 360f;
        float gap = 9 * u;
        float staffTop = top + headroomU * u;
        float staffBottom = staffTop + 4 * gap;
        float staffX = left + LABEL_MARGIN_U * u;   // staff lines start here
        float x1 = left + widthPx - 6 * u;
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(INK);

        // staff label — EVERY system, inside the reserved left margin
        // only (x from left+3u to staffX-4u), wrapped to two lines at
        // 8.5u bold and centred vertically on the staff. At 8.5u the
        // longest word, "Instrumental", measures ~53u wide, inside
        // the 57u of usable margin — un-clipped by construction.
        if (staffLabel != null && !staffLabel.isEmpty()) {
            Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
            label.setColor(INK); label.setTextSize(8.5f * u);
            label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            label.setTextAlign(Paint.Align.LEFT);
            Paint.FontMetrics lfm = label.getFontMetrics();
            float lx = left + 3 * u;
            int sp = staffLabel.indexOf(' ');
            if (sp > 0) {
                String line1 = staffLabel.substring(0, sp);
                String line2 = staffLabel.substring(sp + 1);
                float cy1 = staffTop + 1.35f * gap;
                float cy2 = staffTop + 2.75f * gap;
                c.drawText(line1, lx, cy1 - (lfm.ascent + lfm.descent) / 2f, label);
                c.drawText(line2, lx, cy2 - (lfm.ascent + lfm.descent) / 2f, label);
            } else {
                float cy = staffTop + 2 * gap;
                c.drawText(staffLabel, lx, cy - (lfm.ascent + lfm.descent) / 2f, label);
            }
        }

        // clef (stylised treble: spiral on the G line + vertical stroke;
        // v1.33: the detached bottom arc that looked like a stray "C"
        // under the staff is removed — the stroke stays connected)
        Paint clef = new Paint(Paint.ANTI_ALIAS_FLAG);
        clef.setColor(INK); clef.setStyle(Paint.Style.STROKE); clef.setStrokeWidth(1.7f * u);
        float cx = staffX + 11 * u;
        float yG = yForStep(staffTop, gap, 32);
        c.drawLine(cx, staffTop - 5 * u, cx, staffBottom + 6 * u, clef);
        c.drawArc(new RectF(cx - 5.5f * u, yG - 5.5f * u, cx + 5.5f * u, yG + 5.5f * u), -80, 310, false, clef);

        float cur = staffX + 20 * u;
        // key signature — v1.30: the ACTIVE key at this system's first
        // measure (after any mid-song change), not always the opening key.
        int activeFifths = d.fifths;
        {
            double sysStartQ = system * mps * d.barQ;
            for (Seg sg : d.segments) if (sg.key != null && sg.atQ <= sysStartQ + 1e-6) activeFifths = sg.fifths;
        }
        Paint accPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // v1.38: key-signature glyphs 11.5u → 10.5u — in Rabby's
        // v1.37 screenshots the ♯ cluster dominated the staff start.
        // (Note accidentals in drawAccidental keep their own size.)
        accPaint.setColor(INK); accPaint.setTextSize(10.5f * u);
        int nf = Math.abs(activeFifths);
        for (int k = 0; k < nf; k++) {
            int st = activeFifths > 0 ? SHARP_STEPS[k] : FLAT_STEPS[k];
            centerText(c, accPaint, activeFifths > 0 ? "♯" : "♭", cur, yForStep(staffTop, gap, st));
            cur += 5.8f * u;
        }
        if (nf > 0) cur += 3 * u; // clear gap after the signature
        // time signature on first system, and on a system that starts
        // with a meter change (v1.30)
        boolean meterChangeAtStart = false;
        if (system > 0) {
            double sysStartQ2 = system * mps * d.barQ;
            for (Seg sg : d.segments) if (sg.meterNum > 0 && Math.abs(sg.atQ - sysStartQ2) < 1e-6) meterChangeAtStart = true;
        }
        if (system == 0 || meterChangeAtStart) {
            Paint ts = new Paint(Paint.ANTI_ALIAS_FLAG);
            ts.setColor(INK); ts.setTextSize(15 * u); ts.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            cur += 3 * u;
            int amNum = d.meterNum, amDen = d.meterDen;
            if (meterChangeAtStart) {
                double ssq = system * mps * d.barQ;
                for (Seg sg : d.segments) if (sg.meterNum > 0 && Math.abs(sg.atQ - ssq) < 1e-6) { amNum = sg.meterNum; amDen = sg.meterDen; }
            }
            centerText(c, ts, "" + amNum, cur, staffTop + gap);
            centerText(c, ts, "" + amDen, cur, staffTop + 3 * gap);
            cur += 10 * u;
        }
        float musicX = Math.max(cur + 2 * u, staffX + 24 * u);

        // tempo — v1.36: on the first system only, CENTRED over the
        // full system width, above the chord row, exactly as in
        // Rabby's reference. The first chord sits at the left edge of
        // the music area and the tempo sits at the centre, so the two
        // can never collide; the v1.33 left-placement + chord-shift
        // hack is gone. Only the caller-designated staff (the vocal
        // staff of the first pair) passes drawTempo=true.
        if (drawTempo && system == 0) {
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(INK); tp.setTextSize(11 * u); tp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            tp.setTextAlign(Paint.Align.CENTER);
            String bpmText = Math.abs(d.bpm - Math.round(d.bpm)) < 0.05
                    ? String.format(java.util.Locale.US, "%.0f", d.bpm)
                    : String.format(java.util.Locale.US, "%.1f", d.bpm);
            c.drawText("♩ = " + bpmText, left + widthPx / 2f, top + 11 * u, tp);
        }

        // staff lines — v1.36: they start at staffX, AFTER the
        // reserved label margin; they never run under the label.
        Paint line = new Paint();
        line.setColor(INK); line.setStrokeWidth(Math.max(1f, 0.9f * u));
        for (int li = 0; li < 5; li++) {
            float y = staffTop + li * gap;
            c.drawLine(staffX, y, x1, y, line);
        }

        int mStart = system * mps;
        int mEnd = Math.min(d.measureCount(), mStart + mps);
        float avail = x1 - musicX;
        float measW = avail / Math.max(1, (mEnd - mStart));

        // notes per measure
        Note prevDrawn = null; float prevX = 0, prevY = 0;
        // v1.38: right edge of the previously drawn chord label on
        // THIS staff/system (reset per drawSystem call). Two chords
        // in one measure (e.g. Emaj7 then F#) were drawn at their
        // proportional x with no collision check, so the second
        // label started inside the first label's text and they
        // merged into one word — "Emaj7F#" in Rabby's screenshot.
        float prevChordRight = Float.NEGATIVE_INFINITY;
        for (int m = mStart; m < mEnd; m++) {
            float mx = musicX + (m - mStart) * measW;
            double mFrom = m * d.barQ, mTo = mFrom + d.barQ;
            // v1.30: a key/meter change inside this system (not at its
            // start) is drawn at this measure's start.
            if (m > mStart || system > 0) {
                for (Seg sg : d.segments) {
                    if (Math.abs(sg.atQ - mFrom) < 1e-6 && sg.key != null) {
                        Paint kp = new Paint(Paint.ANTI_ALIAS_FLAG);
                        // v1.38: same key-signature glyph size as
                        // the system-start signature (10.5u).
                        kp.setColor(INK); kp.setTextSize(10.5f * u);
                        int nf2 = Math.abs(sg.fifths);
                        float kx = mx + 2 * u;
                        if (nf2 == 0) centerText(c, kp, "♮", kx, yForStep(staffTop, gap, 34));
                        for (int k2 = 0; k2 < nf2; k2++) {
                            int st2 = sg.fifths > 0 ? SHARP_STEPS[k2] : FLAT_STEPS[k2];
                            centerText(c, kp, sg.fifths > 0 ? "♯" : "♭", kx, yForStep(staffTop, gap, st2));
                            kx += 5.5f * u;
                        }
                    }
                    if (Math.abs(sg.atQ - mFrom) < 1e-6 && sg.meterNum > 0 && m != mStart) {
                        Paint tp2 = new Paint(Paint.ANTI_ALIAS_FLAG);
                        tp2.setColor(INK); tp2.setTextSize(12 * u); tp2.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        centerText(c, tp2, "" + sg.meterNum, mx + 4 * u, staffTop + gap);
                        centerText(c, tp2, "" + sg.meterDen, mx + 4 * u, staffTop + 3 * gap);
                    }
                }
            }
            // chord labels
            if (showChords) {
                Paint cp = new Paint(Paint.ANTI_ALIAS_FLAG);
                cp.setColor(INK); cp.setTextSize(10.5f * u);
                cp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                for (ChordMark cm : d.chords) {
                    if (cm.atQ >= mFrom - 1e-6 && cm.atQ < mTo - 1e-6) {
                        float chx = mx + (float) ((cm.atQ - mFrom) / d.barQ) * measW + 2 * u;
                        // v1.38 collision rule: never start inside
                        // the previous label — shift right so a
                        // visible gap of at least 3u remains. A
                        // shifted label may run past the staff's
                        // right edge (x1) into the margin, but its
                        // start is capped at x1 + its own text
                        // width; it is never moved backwards past
                        // its proportional x by the cap in practice
                        // (the cap only binds when the label already
                        // starts beyond the staff edge) and never
                        // dropped.
                        float chw = cp.measureText(cm.name);
                        if (chx < prevChordRight + 3 * u) chx = prevChordRight + 3 * u;
                        float maxChx = x1 + chw;
                        if (chx > maxChx) chx = maxChx;
                        c.drawText(cm.name, chx, staffTop - 7 * u, cp);
                        prevChordRight = chx + chw;
                    }
                }
            }
            // collect events of this measure
            List<Note> evs = new ArrayList<Note>();
            for (Note nt : d.notes) if (nt.startQ >= mFrom - 1e-6 && nt.startQ < mTo - 1e-6) evs.add(nt);
            // beam groups: consecutive short notes
            int gi = 0;
            while (gi < evs.size()) {
                Note nt = evs.get(gi);
                float nx = mx + (float) ((nt.startQ - mFrom) / d.barQ) * measW + 6 * u;
                if (!nt.rest && nt.durQ <= 0.51) {
                    int gj = gi;
                    while (gj + 1 < evs.size() && !evs.get(gj + 1).rest && evs.get(gj + 1).durQ <= 0.51) gj++;
                    if (gj > gi) {
                        // beamed group gi..gj — v1.37: SLANTED beam.
                        // v1.36 used ONE flat beamY for the whole
                        // group, so when a group mixed high and low
                        // notes the low notes hung from the flat beam
                        // on extremely long stems and the group read
                        // as gibberish (Rabby's screenshot). Now the
                        // beam follows the first→last notes' ideal
                        // stem ends, its slope clamped to ±10u across
                        // the group, and the whole beam is shifted
                        // just enough that no stem in the group is
                        // shorter than the standard 30u stem.
                        int cnt = gj - gi + 1;
                        boolean up = true;
                        float[] xs = new float[cnt];
                        float[] ends = new float[cnt];   // ideal stem end per note
                        for (int k = gi; k <= gj; k++) {
                            Note bn = evs.get(k);
                            xs[k - gi] = mx + (float) ((bn.startQ - mFrom) / d.barQ) * measW + 6 * u;
                            if (bn.step >= 34) up = false;
                        }
                        for (int k = gi; k <= gj; k++) {
                            Note bn = evs.get(k);
                            float by = yForStep(staffTop, gap, bn.step);
                            ends[k - gi] = up ? by - 30 * u : by + 30 * u;
                        }
                        float spanX = xs[cnt - 1] - xs[0];
                        float slant = 0;
                        if (spanX > 1f) {
                            slant = ends[cnt - 1] - ends[0];
                            float maxSlant = 10 * u;
                            if (slant > maxSlant) slant = maxSlant;
                            if (slant < -maxSlant) slant = -maxSlant;
                        }
                        // Beam reference Y at the first note's stem:
                        // for up-stems the beam's TOP edge (stems reach
                        // its bottom edge), for down-stems its BOTTOM
                        // edge (stems reach its top edge) — the same
                        // convention the flat beam used. Shift so every
                        // note's beam Y stays at/past its ideal end.
                        float beamY0;
                        if (up) {
                            beamY0 = Float.MAX_VALUE;
                            for (int k = 0; k < cnt; k++) {
                                float t = spanX > 1f ? (xs[k] - xs[0]) / spanX : 0;
                                beamY0 = Math.min(beamY0, ends[k] - slant * t);
                            }
                        } else {
                            beamY0 = -Float.MAX_VALUE;
                            for (int k = 0; k < cnt; k++) {
                                float t = spanX > 1f ? (xs[k] - xs[0]) / spanX : 0;
                                beamY0 = Math.max(beamY0, ends[k] - slant * t);
                            }
                        }
                        float thick = 3.4f * u;
                        float sx0 = up ? xs[0] + 4.9f * u : xs[0] - 4.9f * u;
                        float sx1 = up ? xs[cnt - 1] + 4.9f * u : xs[cnt - 1] - 4.9f * u;
                        float beamY1 = beamY0 + slant;
                        Paint bp = new Paint(); bp.setColor(INK);
                        Path beamPath = new Path();
                        if (up) {
                            beamPath.moveTo(sx0, beamY0);
                            beamPath.lineTo(sx1, beamY1);
                            beamPath.lineTo(sx1, beamY1 + thick);
                            beamPath.lineTo(sx0, beamY0 + thick);
                        } else {
                            beamPath.moveTo(sx0, beamY0 - thick);
                            beamPath.lineTo(sx1, beamY1 - thick);
                            beamPath.lineTo(sx1, beamY1);
                            beamPath.lineTo(sx0, beamY0);
                        }
                        beamPath.close();
                        c.drawPath(beamPath, bp);
                        for (int k = gi; k <= gj; k++) {
                            Note bn = evs.get(k);
                            float by = yForStep(staffTop, gap, bn.step);
                            drawNoteHead(c, u, xs[k - gi], by, true);
                            drawLedger(c, line, u, xs[k - gi], staffTop, gap, bn.step);
                            drawAccidental(c, u, xs[k - gi], by, bn);
                            float stemX = up ? xs[k - gi] + 4.9f * u : xs[k - gi] - 4.9f * u;
                            float t = spanX > 1f ? (xs[k - gi] - xs[0]) / spanX : 0;
                            float beamYAt = beamY0 + slant * t;
                            c.drawLine(stemX, by, stemX, beamYAt + (up ? thick : -thick), line);
                            if (bn.tieIn && prevDrawn != null && prevDrawn.step == bn.step)
                                drawTie(c, u, prevX, prevY, xs[k - gi], by, up);
                            prevDrawn = bn; prevX = xs[k - gi]; prevY = by;
                        }
                        gi = gj + 1;
                        continue;
                    }
                }
                // single event
                if (nt.rest) {
                    drawRest(c, u, nx, staffTop, gap, nt.durQ);
                } else {
                    float ny = yForStep(staffTop, gap, nt.step);
                    boolean filled = nt.durQ < 1.99;
                    drawNoteHead(c, u, nx, ny, filled);
                    drawLedger(c, line, u, nx, staffTop, gap, nt.step);
                    drawAccidental(c, u, nx, ny, nt);
                    if (nt.durQ < 3.99) {
                        boolean up = nt.step < 34;
                        float stemX = up ? nx + 4.9f * u : nx - 4.9f * u;
                        float stemEnd = up ? ny - 30 * u : ny + 30 * u;
                        c.drawLine(stemX, ny, stemX, stemEnd, line);
                        if (nt.durQ <= 0.51) { // flag
                            Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);
                            fp.setColor(INK); fp.setStyle(Paint.Style.STROKE); fp.setStrokeWidth(1.6f * u);
                            Path fl = new Path();
                            fl.moveTo(stemX, stemEnd);
                            if (up) fl.quadTo(stemX + 7 * u, stemEnd + 5 * u, stemX + 1.5f * u, stemEnd + 12 * u);
                            else fl.quadTo(stemX + 7 * u, stemEnd - 5 * u, stemX + 1.5f * u, stemEnd - 12 * u);
                            c.drawPath(fl, fp);
                        }
                    }
                    if (nt.tieIn && prevDrawn != null && prevDrawn.step == nt.step)
                        drawTie(c, u, prevX, prevY, nx, ny, nt.step < 34);
                    prevDrawn = nt; prevX = nx; prevY = ny;
                }
                gi++;
            }
            // bar line
            float bx = mx + measW;
            c.drawLine(bx, staffTop, bx, staffBottom, line);
            if (m == d.measureCount() - 1) {
                c.drawLine(bx - 3.5f * u, staffTop, bx - 3.5f * u, staffBottom, line);
                Paint fat = new Paint(); fat.setColor(INK);
                c.drawRect(bx - 2.2f * u, staffTop, bx, staffBottom, fat);
            }
        }

        // playhead
        if (playheadQ >= 0) {
            int pm = (int) (playheadQ / d.barQ);
            if (pm >= mStart && pm < mEnd) {
                float mx = musicX + (pm - mStart) * measW;
                float px = mx + (float) ((playheadQ - pm * d.barQ) / d.barQ) * measW;
                Paint pp = new Paint(); pp.setColor(PINK); pp.setStrokeWidth(2 * u);
                c.drawLine(px, staffTop - 16 * u, px, staffBottom + 4 * u, pp);
            }
        }
        return (headroomU + STAFF_H_U + BOTTOM_PAD_U) * u;
    }

    private static void drawNoteHead(Canvas c, float u, float x, float y, boolean filled) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF o = new RectF(x - 5.4f * u, y - 3.9f * u, x + 5.4f * u, y + 3.9f * u);
        c.save(); c.rotate(-18, x, y);
        if (filled) {
            p.setColor(INK); p.setStyle(Paint.Style.FILL);
            c.drawOval(o, p);
        } else {
            p.setColor(Color.WHITE); p.setStyle(Paint.Style.FILL);
            c.drawOval(o, p);
            p.setColor(INK); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * u);
            c.drawOval(o, p);
        }
        c.restore();
    }

    private static void drawLedger(Canvas c, Paint line, float u, float x, float staffTop, float gap, int step) {
        for (int st = 40; st <= step; st += 2) {
            float y = yForStep(staffTop, gap, st);
            c.drawLine(x - 9 * u, y, x + 9 * u, y, line);
        }
        for (int st = 28; st >= step; st -= 2) {
            float y = yForStep(staffTop, gap, st);
            c.drawLine(x - 9 * u, y, x + 9 * u, y, line);
        }
    }

    private static void drawAccidental(Canvas c, float u, float x, float y, Note nt) {
        if (!nt.hasAcc) return;
        String g = nt.acc > 0 ? (nt.acc == 2 ? "x" : "#") : (nt.acc < 0 ? "♭" : "♮");
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(INK); p.setTextSize(12.5f * u);
        centerText(c, p, g, x - 11 * u, y);
    }

    private static void drawTie(Canvas c, float u, float x0, float y0, float x1, float y1, boolean above) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(INK); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.2f * u);
        Path path = new Path();
        float off = above ? -8 * u : 8 * u;
        path.moveTo(x0 + 3 * u, y0 + off * 0.4f);
        path.quadTo((x0 + x1) / 2f, Math.min(y0, y1) + off, x1 - 3 * u, y1 + off * 0.4f);
        c.drawPath(path, p);
    }

    private static void drawRest(Canvas c, float u, float x, float staffTop, float gap, double durQ) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(INK);
        if (durQ >= 3.5) { // whole rest: block hanging from 4th line (D5, step 36)
            float y = yForStep(staffTop, gap, 36);
            c.drawRect(x - 4.5f * u, y, x + 4.5f * u, y + 3.6f * u, p);
        } else if (durQ >= 1.5) { // half rest: block on middle line (B4, step 34)
            float y = yForStep(staffTop, gap, 34);
            c.drawRect(x - 4.5f * u, y - 3.6f * u, x + 4.5f * u, y, p);
        } else if (durQ >= 0.75) { // quarter rest: zigzag
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * u); p.setStrokeCap(Paint.Cap.ROUND);
            float cy = staffTop + 2 * gap;
            Path path = new Path();
            path.moveTo(x - 2 * u, cy - 9 * u);
            path.lineTo(x + 3.5f * u, cy - 3 * u);
            path.lineTo(x - 3 * u, cy + 1 * u);
            path.quadTo(x + 4 * u, cy + 5 * u, x - 1 * u, cy + 9.5f * u);
            c.drawPath(path, p);
        } else { // eighth rest: dot + slash
            float cy = staffTop + 1.6f * gap;
            c.drawCircle(x + 1.5f * u, cy, 2.1f * u, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.7f * u);
            c.drawLine(x + 2.5f * u, cy - 1 * u, x - 2.5f * u, cy + 11 * u, p);
        }
    }

    // ------------------------------------------------------------ view
    private Data data;
    private boolean showChords = true;
    private boolean showVoice2 = false;
    private double playheadQ = -1;
    /** v1.37: when > 0, onMeasure uses this width instead of the
     *  measure spec's size. The full-screen viewer renders the score
     *  at viewportWidth × zoom — wider than the screen when zoomed —
     *  and a plain AT_MOST measure pass from the scroll container
     *  would otherwise clamp the view back to the viewport width and
     *  silently undo the zoom. All drawing scales from the measured
     *  width (u = width/360), so a forced wider measure is a true
     *  vector re-render, not a bitmap stretch. */
    private int forcedWidthPx = 0;

    public void setForcedWidthPx(int px) {
        forcedWidthPx = Math.max(0, px);
        requestLayout();
        invalidate();
    }

    public void setShowVoice2(boolean on) { showVoice2 = on; requestLayout(); invalidate(); }
    public boolean showVoice2() { return showVoice2; }
    public boolean showChords() { return showChords; }

    /** v1.37: a second ScoreView rendering the SAME already-parsed
     *  score with the same visibility state (chords on/off, voice 2
     *  on/off) — used by the full-screen viewer so it shows exactly
     *  what the main score card shows, without re-parsing the ABC.
     *  Playhead is not carried over (the viewer is for reading). */
    public ScoreView viewerCopy(Context ctx) {
        ScoreView v = new ScoreView(ctx);
        v.data = data;
        v.showChords = showChords;
        v.showVoice2 = showVoice2;
        return v;
    }
    public boolean hasVoice2() { return data != null && data.voice2Data != null && !data.voice2Data.notes.isEmpty(); }

    public ScoreView(Context ctx) { super(ctx); }

    public void setScore(String abcText, boolean chords) {
        data = parse(abcText);
        showChords = chords;
        playheadQ = -1;
        requestLayout();
        invalidate();
    }

    public void setPlayheadQ(double q) {
        playheadQ = q;
        invalidate();
    }

    public Data data() { return data; }
    public boolean hasScore() { return data != null && !data.notes.isEmpty(); }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = forcedWidthPx > 0 ? forcedWidthPx : MeasureSpec.getSize(wSpec);
        int systems = data == null ? 1 : Math.max(1, systemCount(data));
        boolean v2 = showVoice2 && hasVoice2();
        // v1.36: with voice 2 on, each system is a PAIR (vocal +
        // instrumental) and pairs are separated by the larger
        // inter-pair gap; single-voice layout is unchanged.
        float h;
        if (v2) {
            h = systems * pairHeight(w)
                    + Math.max(0, systems - 1) * interPairGap(w)
                    + 10 * (w / 360f);
        } else {
            h = systems * systemHeight(w) + 10 * (w / 360f);
        }
        setMeasuredDimension(w, Math.round(h));
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (data == null) return;
        float w = getWidth();
        int systems = systemCount(data);
        boolean v2 = showVoice2 && hasVoice2();
        // v1.36: paired layout — the vocal and instrumental staves of
        // a system are drawn as one unit with the same left, width and
        // measures-per-system, so their barlines line up vertically.
        // v1.37: the instrumental staff follows the vocal staff
        // immediately (its top = vocal top + vocal system height);
        // the tightened per-staff headrooms/padding inside
        // drawSystem provide the line-to-line gap (18u, v1.38).
        float stride = v2 ? pairHeight(w) + interPairGap(w) : systemHeight(w);
        for (int sIdx = 0; sIdx < systems; sIdx++) {
            float y = 4 * (w / 360f) + sIdx * stride;
            drawSystem(c, data, sIdx, 0, y, w, playheadQ, showChords,
                    "VOC", MEASURES_PER_SYSTEM, sIdx == 0,
                    HEADROOM_CHORDS_U);
            if (v2) {
                drawSystem(c, data.voice2Data, sIdx, 0,
                        y + systemHeight(w), w, playheadQ, false,
                        "INS", MEASURES_PER_SYSTEM, false,
                        HEADROOM_PLAIN_U);
            }
        }
    }
}
