package com.rabby.sheetsage2;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pragmatic ABC -> MIDI converter for SheetSage2's machine-generated
 *  scores. Produces a type-1 SMF: conductor track (tempo/time sig),
 *  one track per ABC voice, and a chord track (from "Am"-style chord
 *  annotations on the first voice, root-position triads/sevenths below
 *  the melody).
 *
 *  v1.26 fixes (the v1.25 converter misread the engine's own ABC):
 *  - Voices: the engine writes two simultaneous voices (V: Vocal and
 *    V: Ins) interleaved group by group. Each voice now keeps its own
 *    timeline and becomes its own MIDI track — v1.25 concatenated
 *    them end-to-end into one track, doubling the song and putting
 *    the instrumental notes in the wrong places.
 *  - 'Z' multi-measure rests count as whole bars of silence — v1.25
 *    ignored them, shifting every later note early by whole bars.
 *  - Mid-song key/meter changes (standalone K:/M: lines and inline
 *    [K:...]/[M:...]) are applied — v1.25 kept the opening key for
 *    the whole song, so anything after a key change decoded in the
 *    wrong scale.
 *  - Chords: maj7 gets its major seventh (+11, was +10), sus4/sus2
 *    replace the third, dim7/half-dim sevenths are correct, and
 *    slash chords get their bass note.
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

    /** Per-voice parser state: every voice has an independent
     *  timeline (tick cursor), bar-accidental map and tie state. */
    private static class Voice {
        long tick = 0;
        final Map<Character, Integer> barAcc = new HashMap<Character, Integer>();
        final List<Ev> events = new ArrayList<Ev>();
        Ev last = null;
        int pendingTiePitch = -1;
        double nextFactor = 1.0;
        int tupletLeft = 0;
        double tupletFactor = 1.0;
    }

    /** Shared song state plus the voice table, in first-seen order. */
    private static class Ctx {
        final LinkedHashMap<String, Voice> voices = new LinkedHashMap<String, Voice>();
        Voice cur = null;
        Voice first = null;
        Map<Character, Integer> keySig = new HashMap<Character, Integer>();
        int[] meter = {4, 4};
        long barTicks = TPQ * 4;
        long unitTicks = TPQ / 2;
        // chord marks of the first voice: {tick, nameIndex, barTicks}
        final List<long[]> chordMarks = new ArrayList<long[]>();
        final List<String> chordNames = new ArrayList<String>();

        Voice voice(String id) {
            Voice v = voices.get(id);
            if (v == null) {
                v = new Voice();
                voices.put(id, v);
                if (first == null) first = v;
            }
            return v;
        }
        void setKey(String key) {
            keySig = keySignature(key);
            for (Voice v : voices.values()) v.barAcc.clear();
            if (cur != null) cur.barAcc.clear();
        }
        void setMeter(String m) {
            meter = parseMeter(m);
            barTicks = Math.round(TPQ * 4.0 * meter[0] / meter[1]);
        }
    }

    public static boolean convert(String abcText, File outFile) {
        return convert(abcText, outFile, 0, true);
    }

    /** transpose: semitones added to the FIRST voice only (the app's
     *  Voice ±8va buttons); includeChords: false gives a voices-only
     *  file (Instrumental listen). */
    public static boolean convert(String abcText, File outFile, int transpose, boolean includeChords) {
        try {
            Abc abc = Abc.parse(abcText);
            List<List<Ev>> voices = new ArrayList<List<Ev>>();
            List<Ev> chords = new ArrayList<Ev>();
            parseBody(abc, voices, chords);
            boolean anyNotes = false;
            for (List<Ev> v : voices) if (!v.isEmpty()) { anyNotes = true; break; }
            if (!anyNotes && chords.isEmpty()) return false;
            if (transpose != 0 && !voices.isEmpty()) {
                for (Ev e : voices.get(0)) e.pitch = Math.max(0, Math.min(127, e.pitch + transpose));
            }
            if (!includeChords) chords.clear();
            double bpm = abc.bpm != null ? abc.bpm.doubleValue() : 120.0;
            int[] meter = parseMeter(abc.meter);
            byte[] smf = buildSmf(voices, chords, bpm, meter[0], meter[1]);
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

    private static void parseBody(Abc abc, List<List<Ev>> voicesOut, List<Ev> chords) {
        Ctx ctx = new Ctx();
        double unit = parseFraction(abc.unitLength, 0.125); // in whole notes
        ctx.unitTicks = Math.round(TPQ * 4 * unit);         // quarter = 480
        ctx.keySig = keySignature(abc.key);
        ctx.setMeter(abc.meter);
        // no current voice yet: parseMusic creates a default one only
        // if music actually appears before the first V: line, so the
        // engine's Vocal voice stays the first voice.

        for (String rawLine : abc.bodyLines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("%")) continue;
            if (line.startsWith("V:")) {
                String rest = line.substring(2).trim();
                String id = rest.isEmpty() ? "" : rest.split("\\s+")[0];
                ctx.cur = ctx.voice(id);
                continue;
            }
            if (line.startsWith("K:")) { ctx.setKey(line.substring(2).trim()); continue; }
            if (line.startsWith("M:")) { ctx.setMeter(line.substring(2).trim()); continue; }
            if (line.matches("^[A-Za-z]:.*")) continue; // other field line (w:, T:, …)
            parseMusic(ctx, line);
        }

        for (Voice v : ctx.voices.values()) voicesOut.add(v.events);

        // chords track: each mark of the first voice lasts until the
        // next mark or bar end (bar length as of that mark)
        for (int idx = 0; idx < ctx.chordMarks.size(); idx++) {
            long[] mark = ctx.chordMarks.get(idx);
            long start = mark[0];
            long bt = mark[2];
            long end = (idx + 1 < ctx.chordMarks.size()) ? ctx.chordMarks.get(idx + 1)[0] : start + bt;
            if (end <= start) end = start + bt;
            if (end - start > 2 * bt) end = start + 2 * bt;
            addChord(chords, ctx.chordNames.get((int) mark[1]), start, end);
        }
    }

    /** Parse one music line into the current voice of ctx. */
    private static void parseMusic(Ctx ctx, String line) {
        if (ctx.cur == null) ctx.cur = ctx.voice("");
        int pct = line.indexOf('%');
        String s = pct >= 0 ? line.substring(0, pct) : line;
        int i = 0, n = s.length();
        while (i < n) {
            Voice v = ctx.cur;
            char c = s.charAt(i);
            if (c == '"') {
                int j = s.indexOf('"', i + 1);
                if (j < 0) break;
                String name = s.substring(i + 1, j).trim();
                if (name.length() > 0 && Character.isLetter(name.charAt(0)) && v == ctx.first) {
                    ctx.chordMarks.add(new long[]{v.tick, ctx.chordNames.size(), ctx.barTicks});
                    ctx.chordNames.add(name);
                }
                i = j + 1; continue;
            }
            if (c == '{') { int j = s.indexOf('}', i + 1); i = (j < 0 ? n : j + 1); continue; } // grace notes
            if (c == '(' && i + 1 < n && Character.isDigit(s.charAt(i + 1))) {
                int num = s.charAt(i + 1) - '0';
                if (num == 3) { v.tupletLeft = 3; v.tupletFactor = 2.0 / 3.0; }
                else if (num == 2) { v.tupletLeft = 2; v.tupletFactor = 3.0 / 2.0; }
                else if (num == 4) { v.tupletLeft = 4; v.tupletFactor = 3.0 / 4.0; }
                i += 2; continue;
            }
            if (c == '|') { v.barAcc.clear(); i++; continue; }
            if (c == ':') { i++; continue; }
            if (c == '>') { if (v.last != null) v.last.end += (v.last.end - v.last.start) / 2; v.nextFactor = 0.5; i++; continue; }
            if (c == '<') { if (v.last != null) v.last.end -= (v.last.end - v.last.start) / 2; v.nextFactor = 1.5; i++; continue; }
            if (c == '[') {
                // inline field [K:...] / [M:...] / [V:...] or chord [CEG]
                if (i + 2 < n && Character.isLetter(s.charAt(i + 1)) && s.charAt(i + 2) == ':') {
                    int j = s.indexOf(']', i + 1);
                    if (j < 0) break;
                    char field = Character.toUpperCase(s.charAt(i + 1));
                    String val = s.substring(i + 3, j).trim();
                    if (field == 'K') ctx.setKey(val);
                    else if (field == 'M') ctx.setMeter(val);
                    else if (field == 'V') {
                        String id = val.isEmpty() ? "" : val.split("\\s+")[0];
                        ctx.cur = ctx.voice(id);
                    }
                    i = j + 1; continue;
                }
                // chord of notes: read until ]
                int j = s.indexOf(']', i + 1);
                if (j < 0) break;
                String inner = s.substring(i + 1, j);
                double[] dur = new double[]{1.0};
                int after = readDuration(s, j + 1, dur);
                long len = Math.max(1, Math.round(ctx.unitTicks * dur[0] * v.nextFactor));
                v.nextFactor = 1.0;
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
                    int pitch = pitchOf(nc, ctx.keySig, v.barAcc, acc, hasAcc);
                    // octave marks shift the pitch, then are consumed
                    k++;
                    while (k < inner.length() && (inner.charAt(k) == '\'' || inner.charAt(k) == ',')) {
                        pitch += (inner.charAt(k) == '\'') ? 12 : -12; k++;
                    }
                    while (k < inner.length() && (Character.isDigit(inner.charAt(k)) || inner.charAt(k) == '/')) k++;
                    v.events.add(new Ev(v.tick, v.tick + len, pitch, 88));
                }
                v.tick += len;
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
                if (nc == 'Z') {
                    // multi-measure rest: length = count × current bar
                    double[] dur = new double[]{1.0};
                    int after = readDuration(s, p + 1, dur);
                    v.tick += Math.max(1, Math.round(dur[0] * ctx.barTicks));
                    i = after; continue;
                }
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
                    double f = dur[0] * v.nextFactor;
                    v.nextFactor = 1.0;
                    if (v.tupletLeft > 0) { f *= v.tupletFactor; v.tupletLeft--; }
                    long len = Math.max(1, Math.round(ctx.unitTicks * f));
                    if (!isRest) {
                        int pitch = pitchOf(nc, ctx.keySig, v.barAcc, acc, hasAcc) + oct * 12;
                        if (v.pendingTiePitch == pitch && v.last != null && v.last.pitch == pitch) {
                            v.last.end = v.tick + len;
                        } else {
                            v.last = new Ev(v.tick, v.tick + len, pitch, 92);
                            v.events.add(v.last);
                        }
                        v.pendingTiePitch = -1;
                        // tie-out?
                        if (after < n && s.charAt(after) == '-') { v.pendingTiePitch = pitch; after++; }
                    }
                    v.tick += len;
                    i = after; continue;
                }
            }
            i++;
        }
    }

    private static int pitchOf(char nc,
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
        // slash chord: the part after '/' is a bass note, not quality
        String main = name, bassPart = null;
        int slash = name.indexOf('/');
        if (slash > 0) {
            main = name.substring(0, slash);
            bassPart = name.substring(slash + 1);
        }
        char root = Character.toUpperCase(main.charAt(0));
        if (natural(root) < 0) return;
        int idx = 1;
        int acc = 0;
        if (idx < main.length() && main.charAt(idx) == '#') { acc = 1; idx++; }
        else if (idx < main.length() && main.charAt(idx) == 'b') { acc = -1; idx++; }
        String qual = main.substring(idx).toLowerCase(java.util.Locale.US);
        int rootPitch = 48 + natural(root) + acc; // C3 area

        boolean maj = qual.startsWith("maj");
        boolean minor = !maj && qual.startsWith("m");
        boolean dim7 = qual.startsWith("dim7") || qual.startsWith("°7");
        boolean dim = dim7 || qual.startsWith("dim") || qual.startsWith("°");
        boolean aug = qual.startsWith("aug") || qual.startsWith("+");
        boolean halfDim = qual.contains("m7b5") || qual.startsWith("ø");
        boolean sus4 = qual.contains("sus4") || (qual.contains("sus") && !qual.contains("sus2"));
        boolean sus2 = qual.contains("sus2");
        // a 7, or an extension (9/11/13), implies the seventh
        boolean has7th = qual.contains("7") || qual.contains("9")
                || qual.contains("11") || qual.contains("13");

        int third, fifth;
        if (sus4)      { third = 5; fifth = 7; }
        else if (sus2) { third = 2; fifth = 7; }
        else if (dim || halfDim) { third = 3; fifth = 6; }
        else if (minor) { third = 3; fifth = 7; }
        else if (aug)  { third = 4; fifth = 8; }
        else           { third = 4; fifth = 7; }

        chords.add(new Ev(start, end, rootPitch, 72));
        chords.add(new Ev(start, end, rootPitch + third, 68));
        chords.add(new Ev(start, end, rootPitch + fifth, 68));
        if (has7th) {
            int seventh = dim7 ? 9 : (maj ? 11 : 10);
            chords.add(new Ev(start, end, rootPitch + seventh, 64));
        }
        if (bassPart != null && !bassPart.isEmpty()) {
            char b = Character.toUpperCase(bassPart.charAt(0));
            if (natural(b) >= 0) {
                int bacc = 0;
                if (bassPart.length() > 1 && bassPart.charAt(1) == '#') bacc = 1;
                else if (bassPart.length() > 1 && bassPart.charAt(1) == 'b') bacc = -1;
                int pc = ((natural(b) + bacc) % 12 + 12) % 12;
                // the bass pitch of that class just below the root
                int lo = rootPitch - 12;
                int bass = lo + ((pc - lo) % 12 + 12) % 12;
                chords.add(new Ev(start, end, bass, 70));
            }
        }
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

    private static byte[] trackBytes(List<Ev> events, int channel) {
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

    private static byte[] buildSmf(List<List<Ev>> voices, List<Ev> chords, double bpm, int num, int den) {
        int tempoUs = (int) Math.round(60000000.0 / Math.max(20, bpm));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int tracks = 1 + voices.size() + 1; // conductor + voices + chords
        // MThd
        out.write(0x4D); out.write(0x54); out.write(0x68); out.write(0x64);
        out.write(0); out.write(0); out.write(0); out.write(6);
        out.write(0); out.write(1); // format 1
        out.write((tracks >> 8) & 0xFF); out.write(tracks & 0xFF);
        out.write((TPQ >> 8) & 0xFF); out.write(TPQ & 0xFF);
        writeTrack(out, conductorTrack(tempoUs, num, den));
        for (int vi = 0; vi < voices.size(); vi++) {
            writeTrack(out, trackBytes(voices.get(vi), Math.min(vi, 15)));
        }
        writeTrack(out, trackBytes(chords, Math.min(voices.size(), 15)));
        return out.toByteArray();
    }

    private static void writeTrack(ByteArrayOutputStream out, byte[] data) {
        out.write(0x4D); out.write(0x54); out.write(0x72); out.write(0x6B);
        out.write((data.length >> 24) & 0xFF); out.write((data.length >> 16) & 0xFF);
        out.write((data.length >> 8) & 0xFF); out.write(data.length & 0xFF);
        out.write(data, 0, data.length);
    }
}
