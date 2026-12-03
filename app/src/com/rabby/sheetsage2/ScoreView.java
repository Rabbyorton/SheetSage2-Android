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

    public static class Data {
        public String key = "C";
        public int meterNum = 4, meterDen = 4;
        public double bpm = 120;
        public int fifths = 0;
        public double barQ = 4;   // quarter beats per measure
        public double totalQ = 0;
        public final List<Note> notes = new ArrayList<Note>();
        public final List<ChordMark> chords = new ArrayList<ChordMark>();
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
        double unitQ = 4.0 * frac(abc.unitLength, 0.125); // L unit in quarter beats

        // First voice only (v1.26): the engine writes two simultaneous
        // voices (V: Vocal, V: Ins) interleaved group by group. The
        // staff shows the first voice; v1.25 concatenated both voices
        // end-to-end, doubling the score with the instrumental notes
        // in the wrong places.
        StringBuilder sb = new StringBuilder();
        String firstVoiceId = null;
        boolean inFirstVoice = true;
        for (String line : abc.bodyLines) {
            String t = line.trim();
            if (t.startsWith("V:")) {
                String rest = t.substring(2).trim();
                String id = rest.isEmpty() ? "" : rest.split("\\s+")[0];
                if (firstVoiceId == null) firstVoiceId = id;
                inFirstVoice = id.equals(firstVoiceId);
                continue;
            }
            if (t.matches("^[A-Za-z]:.*")) continue;
            if (!inFirstVoice) continue;
            sb.append(line).append('\n');
        }
        String s = sb.toString();
        double tick = 0;
        double nextFactor = 1.0, tupletFactor = 1.0;
        int tupletLeft = 0;
        Note lastNote = null;
        boolean pendingTie = false;

        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '%') { while (i < n && s.charAt(i) != '\n') i++; continue; }
            if (c == '"') {
                int j = s.indexOf('"', i + 1);
                if (j < 0) break;
                String name = s.substring(i + 1, j).trim();
                if (name.length() > 0 && Character.isLetter(name.charAt(0)))
                    d.chords.add(new ChordMark(tick, name));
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
                    int j = s.indexOf(']', i + 1); i = (j < 0 ? n : j + 1); continue;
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
                    d.notes.add(nt); lastNote = nt;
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
                    d.notes.add(znt);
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
                    d.notes.add(nt);
                    pendingTie = after < n && s.charAt(after) == '-' && !isRest;
                    if (pendingTie) after++;
                    tick += len; i = after; continue;
                }
            }
            i++;
        }
        d.totalQ = tick;
        return d;
    }

    // ------------------------------------------------------------ drawing
    static final int INK = Color.rgb(24, 24, 30);
    public static int PINK = Color.rgb(255, 61, 127); // follows the app accent (Settings)
    private static final int MEASURES_PER_SYSTEM = 2;
    private static final int[] SHARP_STEPS = {38, 35, 39, 36, 33, 37, 34};
    private static final int[] FLAT_STEPS = {34, 37, 33, 36, 32, 35, 31};

    public static int systemCount(Data d) {
        return (d.measureCount() + MEASURES_PER_SYSTEM - 1) / MEASURES_PER_SYSTEM;
    }

    /** Height of one system for a given drawing width. */
    public static float systemHeight(float widthPx) {
        float u = widthPx / 360f;
        return 84 * u;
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

    /** Draws one system (2 measures). Returns its height. */
    public static float drawSystem(Canvas c, Data d, int system, float left, float top,
                                   float widthPx, double playheadQ, boolean showChords) {
        float u = widthPx / 360f;
        float gap = 9 * u;
        float staffTop = top + 22 * u;
        float staffBottom = staffTop + 4 * gap;
        float x0 = left + 46 * u;              // after "Melody" label + clef
        float x1 = left + widthPx - 6 * u;
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(INK);

        // staff label
        Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        label.setColor(INK); label.setTextSize(9.5f * u);
        centerText(c, label, "Melody", left + 15 * u, staffTop + 2 * gap);

        // clef (stylised treble: spiral on the G line + vertical stroke)
        Paint clef = new Paint(Paint.ANTI_ALIAS_FLAG);
        clef.setColor(INK); clef.setStyle(Paint.Style.STROKE); clef.setStrokeWidth(1.7f * u);
        float cx = x0 - 26 * u;
        float yG = yForStep(staffTop, gap, 32);
        c.drawLine(cx, staffTop - 5 * u, cx, staffBottom + 6 * u, clef);
        c.drawArc(new RectF(cx - 5.5f * u, yG - 5.5f * u, cx + 5.5f * u, yG + 5.5f * u), -80, 310, false, clef);
        c.drawArc(new RectF(cx - 3.4f * u, staffBottom + 1 * u, cx + 3.4f * u, staffBottom + 8.5f * u), 20, 300, false, clef);

        float cur = x0 - 15 * u;
        // key signature
        Paint accPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        accPaint.setColor(INK); accPaint.setTextSize(13 * u);
        int nf = Math.abs(d.fifths);
        for (int k = 0; k < nf; k++) {
            int st = d.fifths > 0 ? SHARP_STEPS[k] : FLAT_STEPS[k];
            centerText(c, accPaint, d.fifths > 0 ? "#" : "♭", cur, yForStep(staffTop, gap, st));
            cur += 6.5f * u;
        }
        // time signature on first system
        if (system == 0) {
            Paint ts = new Paint(Paint.ANTI_ALIAS_FLAG);
            ts.setColor(INK); ts.setTextSize(15 * u); ts.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            cur += 4 * u;
            centerText(c, ts, "" + d.meterNum, cur, staffTop + gap);
            centerText(c, ts, "" + d.meterDen, cur, staffTop + 3 * gap);
            cur += 10 * u;
        }
        float musicX = Math.max(cur + 2 * u, x0 + 2 * u);

        // tempo on first system
        if (system == 0) {
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(INK); tp.setTextSize(11 * u); tp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            float tx = musicX;
            // quarter-note glyph
            Paint head = new Paint(Paint.ANTI_ALIAS_FLAG); head.setColor(INK);
            c.save(); c.rotate(-18, tx + 3 * u, top + 9 * u);
            c.drawOval(new RectF(tx, top + 6.5f * u, tx + 6 * u, top + 11.5f * u), head); c.restore();
            c.drawLine(tx + 5.6f * u, top + 8 * u, tx + 5.6f * u, top - 6 * u + 8 * u, head);
            String bpmText = "= " + (Math.abs(d.bpm - Math.round(d.bpm)) < 0.05
                    ? String.format(java.util.Locale.US, "%.0f", d.bpm)
                    : String.format(java.util.Locale.US, "%.1f", d.bpm));
            c.drawText(bpmText, tx + 9 * u, top + 11 * u, tp);
        }

        // staff lines
        Paint line = new Paint();
        line.setColor(INK); line.setStrokeWidth(Math.max(1f, 0.9f * u));
        for (int li = 0; li < 5; li++) {
            float y = staffTop + li * gap;
            c.drawLine(x0 - 34 * u, y, x1, y, line);
        }

        int mStart = system * MEASURES_PER_SYSTEM;
        int mEnd = Math.min(d.measureCount(), mStart + MEASURES_PER_SYSTEM);
        float avail = x1 - musicX;
        float measW = avail / Math.max(1, (mEnd - mStart));

        // notes per measure
        Note prevDrawn = null; float prevX = 0, prevY = 0;
        for (int m = mStart; m < mEnd; m++) {
            float mx = musicX + (m - mStart) * measW;
            double mFrom = m * d.barQ, mTo = mFrom + d.barQ;
            // chord labels
            if (showChords) {
                Paint cp = new Paint(Paint.ANTI_ALIAS_FLAG);
                cp.setColor(INK); cp.setTextSize(10.5f * u);
                cp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                for (ChordMark cm : d.chords) {
                    if (cm.atQ >= mFrom - 1e-6 && cm.atQ < mTo - 1e-6) {
                        float chx = mx + (float) ((cm.atQ - mFrom) / d.barQ) * measW + 2 * u;
                        c.drawText(cm.name, chx, staffTop - 7 * u, cp);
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
                        // beamed group gi..gj
                        boolean up = true;
                        float beamY = Float.MAX_VALUE;
                        float[] xs = new float[gj - gi + 1];
                        for (int k = gi; k <= gj; k++) {
                            Note bn = evs.get(k);
                            float bx = mx + (float) ((bn.startQ - mFrom) / d.barQ) * measW + 6 * u;
                            xs[k - gi] = bx;
                            float by = yForStep(staffTop, gap, bn.step);
                            if (bn.step >= 34) up = false;
                            float stemEnd = up ? by - 30 * u : by + 30 * u;
                            if (up) beamY = Math.min(beamY, stemEnd); else beamY = Math.max(beamY == Float.MAX_VALUE ? stemEnd : beamY, stemEnd);
                        }
                        if (!up && beamY == Float.MAX_VALUE) beamY = 0;
                        Paint bp = new Paint(); bp.setColor(INK);
                        float sx0 = up ? xs[0] + 4.9f * u : xs[0] - 4.9f * u;
                        float sx1 = up ? xs[xs.length - 1] + 4.9f * u : xs[xs.length - 1] - 4.9f * u;
                        c.drawRect(Math.min(sx0, sx1), up ? beamY : beamY - 3.4f * u,
                                Math.max(sx0, sx1), up ? beamY + 3.4f * u : beamY, bp);
                        for (int k = gi; k <= gj; k++) {
                            Note bn = evs.get(k);
                            float by = yForStep(staffTop, gap, bn.step);
                            drawNoteHead(c, u, xs[k - gi], by, true);
                            drawLedger(c, line, u, xs[k - gi], staffTop, gap, bn.step);
                            drawAccidental(c, u, xs[k - gi], by, bn);
                            float stemX = up ? xs[k - gi] + 4.9f * u : xs[k - gi] - 4.9f * u;
                            c.drawLine(stemX, by, stemX, beamY + (up ? 3.4f * u : -3.4f * u), line);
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
        return 84 * u;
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
    private double playheadQ = -1;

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
        int w = MeasureSpec.getSize(wSpec);
        int systems = data == null ? 1 : Math.max(1, systemCount(data));
        int h = Math.round(systems * systemHeight(w)) + Math.round(10 * (w / 360f));
        setMeasuredDimension(w, h);
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (data == null) return;
        float w = getWidth();
        int systems = systemCount(data);
        for (int sIdx = 0; sIdx < systems; sIdx++) {
            drawSystem(c, data, sIdx, 0, 4 * (w / 360f) + sIdx * systemHeight(w), w, playheadQ, showChords);
        }
    }
}
