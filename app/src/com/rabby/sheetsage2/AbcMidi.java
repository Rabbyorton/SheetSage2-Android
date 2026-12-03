package com.rabby.sheetsage2;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Pragmatic ABC -> MIDI converter for SheetSage2's machine-generated
 *  scores. Produces a type-1 SMF: conductor track (tempo/time sig),
 *  melody track (the ABC notes), chord track (from "Am"-style chord
 *  annotations, root-position triads/sevenths below the melody).
 *  Handles: key signatures, inline accidentals (bar-scoped), octaves,
 *  durations (2, /2, 3/2), rests, ties, broken rhythm (> <), tuplets
 *  (3, chords [CEG], grace-note groups (skipped), repeats (played
 *  once, not looped). Good enough for a faithful preview/reference
 *  MIDI — not a full ABC engraving engine. */
public class AbcMidi {

    static final int TPQ = 480;

    static class Ev {
        long start, end; int pitch, vel;
        Ev(long s, long e, int p, int v) { start = s; end = e; pitch = p; vel = v; }
    }

    public static boolean convert(String abcText, File outFile) {
        return convert(abcText, outFile, 0, true);
    }

    /** transpose: semitones added to the melody track only (Voice ±8va);
     *  includeChords: false gives a melody-only file (Instrumental listen). */
    public static boolean convert(String abcText, File outFile, int transpose, boolean includeChords) {
        try {
            Abc abc = Abc.parse(abcText);
            List<Ev> melody = new ArrayList<Ev>();
            List<Ev> chords = new ArrayList<Ev>();
            parseBody(abc, melody, chords);
            if (melody.isEmpty() && chords.isEmpty()) return false;
            if (transpose != 0) {
                for (Ev e : melody) e.pitch = Math.max(0, Math.min(127, e.pitch + transpose));
            }
            if (!includeChords) chords.clear();
            double bpm = abc.bpm != null ? abc.bpm.doubleValue() : 120.0;
            int[] meter = parseMeter(abc.meter);
            byte[] smf = buildSmf(melody, chords, bpm, meter[0], meter[1]);
            FileOutputStream fos = new FileOutputStream(outFile);
            fos.write(smf);
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------ parsing
    private static int[] parseMeter(String m) {
        if (m != null) {
            if (m.equals("C")) return new int[]{4, 4};
            if (m.equals("C|")) return new int[]{2, 2};
            String[] p = m.split("/");
            if (p.length == 2) {
                try { return new int[]{Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim())}; }
                catch (Exception ignored) {}
            }
        }
        return new int[]{4, 4};
    }

    private static double parseFraction(String s, double dflt) {
        if (s == null) return dflt;
        String[] p = s.trim().split("/");
        try {
            if (p.length == 1) return Double.parseDouble(p[0]);
            return Double.parseDouble(p[0]) / Double.parseDouble(p[1]);
        } catch (Exception e) { return dflt; }
    }

    /** letter -> semitone offset within octave (natural notes). */
    private static int natural(char c) {
        switch (Character.toUpperCase(c)) {
            case 'C': return 0; case 'D': return 2; case 'E': return 4;
            case 'F': return 5; case 'G': return 7; case 'A': return 9;
            case 'B': return 11; default: return -1;
        }
    }

    /** Key-signature accidentals: letter -> +1/-1. */
    private static Map<Character, Integer> keySignature(String key) {
        Map<Character, Integer> map = new HashMap<Character, Integer>();
        if (key == null) return map;
        String k = key.trim();
        boolean minor = false;
        String tonic = k;
        // forms: "C", "Bmaj", "Emin", "F#m", "Eb", "A minor"...
        String low = k.toLowerCase(java.util.Locale.US);
        if (low.endsWith("min")) { minor = true; tonic = k.substring(0, k.length() - 3); }
        else if (low.endsWith("m") && k.length() > 1 && !low.endsWith("maj")) { minor = true; tonic = k.substring(0, k.length() - 1); }
        else if (low.endsWith("maj")) { tonic = k.substring(0, k.length() - 3); }
        tonic = tonic.trim();
        // circle of fifths positions for major tonics
        String[] majors = {"Cb","Gb","Db","Ab","Eb","Bb","F","C","G","D","A","E","B","F#","C#"};
        int fifths = -99;
        for (int i = 0; i < majors.length; i++) if (majors[i].equals(tonic)) fifths = i - 7;
        if (fifths == -99 && minor) {
            // relative major is a minor third up
            String[] minors = {"Ab","Eb","Bb","F","C","G","D","A","E","B","F#","C#","G#","D#","A#"};
            String[] relMaj = {"Cb","Gb","Db","Ab","Eb","Bb","F","C","G","D","A","E","B","F#","C#"};
            for (int i = 0; i < minors.length; i++) if (minors[i].equals(tonic)) {
                for (int j = 0; j < majors.length; j++) if (majors[j].equals(relMaj[i])) fifths = j - 7;
            }
        }
        if (fifths == -99) fifths = 0;
        char[] sharpOrder = {'F','C','G','D','A','E','B'};
        char[] flatOrder = {'B','E','A','D','G','C','F'};
        if (fifths > 0) for (int i = 0; i < fifths && i < 7; i++) map.put(sharpOrder[i], 1);
        if (fifths < 0) for (int i = 0; i < -fifths && i < 7; i++) map.put(flatOrder[i], -1);
        return map;
    }

    private static void parseBody(Abc abc, List<Ev> melody, List<Ev> chords) {
        double unit = parseFraction(abc.unitLength, 0.125); // in whole notes
        long unitTicks = Math.round(TPQ * 4 * unit);        // quarter = 480
        Map<Character, Integer> keySig = keySignature(abc.key);
        int[] meter = parseMeter(abc.meter);
        long barTicks = Math.round(TPQ * 4.0 * meter[0] / meter[1]);

        StringBuilder sb = new StringBuilder();
        for (String line : abc.bodyLines) {
            String t = line.trim();
            if (t.matches("^[A-Za-z]:.*")) continue; // inline field line (V:, w: ...)
            sb.append(line).append('\n');
        }
        String s = sb.toString();

        long tick = 0;
        Map<Character, Integer> barAcc = new HashMap<Character, Integer>();
        List<long[]> chordMarks = new ArrayList<long[]>(); // tick, index into names
        List<String> chordNames = new ArrayList<String>();
        Ev lastMelody = null;
        int pendingTiePitch = -1;
        double nextFactor = 1.0;
        int tupletLeft = 0;
        double tupletFactor = 1.0;

        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '%') { while (i < n && s.charAt(i) != '\n') i++; continue; }
            if (c == '"') {
                int j = s.indexOf('"', i + 1);
                if (j < 0) break;
                String name = s.substring(i + 1, j).trim();
                if (name.length() > 0 && Character.isLetter(name.charAt(0))) {
                    chordMarks.add(new long[]{tick, chordNames.size()});
                    chordNames.add(name);
                }
                i = j + 1; continue;
            }
            if (c == '{') { int j = s.indexOf('}', i + 1); i = (j < 0 ? n : j + 1); continue; } // grace notes
            if (c == '(' && i + 1 < n && Character.isDigit(s.charAt(i + 1))) {
                int num = s.charAt(i + 1) - '0';
                if (num == 3) { tupletLeft = 3; tupletFactor = 2.0 / 3.0; }
                else if (num == 2) { tupletLeft = 2; tupletFactor = 3.0 / 2.0; }
                else if (num == 4) { tupletLeft = 4; tupletFactor = 3.0 / 4.0; }
                i += 2; continue;
            }
            if (c == '|') { barAcc.clear(); i++; continue; }
            if (c == ':') { i++; continue; }
            if (c == '>') { if (lastMelody != null) lastMelody.end += (lastMelody.end - lastMelody.start) / 2; nextFactor = 0.5; i++; continue; }
            if (c == '<') { if (lastMelody != null) { long d = lastMelody.end - lastMelody.start; lastMelody.end -= d / 3; } nextFactor = 1.5; i++; continue; }
            if (c == '[') {
                // inline field [K:...] or chord [CEG]
                if (i + 2 < n && Character.isLetter(s.charAt(i + 1)) && s.charAt(i + 2) == ':') {
                    int j = s.indexOf(']', i + 1); i = (j < 0 ? n : j + 1); continue;
                }
                // chord of notes: read until ]
                int j = s.indexOf(']', i + 1);
                if (j < 0) break;
                String inner = s.substring(i + 1, j);
                double[] dur = new double[]{1.0};
                int after = readDuration(s, j + 1, dur);
                long len = Math.max(1, Math.round(unitTicks * dur[0] * nextFactor));
                nextFactor = 1.0;
                // parse each note in inner (accidentals/octaves, no durations)
                int k = 0;
                while (k < inner.length()) {
                    char nc = inner.charAt(k);
                    int acc = 0; boolean hasAcc = false;
                    if (nc == '^') { acc = 1; hasAcc = true; k++; if (k < inner.length() && inner.charAt(k) == '^') { acc = 2; k++; } }
                    else if (nc == '_') { acc = -1; hasAcc = true; k++; if (k < inner.length() && inner.charAt(k) == '_') { acc = -2; k++; } }
                    else if (nc == '=') { acc = 0; hasAcc = true; k++; }
                    if (k >= inner.length()) break;
                    nc = inner.charAt(k);
                    if (!Character.isLetter(nc) || natural(nc) < 0) { k++; continue; }
                    int pitch = pitchOf(nc, inner, k, keySig, barAcc, acc, hasAcc);
                    // consume octave marks for position advance
                    k++;
                    while (k < inner.length() && (inner.charAt(k) == '\'' || inner.charAt(k) == ',')) k++;
                    while (k < inner.length() && (Character.isDigit(inner.charAt(k)) || inner.charAt(k) == '/')) k++;
                    melody.add(new Ev(tick, tick + len, pitch, 88));
                }
                tick += len;
                i = after; continue;
            }
            // single note or rest, with optional accidental
            int acc = 0; boolean hasAcc = false;
            int p = i;
            if (c == '^') { acc = 1; hasAcc = true; p++; if (p < n && s.charAt(p) == '^') { acc = 2; p++; } }
            else if (c == '_') { acc = -1; hasAcc = true; p++; if (p < n && s.charAt(p) == '_') { acc = -2; p++; } }
            else if (c == '=') { acc = 0; hasAcc = true; p++; }
            if (p < n && (Character.isLetter(s.charAt(p)))) {
                char nc = s.charAt(p);
                boolean isRest = (nc == 'z' || nc == 'x');
                if (isRest || natural(nc) >= 0) {
                    double[] dur = new double[]{1.0};
                    // octave marks come between letter and duration (C'2)
                    int after = p + 1;
                    int oct = 0;
                    while (after < n && (s.charAt(after) == '\'' || s.charAt(after) == ',')) {
                        oct += (s.charAt(after) == '\'') ? 1 : -1; after++;
                    }
                    dur[0] = 1.0;
                    after = readDuration(s, after, dur);
                    double f = dur[0] * nextFactor;
                    nextFactor = 1.0;
                    if (tupletLeft > 0) { f *= tupletFactor; tupletLeft--; }
                    long len = Math.max(1, Math.round(unitTicks * f));
                    if (!isRest) {
                        int pitch = pitchOf(nc, s, p, keySig, barAcc, acc, hasAcc) + oct * 12;
                        if (pendingTiePitch == pitch && lastMelody != null && lastMelody.pitch == pitch) {
                            lastMelody.end = tick + len;
                        } else {
                            lastMelody = new Ev(tick, tick + len, pitch, 92);
                            melody.add(lastMelody);
                        }
                        pendingTiePitch = -1;
                        // tie-out?
                        if (after < n && s.charAt(after) == '-') { pendingTiePitch = pitch; after++; }
                    }
                    tick += len;
                    i = after; continue;
                }
            }
            i++;
        }

        // chords track: each mark lasts until the next mark or bar end
        for (int idx = 0; idx < chordMarks.size(); idx++) {
            long start = chordMarks.get(idx)[0];
            long end = (idx + 1 < chordMarks.size()) ? chordMarks.get(idx + 1)[0] : start + barTicks;
            if (end <= start) end = start + barTicks;
            if (end - start > 2 * barTicks) end = start + 2 * barTicks;
            addChord(chords, chordNames.get(idx), start, end);
        }
    }

    private static int pitchOf(char nc, String ctx, int pos,
                               Map<Character, Integer> keySig,
                               Map<Character, Integer> barAcc,
                               int acc, boolean hasAcc) {
        char up = Character.toUpperCase(nc);
        int base = 60 + natural(up);
        if (Character.isLowerCase(nc)) base += 12;
        int a;
        if (hasAcc) { a = acc; barAcc.put(up, acc); }
        else if (barAcc.containsKey(up)) a = barAcc.get(up);
        else a = keySig.containsKey(up) ? keySig.get(up) : 0;
        return base + a;
    }

    /** Reads an ABC duration starting at pos; returns index after it.
     *  Forms: "" =1, "2", "/" =1/2, "/2" =1/2, "3/2", "//" =1/4. */
    private static int readDuration(String s, int pos, double[] out) {
        int n = s.length(), i = pos;
        StringBuilder num = new StringBuilder(), den = new StringBuilder();
        while (i < n && Character.isDigit(s.charAt(i))) { num.append(s.charAt(i)); i++; }
        int slashes = 0;
        while (i < n && s.charAt(i) == '/') { slashes++; i++; }
        if (slashes > 0) {
            while (i < n && Character.isDigit(s.charAt(i))) { den.append(s.charAt(i)); i++; }
        }
        if (num.length() == 0 && slashes == 0) { out[0] = 1.0; return pos; }
        double numerator = num.length() == 0 ? 1.0 : Double.parseDouble(num.toString());
        double denominator = 1.0;
        if (slashes > 0) {
            denominator = den.length() > 0 ? Double.parseDouble(den.toString())
                                           : Math.pow(2, slashes);
        }
        out[0] = numerator / denominator;
        return i;
    }

    private static void addChord(List<Ev> chords, String name, long start, long end) {
        if (name == null || name.isEmpty()) return;
        char root = Character.toUpperCase(name.charAt(0));
        if (natural(root) < 0) return;
        int idx = 1;
        int acc = 0;
        if (idx < name.length() && name.charAt(idx) == '#') { acc = 1; idx++; }
        else if (idx < name.length() && name.charAt(idx) == 'b') { acc = -1; idx++; }
        String qual = name.substring(idx).toLowerCase(java.util.Locale.US);
        boolean minor = qual.startsWith("m") && !qual.startsWith("maj");
        boolean dim = qual.startsWith("dim") || qual.contains("°");
        boolean aug = qual.startsWith("aug") || qual.startsWith("+");
        boolean seven = qual.contains("7");
        int rootPitch = 48 + natural(root) + acc; // C3 area
        int third = minor || dim ? 3 : 4;
        int fifth = dim ? 6 : (aug ? 8 : 7);
        chords.add(new Ev(start, end, rootPitch, 72));
        chords.add(new Ev(start, end, rootPitch + third, 68));
        chords.add(new Ev(start, end, rootPitch + fifth, 68));
        if (seven) chords.add(new Ev(start, end, rootPitch + (minor ? 10 : 10), 64));
    }

    // ------------------------------------------------------------ SMF write
    private static void vlq(ByteArrayOutputStream out, long v) {
        if (v < 0) v = 0;
        int[] buf = new int[5];
        int i = 0;
        buf[i++] = (int) (v & 0x7F);
        v >>= 7;
        while (v > 0) { buf[i++] = (int) ((v & 0x7F) | 0x80); v >>= 7; }
        for (int j = i - 1; j >= 0; j--) out.write(buf[j]);
    }

    private static byte[] trackBytes(List<Ev> events, int channel, int tempoUs, int num, int denPow) {
        ByteArrayOutputStream trk = new ByteArrayOutputStream();
        // events -> on/off stream
        List<long[]> msgs = new ArrayList<long[]>();
        for (Ev e : events) {
            msgs.add(new long[]{e.start, 0x90 | channel, e.pitch, e.vel});
            msgs.add(new long[]{e.end, 0x80 | channel, e.pitch, 0});
        }
        msgs.sort((a, b) -> {
            int c = Long.compare(a[0], b[0]);
            if (c != 0) return c;
            // note-off before note-on at same tick
            return Long.compare(a[1] & 0xF0, b[1] & 0xF0) * -1;
        });
        long last = 0;
        if (channel == 0 && events == null) { /* unused */ }
        for (long[] m : msgs) {
            vlq(trk, m[0] - last);
            last = m[0];
            trk.write((int) m[1]); trk.write((int) m[2]); trk.write((int) m[3]);
        }
        // end of track
        vlq(trk, 0); trk.write(0xFF); trk.write(0x2F); trk.write(0x00);
        return trk.toByteArray();
    }

    private static byte[] conductorTrack(int tempoUs, int num, int den) {
        ByteArrayOutputStream trk = new ByteArrayOutputStream();
        // time signature
        int denPow = 0; int d = den; while (d > 1) { d >>= 1; denPow++; }
        vlq(trk, 0); trk.write(0xFF); trk.write(0x58); trk.write(0x04);
        trk.write(num); trk.write(denPow); trk.write(24); trk.write(8);
        // tempo
        vlq(trk, 0); trk.write(0xFF); trk.write(0x51); trk.write(0x03);
        trk.write((tempoUs >> 16) & 0xFF); trk.write((tempoUs >> 8) & 0xFF); trk.write(tempoUs & 0xFF);
        vlq(trk, 0); trk.write(0xFF); trk.write(0x2F); trk.write(0x00);
        return trk.toByteArray();
    }

    private static byte[] buildSmf(List<Ev> melody, List<Ev> chords, double bpm, int num, int den) {
        int tempoUs = (int) Math.round(60000000.0 / Math.max(20, bpm));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // MThd
        out.write(0x4D); out.write(0x54); out.write(0x68); out.write(0x64);
        out.write(0); out.write(0); out.write(0); out.write(6);
        out.write(0); out.write(1); // format 1
        out.write(0); out.write(3); // 3 tracks
        out.write((TPQ >> 8) & 0xFF); out.write(TPQ & 0xFF);
        writeTrack(out, conductorTrack(tempoUs, num, den));
        writeTrack(out, trackBytes(melody, 0, tempoUs, num, 2));
        writeTrack(out, trackBytes(chords, 1, tempoUs, num, 2));
        return out.toByteArray();
    }

    private static void writeTrack(ByteArrayOutputStream out, byte[] data) {
        out.write(0x4D); out.write(0x54); out.write(0x72); out.write(0x6B);
        out.write((data.length >> 24) & 0xFF); out.write((data.length >> 16) & 0xFF);
        out.write((data.length >> 8) & 0xFF); out.write(data.length & 0xFF);
        out.write(data, 0, data.length);
    }
}
