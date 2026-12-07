package com.rabby.sheetsage2;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Library de-duplication (v1.31), pure Java so it is unit-testable
 *  off-device. History is newest-first. An entry is a duplicate when
 *  EITHER its (song name + output dir) key OR its audio path matches
 *  an entry already kept — re-transcribing the same song therefore
 *  keeps only the newest entry instead of piling up rows. Empty keys
 *  never match (two entries with no audio path are not duplicates
 *  on that basis alone). */
public class LibraryDedupe {

    public static String songOutKey(String song, String out) {
        return (song == null ? "" : song) + "\n" + (out == null ? "" : out);
    }

    /** Returns, per input index, whether that entry should be kept. */
    public static boolean[] keepIndices(List<String> songOutKeys, List<String> audioKeys) {
        boolean[] keep = new boolean[songOutKeys.size()];
        Set<String> seenSongOut = new HashSet<String>();
        Set<String> seenAudio = new HashSet<String>();
        for (int i = 0; i < songOutKeys.size(); i++) {
            String so = songOutKeys.get(i);
            String au = audioKeys != null && i < audioKeys.size() ? audioKeys.get(i) : "";
            boolean dup = seenSongOut.contains(so)
                    || (au != null && !au.isEmpty() && seenAudio.contains(au));
            keep[i] = !dup;
            if (!dup) {
                seenSongOut.add(so);
                if (au != null && !au.isEmpty()) seenAudio.add(au);
            }
        }
        return keep;
    }
}
