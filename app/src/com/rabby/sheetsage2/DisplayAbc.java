package com.rabby.sheetsage2;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Display-only ABC preparation for the ABCjs score view (v1.39).
 *
 *  Mirrors GenerateMIDI's with_staff_labels (engine/abc.py): the
 *  header V: declarations get name="VOC" / name="INS" (short forms
 *  since v1.40, Rabby's call — the long "…melody" labels ate width
 *  on phone-width sheets), which is the mechanism ABCjs uses to
 *  print staff labels. GenerateMIDI's ABC already carries header V:
 *  lines, so it only rewrites them; the SheetSage2 engine switches
 *  voices inline in the body and may declare no header V: lines at
 *  all, so a missing declaration is INSERTED before the K: line.
 *
 *  Also applies the two display toggles as ABC edits, so what ABCjs
 *  draws is exactly what the toggles say:
 *   - Voice 2 off  -> the second voice's header declaration and its
 *     body blocks (line-start V: switches, the same structure
 *     ScoreView.parse reads) are removed.
 *   - Chords off (the "Melody" segment, MODE != MODE_FULL — the
 *     v1.38 chord-visibility rule) -> quoted chord symbols are
 *     stripped from body lines, using the same chord pattern
 *     Abc.java treats as a chord.
 *
 *  The stored/library ABC is NEVER passed through here destructively:
 *  callers keep the original string and only hand this prepared copy
 *  to the renderer. Pure Java (no Android imports) so the JVM tests
 *  can exercise it directly. */
public class DisplayAbc {

    public static final String LABEL_1 = "VOC";
    public static final String LABEL_2 = "INS";

    private static final Pattern V_LINE = Pattern.compile("^V:\\s*(\\S+)(.*)$");
    private static final Pattern CHORD = Pattern.compile("\"([A-G][#b]?[A-Za-z0-9+dimajugsus°ø-]*)\"");

    /** Distinct voice ids in order of first appearance (header
     *  declarations and body switches alike). */
    private static List<String> voiceIds(String[] lines) {
        LinkedHashSet<String> seen = new LinkedHashSet<String>();
        for (String raw : lines) {
            Matcher m = V_LINE.matcher(raw.trim());
            if (m.matches()) seen.add(m.group(1));
        }
        return new ArrayList<String>(seen);
    }

    /** True when a second distinct voice exists AND has at least one
     *  non-empty body line of its own. */
    public static boolean hasSecondVoice(String abc) {
        if (abc == null) return false;
        String[] lines = abc.split("\\r?\\n", -1);
        List<String> ids = voiceIds(lines);
        if (ids.size() < 2) return false;
        String second = ids.get(1);
        boolean inHeader = true;
        String cur = null;
        for (String raw : lines) {
            String t = raw.trim();
            if (inHeader) {
                if (t.startsWith("K:")) inHeader = false;
                continue;
            }
            Matcher m = V_LINE.matcher(t);
            if (m.matches()) { cur = m.group(1); continue; }
            if (second.equals(cur) && !t.isEmpty() && !t.matches("^[A-Za-z]:.*")) return true;
        }
        return false;
    }

    /** The display copy of {@code abc} for ABCjs. */
    public static String prepare(String abc, boolean showVoice2, boolean showChords) {
        if (abc == null || abc.trim().isEmpty()) return abc;
        String[] lines = abc.split("\\r?\\n", -1);
        List<String> ids = voiceIds(lines);
        String id1 = ids.size() > 0 ? ids.get(0) : null;
        String id2 = ids.size() > 1 ? ids.get(1) : null;
        boolean drop2 = !showVoice2 && id2 != null;

        // Header = everything before the first K: line (ABC standard:
        // the tune header ends at K:). Body = the K: line onward.
        int kIdx = -1;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().startsWith("K:")) { kIdx = i; break; }
        }
        if (kIdx < 0) kIdx = lines.length; // no K: — everything is "header", no body edits

        List<String> out = new ArrayList<String>();
        boolean declared1 = false, declared2 = false;
        // ---- header: rewrite/drop V: declarations
        for (int i = 0; i < kIdx; i++) {
            String t = lines[i].trim();
            Matcher m = V_LINE.matcher(t);
            if (m.matches()) {
                String id = m.group(1);
                if (id.equals(id2) && drop2) continue;              // voice 2 hidden: drop its declaration
                String label = id.equals(id1) ? LABEL_1 : id.equals(id2) ? LABEL_2 : null;
                if (label != null) {
                    out.add(withLabel(t, label));
                    if (id.equals(id1)) declared1 = true; else declared2 = true;
                    continue;
                }
            }
            out.add(lines[i]);
        }
        // ---- insert declarations the engine never wrote
        if (id1 != null && !declared1) out.add("V:" + id1 + " name=\"" + LABEL_1 + "\"");
        if (id2 != null && !drop2 && !declared2) out.add("V:" + id2 + " name=\"" + LABEL_2 + "\"");
        if (id1 == null) out.add("V:1 name=\"" + LABEL_1 + "\"");   // single unvoiced tune: one labelled staff

        // ---- body: drop voice-2 blocks / strip chords
        String cur = id1;
        for (int i = kIdx; i < lines.length; i++) {
            String line = lines[i];
            String t = line.trim();
            Matcher m = V_LINE.matcher(t);
            if (m.matches()) {
                cur = m.group(1);
                if (drop2 && cur.equals(id2)) continue;             // the switch line itself goes too
                // A body switch that itself carries a name= (an engine
                // declaring voices after K:) must not override the
                // header label — align it. Plain switches pass through
                // untouched, as in GenerateMIDI.
                if (t.contains("name=") || t.contains("snm=")) {
                    String label = cur.equals(id1) ? LABEL_1 : cur.equals(id2) ? LABEL_2 : null;
                    if (label != null) line = withLabel(t, label);
                }
                out.add(line);
                continue;
            }
            if (drop2 && id2 != null && id2.equals(cur)) continue;  // a voice-2 music line
            if (!showChords && i > kIdx) line = CHORD.matcher(line).replaceAll("");
            out.add(line);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(out.get(i));
        }
        return sb.toString();
    }

    /** A header V: line with its name= set to {@code label} — the
     *  same rewrite GenerateMIDI's with_staff_labels performs
     *  (replace name="..." / name=\S+, else append; snm= follows). */
    private static String withLabel(String vLine, String label) {
        String rest = vLine;
        if (rest.contains("name=\"")) {
            rest = rest.replaceAll("name=\"[^\"]*\"", "name=\"" + label + "\"");
        } else if (Pattern.compile("\\bname=").matcher(rest).find()) {
            rest = rest.replaceAll("\\bname=\\S+", "name=\"" + label + "\"");
        } else {
            rest = rest + " name=\"" + label + "\"";
        }
        if (rest.contains("snm=\"")) {
            rest = rest.replaceAll("snm=\"[^\"]*\"", "snm=\"" + label + "\"");
        }
        return rest;
    }
}
