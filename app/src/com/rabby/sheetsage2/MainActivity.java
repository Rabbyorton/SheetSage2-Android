package com.rabby.sheetsage2;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfDocument;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.content.pm.PackageManager;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** SheetSage2 for Android — Suno-style dark UI, fully local.
 *  v1.1: transcription runs in EngineService (foreground service) so a
 *  long run cannot be killed with the UI; the score is shown as real
 *  staff notation in a SCORE (ABC) panel like Rabby's reference shot,
 *  with Listen playback, MIDI/PDF export, Instrumental and
 *  Voice ±8va playback variants, ABC editing and a Songbook.
 *  v1.39: the staff itself is engraved by ABCjs in a WebView — the
 *  exact pattern Rabby's GenerateMIDI app uses on his PC (vendored
 *  abcjs-basic 6.7.3 + a renderAbc harness page + ~3 s SVG
 *  self-verification + ABC-text fallback). The hand-drawn ScoreView
 *  no longer draws any UI; it remains only as the parser behind the
 *  has-score checks and as the last-resort PDF path if the engraver
 *  produces nothing on device. */
public class MainActivity extends Activity {

    // ------------------------------------------------------------ models
    static final String MODEL_REPO = "https://huggingface.co/Serveurperso/YuE2-GGUF/resolve/main/";
    static final String HEAD_FILE = "SheetSage2-Q8_0.gguf";
    static final String MERT_FILE = "MERT-v2-FullSong-Q8_0.gguf";
    static final long HEAD_MIN = 100_000_000L;   // real: ~105.6 MB
    static final long MERT_MIN = 850_000_000L;   // real: ~902 MB
    // F32 pair — GPU mode only. The Adreno driver cannot compile ggml's
    // quantized-matmul shaders (proven over 3 attempts, Nov 2026), so the
    // GPU path needs non-quantized weights and their plain matmul shaders.
    static final String HEAD_F32_FILE = "SheetSage2-F32.gguf";
    static final String MERT_F32_FILE = "MERT-v2-FullSong-F32.gguf";
    static final long HEAD_F32_MIN = 200_000_000L;    // real: ~229 MB
    static final long MERT_F32_MIN = 2_400_000_000L;  // real: ~2.53 GB

    // Theme-driven colors (Settings: theme base + accent palette).
    // Assigned by applyTheme() before buildUi(); defaults = Dark/Orion.
    static int BG = Color.rgb(11, 11, 15);
    static int CARD = Color.rgb(23, 23, 31);
    static int CARD_LINE = Color.rgb(38, 38, 51);
    static int ACCENT = Color.rgb(157, 107, 255);
    static int PINK = Color.rgb(255, 61, 127);
    static int TEXT = Color.rgb(244, 244, 248);
    static int MUTED = Color.rgb(155, 155, 176);
    static int BTN = Color.rgb(34, 34, 46);
    static int BTN2 = Color.rgb(52, 52, 66);

    // Preferences (SharedPreferences "settings")
    private String prefTheme = "dark";     // dark | oled | dusk | light
    private String prefAccent = "orion";   // orion | ocean | forest | sunset | rose
    private String prefDevice = "cpu";     // cpu | gpu
    private String prefModel = "auto";     // auto | q8 | f32
    private int prefThreads = 0;           // 0 = all cores

    private void loadPrefs() {
        android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        prefTheme = sp.getString("theme", "dark");
        prefAccent = sp.getString("accent", "orion");
        prefDevice = sp.getString("device", "cpu");
        prefModel = sp.getString("model", "auto");
        prefThreads = sp.getInt("threads", 0);
    }

    private void savePrefs() {
        getSharedPreferences("settings", MODE_PRIVATE).edit()
                .putString("theme", prefTheme)
                .putString("accent", prefAccent)
                .putString("device", prefDevice)
                .putString("model", prefModel)
                .putInt("threads", prefThreads)
                .apply();
    }

    private static int accentColor(String name) {
        if ("ocean".equals(name)) return Color.rgb(62, 155, 255);
        if ("forest".equals(name)) return Color.rgb(63, 185, 111);
        if ("sunset".equals(name)) return Color.rgb(255, 138, 61);
        if ("rose".equals(name)) return Color.rgb(255, 77, 126);
        return Color.rgb(157, 107, 255); // orion
    }

    private void applyTheme() {
        ACCENT = accentColor(prefAccent);
        PINK = ACCENT;
        ScoreView.PINK = ACCENT;
        if ("oled".equals(prefTheme)) {
            BG = Color.rgb(0, 0, 0); CARD = Color.rgb(10, 10, 10);
            CARD_LINE = Color.rgb(28, 28, 28); TEXT = Color.rgb(244, 244, 248);
            MUTED = Color.rgb(138, 138, 150); BTN = Color.rgb(22, 22, 22); BTN2 = Color.rgb(38, 38, 38);
        } else if ("dusk".equals(prefTheme)) {
            BG = Color.rgb(20, 22, 31); CARD = Color.rgb(30, 34, 48);
            CARD_LINE = Color.rgb(46, 52, 72); TEXT = Color.rgb(238, 240, 248);
            MUTED = Color.rgb(154, 163, 188); BTN = Color.rgb(38, 43, 61); BTN2 = Color.rgb(51, 58, 82);
        } else if ("light".equals(prefTheme)) {
            BG = Color.rgb(244, 244, 248); CARD = Color.rgb(255, 255, 255);
            CARD_LINE = Color.rgb(221, 221, 230); TEXT = Color.rgb(23, 23, 31);
            MUTED = Color.rgb(106, 106, 122); BTN = Color.rgb(232, 232, 240); BTN2 = Color.rgb(216, 216, 228);
        } else { // dark
            BG = Color.rgb(11, 11, 15); CARD = Color.rgb(23, 23, 31);
            CARD_LINE = Color.rgb(38, 38, 51); TEXT = Color.rgb(244, 244, 248);
            MUTED = Color.rgb(155, 155, 176); BTN = Color.rgb(34, 34, 46); BTN2 = Color.rgb(52, 52, 66);
        }
    }

    static final int MODE_FULL = 0, MODE_MELODY = 1, MODE_NONE = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView modelStatus, modelDesc, f32Status, f32Desc, songTitle, songMeta, statusLabel, logView, abcView;
    private TextView logToggle, libToggle;
    private LinearLayout logBody, libBody;
    private boolean logExpanded = false, libExpanded = false;
    private TextView chipBpm, chipKey, chipMeter;
    private ProgressBar progress, modelProgress;
    private Button downloadBtn, downloadF32Btn, deleteQ8Btn, deleteF32Btn, transcribeBtn, exportBtn, copyAbcBtn;
    // v1.30 fields (all progressive disclosure — see BUILD_REPORT simplicity check)
    private Button stopTranscribeBtn, voice2Btn, shareBtn;
    private LinearLayout playbackExtras;
    private TextView updateBanner, libStorageLabel;
    private android.widget.EditText libSearchBox;
    private int semiTranspose = 0;
    private int tempoPct = 100;
    private boolean showVoice2 = false;
    private String libSearch = "";
    private boolean libSortName = false;
    private boolean libShowAll = false;
    private LinearLayout libraryList;

    // score panel
    // v1.39: the staff is an ABCjs WebView stacked over an ABC-text
    // fallback (GenerateMIDI's notation_stack), NOT the hand-drawn
    // ScoreView. scoreStack is the FrameLayout holding both layers
    // (the WebView, and the fallback text in its own scroller).
    private FrameLayout scoreStack;
    private WebView scoreWeb;
    private TextView scoreFallbackText;
    private ScrollView scoreFallbackScroll;
    private LinearLayout scoreCard;
    // Notation state, mirroring GenerateMIDI's _notation_* fields.
    private String notationAbc = "";        // the DISPLAY abc (DisplayAbc-prepared)
    private boolean notationPageLoaded = false;
    private int notationGen = 0;            // render generation (stale-poll guard)
    private int notationVerifyAttempts = 0;
    private int notationLastWidthCss = 0;   // last rendered staff width (CSS px)
    private String notationFallbackReason = null;
    private boolean currentHasScore = false;
    private boolean currentHasVoice2 = false;
    private TextView scorePlaceholder, timeLabel;
    private SeekBar seekBar;
    private Button listenBtn, midiBtn, pdfBtn, fullScreenBtn, instrBtn, voiceDownBtn, voiceUpBtn;
    private TextView segFull, segMelody, segNone;
    private int mode = MODE_FULL;
    private int transpose = 0;
    private boolean instrumental = false;
    private int lastGenTranspose = Integer.MIN_VALUE;
    private boolean lastGenInstr = false;

    private File modelsDir, songsDir, outputsDir, historyFile, currentRunFile;
    private File currentSong = null;
    private String currentSongName = "";
    private File currentOutDir = null;
    private String currentAbc = null;

    private MediaPlayer player;        // original song preview
    private MediaPlayer scorePlayer;   // Listen (score MIDI)
    private Downloader downloader;
    private volatile boolean downloading = false;
    private volatile boolean transcribing = false;
    private long runStarted = 0;
    // Live progress staging, parsed from the engine log:
    // 0 none, 1 loading, 2 encoding, 3 decoding, 4 done.
    private int runStage = 0;
    private int decN = 0, decTotal = 0;
    private String pendingDisplay = null;
    private File pendingAudio = null;
    private long lastEngineLogPos = 0;
    private final StringBuilder logBuf = new StringBuilder();
    private PowerManager.WakeLock wakeLock;

    private final Runnable poller = new Runnable() {
        @Override public void run() {
            if (!transcribing) return;
            pollRun();
            if (transcribing) ui.postDelayed(this, 800);
        }
    };

    private final Runnable playUpdater = new Runnable() {
        @Override public void run() {
            if (scorePlayer != null && scorePlayer.isPlaying()) {
                int pos = scorePlayer.getCurrentPosition();
                int dur = Math.max(1, scorePlayer.getDuration());
                seekBar.setProgress(pos * 1000 / dur);
                timeLabel.setText(fmtTime(pos) + " / " + fmtTime(dur));
                // v1.39: no staff playhead — the ABCjs engraving is
                // finished artwork (the accepted trade for a real
                // engraver, same as GenerateMIDI). Seek bar + time
                // label still track playback.
                ui.postDelayed(this, 250);
            }
        }
    };

    // ------------------------------------------------------------ lifecycle
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        modelsDir = new File(getFilesDir(), "models"); modelsDir.mkdirs();
        songsDir = new File(getFilesDir(), "songs"); songsDir.mkdirs();
        outputsDir = new File(getFilesDir(), "outputs"); outputsDir.mkdirs();
        historyFile = new File(getFilesDir(), "history.json");
        currentRunFile = new File(getFilesDir(), "current_run.txt");
        loadPrefs();
        applyTheme();
        // Native-app feel: the OS bars take the app's own background
        // color, with icon contrast matched to the theme.
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().setBackgroundDrawable(new ColorDrawable(BG));
        int vis = getWindow().getDecorView().getSystemUiVisibility();
        if ("light".equals(prefTheme)) {
            vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            vis &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        getWindow().getDecorView().setSystemUiVisibility(vis);
        buildUi();
        String vn = "?";
        try { vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        log("SheetSage2 v" + vn);
        // EVERYTHING else happens after the first frame, each step in
        // its own try/catch: opening the app must always show the UI,
        // even if a leftover file from a crashed run is damaged.
        ui.post(new Runnable() {
            @Override public void run() { initAfterFirstFrame(); }
        });
    }

    private void initAfterFirstFrame() {
        try { refreshModelStatus(); } catch (Exception e) { log("Model check failed: " + e); }
        try { refreshLibrary(); } catch (Exception e) { log("Library load failed: " + e); }
        // One-time sweep: export any earlier songs' outputs that
        // predate auto-export, so past work reaches Downloads too.
        try {
            File[] dirs = outputsDir.listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    if (d.isDirectory() && new File(d, "score.abc").exists()
                            && !new File(d, ".exported").exists()) {
                        int n = exportSongOutputs(d);
                        if (n > 0) {
                            new FileOutputStream(new File(d, ".exported")).close();
                            log("Earlier song exported: Download/SheetSage2/" + d.getName() + "/ (" + n + " file(s))");
                        }
                    }
                }
            }
        } catch (Exception e) { log("Past-export sweep failed: " + e); }
        try {
            if (!modelReady() && !f32Ready()) log("First step: tap Download model (one-time, ~1.0 GB).");
            else if (!modelReady()) log("Note: Q8 pair not downloaded — GPU runs have no fast CPU fallback until it is.");
            String crash = CrashLog.read(this);
            if (crash != null && !crash.trim().isEmpty()) {
                expandLog();
                log("⚠ THE APP CRASHED LAST TIME. The crash log was saved — tap COPY CRASH LOG under this log and paste it to me, and I will fix the exact fault.");
                log(crash.length() > 3000 ? crash.substring(crash.length() - 3000) : crash);
            }
        } catch (Exception e) { log("Crash-log check failed: " + e); }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
            }
        } catch (Exception ignored) {}
        try { reattachRun(); } catch (Exception e) { log("Reattach failed: " + e); }
        try { maybeShowFirstRunGuide(); } catch (Exception ignored) {}
        try { maybeCheckForUpdate(); } catch (Exception ignored) {}
    }

    @Override protected void onDestroy() {
        stopPlayer();
        stopScorePlayer();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    // ------------------------------------------------------------ UI build
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable cardBg() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD); g.setCornerRadius(dp(16)); g.setStroke(dp(1), CARD_LINE);
        return g;
    }

    private TextView label(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        // The stock Button enforces an 88dp minimum width — in a row of
        // three that overflows the card and the last button is cut off
        // at the edge (user-reported on the SONG row). Kill the floor.
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextColor(primary ? Color.WHITE : TEXT);
        b.setTextSize(14);
        GradientDrawable g = new GradientDrawable();
        g.setColor(primary ? ACCENT : BTN);
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        lp.setMargins(0, 0, dp(8), 0);
        b.setLayoutParams(lp);
        b.setPadding(dp(14), 0, dp(14), 0);
        return b;
    }

    private void setToggle(Button b, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(on ? ACCENT : BTN);
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        b.setTextColor(on ? Color.WHITE : TEXT);
    }

    /** Small chip-style button for secondary actions (decluttered UI).
     *  Height matches button() (46dp): mixing 40dp chips with 46dp
     *  buttons in one row made the shorter one look cropped (measured
     *  in the user's screenshot: Cancel 100px vs Save 126px). */
    private Button chipButton(String text) {
        Button b = button(text, false);
        b.setTextSize(13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        lp.setMargins(0, 0, dp(8), dp(8));
        b.setLayoutParams(lp);
        return b;
    }

    /** Place a chip as an equal-width cell of the actions grid —
     *  uniform columns read as deliberate layout, not clutter. */
    private void gridCell(GridLayout grid, Button b) {
        gridCell(grid, b, 1);
    }

    private void gridCell(GridLayout grid, Button b, int span) {
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0;
        lp.height = dp(46);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, span, 1f);
        b.setLayoutParams(lp);
        b.setTextSize(12.5f);
        b.setPadding(dp(6), 0, dp(6), 0);
        grid.addView(b);
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(cardBg());
        c.setClipChildren(false);
        c.setClipToPadding(false);
        c.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(10));
        c.setLayoutParams(lp);
        return c;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        // TOP, never CENTER_VERTICAL: proven by the ShapeTest2
        // experiment (29 Nov 2026) — with CENTER_VERTICAL, a
        // fixed-height button beside a taller text sibling renders
        // ~4dp shorter with its top corners sliced off (block A/B:
        // 86px tall, top-corner travel 5px; block C with TOP: 95px,
        // travel 19px, symmetric). This was the user's long-running
        // "buttons cropped from top" defect.
        r.setGravity(Gravity.TOP);
        r.setClipChildren(false);
        r.setClipToPadding(false);
        return r;
    }

    /** Two buttons sharing a row in a 2:1 ratio — the download button
     *  gets the wide column, Delete the narrow one, and both rows of
     *  the MODEL card align into the same two columns. */
    private void ratioRow(Button wide, Button narrow) {
        LinearLayout.LayoutParams la = new LinearLayout.LayoutParams(0, dp(46), 2f);
        la.setMargins(0, dp(6), dp(8), dp(2));
        wide.setLayoutParams(la);
        wide.setTextSize(12);
        LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lb.setMargins(0, dp(6), 0, dp(2));
        narrow.setLayoutParams(lb);
        narrow.setTextSize(12);
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        // No fading edges / overscroll glow: the scroll fade was
        // eating the tops and bottoms of buttons sitting at the
        // viewport edges — they rendered with their corners
        // visually cut (user screenshots, 29 Nov 2026).
        scroll.setVerticalFadingEdgeEnabled(false);
        scroll.setFadingEdgeLength(0);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(14), dp(14), dp(20));
        scroll.addView(root);
        setContentView(scroll);

        // Header (Suno-style)
        LinearLayout header = row();
        TextView title = label("♪ SheetSage2", 26, TEXT, true);
        LinearLayout.LayoutParams tlp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(tlp2);
        header.addView(title);
        Button settingsBtn = chipButton("⚙ Settings");
        // Fixed width, NOT wrap-content: on the user's HyperOS build a
        // wrap-content button in a row renders with its top corners
        // visually cut (proven by the ShapeTest experiment, 29 Nov
        // 2026 — every fixed/weighted-size shape renders perfectly,
        // and the only buttons he kept flagging were wrap-content).
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(dp(124), dp(46));
        sblp.setMargins(0, 0, 0, dp(8));
        settingsBtn.setLayoutParams(sblp);
        settingsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSettings(); }
        });
        header.addView(settingsBtn);
        root.addView(header);
        root.addView(label("Audio → lead sheet · score · MIDI — local, offline, on your phone", 12.5f, MUTED, false));
        updateBanner = label("", 12.5f, ACCENT, true);
        updateBanner.setVisibility(View.GONE);
        updateBanner.setPadding(0, dp(6), 0, 0);
        root.addView(updateBanner);

        // Model card
        LinearLayout mc = card();
        mc.addView(label("MODEL", 11, MUTED, true));
        modelStatus = label("Checking…", 14, TEXT, false);
        mc.addView(modelStatus);
        modelProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        modelProgress.setMax(1000); modelProgress.setVisibility(View.GONE);
        mc.addView(modelProgress);
        LinearLayout mr = row();
        downloadBtn = chipButton("Download model (~1.0 GB)");
        downloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDownload(); }
        });
        mr.addView(downloadBtn);
        deleteQ8Btn = chipButton("Delete");
        deleteQ8Btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmDeleteModels(false); }
        });
        mr.addView(deleteQ8Btn);
        ratioRow(downloadBtn, deleteQ8Btn);
        mc.addView(mr);
        modelDesc = label("SheetSage2 Q8_0 (106 MB) + MERT-v2-FullSong Q8_0 (902 MB), from Hugging Face (Serveurperso/YuE2-GGUF). Stored in the app — no re-download.", 11, MUTED, false);
        mc.addView(modelDesc);
        mc.addView(label("GPU/F32 options live in Settings → Advanced — the main screen stays Q8-only.", 11, MUTED, false));
        root.addView(mc);

        // Song card
        LinearLayout sc = card();
        sc.addView(label("SONG", 11, MUTED, true));
        songTitle = label("No song loaded", 17, TEXT, true);
        sc.addView(songTitle);
        songMeta = label("Pick a song file (MP3, WAV, M4A, FLAC, OGG).", 12, MUTED, false);
        sc.addView(songMeta);
        LinearLayout sr = row();
        Button openBtn = button("Open Song…", false);
        openBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickSong(); }
        });
        Button playBtn = button("▶ Play original", false);
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { playSong(); }
        });
        Button stopBtn = button("■ Stop", false);
        stopBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stopPlayer(); }
        });
        // Equal thirds — three wrap-content buttons overflowed the
        // card and the last one was cut off at the edge. Bottom margin
        // included: with 0 the buttons rendered bottom-clipped.
        Button[] songBtns = {openBtn, playBtn, stopBtn};
        for (int i = 0; i < songBtns.length; i++) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, dp(46), 1f);
            blp.setMargins(0, dp(8), i < songBtns.length - 1 ? dp(8) : 0, dp(4));
            songBtns[i].setLayoutParams(blp);
            songBtns[i].setTextSize(13);
        }
        sr.addView(openBtn); sr.addView(playBtn); sr.addView(stopBtn);
        openBtn.setContentDescription("Open a song from your phone");
        playBtn.setContentDescription("Play the original song");
        sc.addView(sr);
        root.addView(sc);


        // Transcribe
        transcribeBtn = new Button(this);
        transcribeBtn.setText("TRANSCRIBE");
        transcribeBtn.setTextColor(Color.WHITE);
        transcribeBtn.setTextSize(16);
        transcribeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable tg = new GradientDrawable();
        tg.setColor(ACCENT); tg.setCornerRadius(dp(14));
        transcribeBtn.setBackground(tg);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        tlp.setMargins(0, 0, 0, dp(8));
        transcribeBtn.setLayoutParams(tlp);
        transcribeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startTranscription(); }
        });
        transcribeBtn.setContentDescription("Transcribe the loaded song to sheet music and MIDI");
        LinearLayout transcribeRow = row();
        LinearLayout.LayoutParams tblp = new LinearLayout.LayoutParams(0, dp(54), 1f);
        tblp.setMargins(0, 0, dp(8), dp(8));
        transcribeBtn.setLayoutParams(tblp);
        transcribeRow.addView(transcribeBtn);
        stopTranscribeBtn = button("■ Stop", false);
        stopTranscribeBtn.setContentDescription("Cancel the running transcription");
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(dp(96), dp(54));
        stlp.setMargins(0, 0, 0, dp(8));
        stopTranscribeBtn.setLayoutParams(stlp);
        stopTranscribeBtn.setVisibility(View.GONE);
        stopTranscribeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cancelTranscription(); }
        });
        transcribeRow.addView(stopTranscribeBtn);
        root.addView(transcribeRow);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(false);
        progress.setMax(1000);
        progress.setProgress(0);
        progress.setVisibility(View.GONE);
        root.addView(progress);
        statusLabel = label("", 12, MUTED, false);
        root.addView(statusLabel);

        buildScoreCard(root);

        // Results card
        LinearLayout rc = card();
        rc.addView(label("RESULTS", 11, MUTED, true));
        LinearLayout chips = row();
        chipBpm = chip("BPM"); chipKey = chip("KEY"); chipMeter = chip("METER");
        chips.addView(chipBpm); chips.addView(chipKey); chips.addView(chipMeter);
        rc.addView(chips);
        abcView = new TextView(this);
        abcView.setText("score.abc will appear here after transcription…");
        abcView.setTextColor(MUTED); abcView.setTextSize(11.5f);
        abcView.setTypeface(Typeface.MONOSPACE);
        abcView.setTextIsSelectable(true);
        // The ABC text gets its own fixed-height scrolling window
        // (v1.24, user request) so a long score no longer stretches
        // the whole app page.
        ScrollView abcScroll = new ScrollView(this);
        abcScroll.setVerticalFadingEdgeEnabled(false);
        abcScroll.setFadingEdgeLength(0);
        abcScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        abcScroll.setNestedScrollingEnabled(true);
        abcScroll.setVerticalScrollBarEnabled(true);
        abcScroll.addView(abcView);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(200));
        alp.setMargins(0, dp(6), 0, dp(6));
        abcScroll.setLayoutParams(alp);
        rc.addView(abcScroll);
        LinearLayout rr = row();
        exportBtn = button("Export / Share…", false);
        exportBtn.setEnabled(false);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showExportShareMenu(); }
        });
        copyAbcBtn = button("Copy ABC", false);
        copyAbcBtn.setEnabled(false);
        copyAbcBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (currentAbc != null) {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("score.abc", currentAbc));
                    toast("ABC copied to clipboard");
                }
            }
        });
        rr.addView(exportBtn); rr.addView(copyAbcBtn);
        rc.addView(rr);
        root.addView(rc);

        // Log card (collapsible — decluttered UI)
        LinearLayout lc = card();
        LinearLayout lch = row();
        TextView logTitle = label("LOG", 11, MUTED, true);
        LinearLayout.LayoutParams ltp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        logTitle.setLayoutParams(ltp);
        lch.addView(logTitle);
        logToggle = label("Show ▾", 12, ACCENT, false);
        logToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setLogExpanded(!logExpanded); }
        });
        lch.addView(logToggle);
        lc.addView(lch);
        logBody = new LinearLayout(this);
        logBody.setOrientation(LinearLayout.VERTICAL);
        logBody.setVisibility(View.GONE);
        logView = new TextView(this);
        logView.setTextColor(MUTED);
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logBody.addView(logView);
        LinearLayout lcr = row();
        Button copyLogBtn = chipButton("Copy log");
        copyLogBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String t = logView.getText().toString();
                if (t.trim().isEmpty()) {
                    toast("Log is empty");
                    return;
                }
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("SheetSage2 log", t));
                toast("Log copied — paste it to me");
            }
        });
        LinearLayout.LayoutParams lc1 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lc1.setMargins(0, 0, dp(8), dp(8));
        copyLogBtn.setLayoutParams(lc1);
        lcr.addView(copyLogBtn);
        Button copyCrashBtn = chipButton("Copy crash log");
        copyCrashBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String crash = CrashLog.read(MainActivity.this);
                if (crash == null || crash.trim().isEmpty()) {
                    toast("No crash log saved");
                    return;
                }
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("SheetSage2 crash log", crash));
                CrashLog.clear(MainActivity.this);
                toast("Crash log copied — paste it to me");
            }
        });
        LinearLayout.LayoutParams lc2 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lc2.setMargins(0, 0, 0, dp(8));
        copyCrashBtn.setLayoutParams(lc2);
        lcr.addView(copyCrashBtn);
        Button shareCrashBtn = chipButton("Share crash log");
        shareCrashBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { shareCrashLog(); }
        });
        LinearLayout.LayoutParams lc3 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lc3.setMargins(dp(8), 0, 0, dp(8));
        shareCrashBtn.setLayoutParams(lc3);
        lcr.addView(shareCrashBtn);
        logBody.addView(lcr);
        lc.addView(logBody);
        root.addView(lc);

        // Library (collapsible)
        LinearLayout lib = card();
        LinearLayout libh = row();
        TextView libTitle = label("LIBRARY — RECENT TRANSCRIPTIONS", 11, MUTED, true);
        libTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        libh.addView(libTitle);
        libToggle = label("Show ▾", 12, ACCENT, false);
        libToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                libExpanded = !libExpanded;
                libBody.setVisibility(libExpanded ? View.VISIBLE : View.GONE);
                libToggle.setText(libExpanded ? "Hide ▴" : "Show ▾");
            }
        });
        libh.addView(libToggle);
        lib.addView(libh);
        libBody = new LinearLayout(this);
        libBody.setOrientation(LinearLayout.VERTICAL);
        libBody.setVisibility(View.GONE);
        libSearchBox = new android.widget.EditText(this);
        libSearchBox.setHint("Search library…");
        libSearchBox.setTextColor(TEXT); libSearchBox.setHintTextColor(MUTED);
        libSearchBox.setTextSize(13);
        libSearchBox.setSingleLine(true);
        libSearchBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence t, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence t, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                libSearch = e == null ? "" : e.toString();
                refreshLibrary();
            }
        });
        libBody.addView(libSearchBox);
        // One quiet toolbar row (v1.31): sort + clear-old as small text
        // buttons and the storage total as plain text — no full-width
        // button stack.
        LinearLayout libTools = row();
        libTools.setGravity(Gravity.CENTER_VERTICAL);
        Button sortBtn = chipButton("Sort: Date");
        sortBtn.setTextSize(11);
        sortBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                libSortName = !libSortName;
                ((Button) v).setText(libSortName ? "Sort: Name" : "Sort: Date");
                refreshLibrary();
            }
        });
        Button clearOldBtn = chipButton("Clear old");
        clearOldBtn.setTextSize(11);
        clearOldBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClearOldOutputs(); }
        });
        LinearLayout.LayoutParams ltp1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        ltp1.setMargins(0, dp(2), dp(8), dp(2));
        sortBtn.setLayoutParams(ltp1);
        LinearLayout.LayoutParams ltp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        ltp2.setMargins(0, dp(2), dp(8), dp(2));
        clearOldBtn.setLayoutParams(ltp2);
        libTools.addView(sortBtn); libTools.addView(clearOldBtn);
        libStorageLabel = label("", 11, MUTED, false);
        libStorageLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        libTools.addView(libStorageLabel);
        libBody.addView(libTools);
        libraryList = new LinearLayout(this);
        libraryList.setOrientation(LinearLayout.VERTICAL);
        libBody.addView(libraryList);
        lib.addView(libBody);
        root.addView(lib);
    }

    private void setLogExpanded(boolean on) {
        logExpanded = on;
        if (logBody != null) logBody.setVisibility(on ? View.VISIBLE : View.GONE);
        if (logToggle != null) logToggle.setText(on ? "Hide ▴" : "Show ▾");
    }

    private void expandLog() {
        ui.post(new Runnable() {
            @Override public void run() { setLogExpanded(true); }
        });
    }

    // ------------------------------------------------------------ score card (reference UI)
    private TextView segButton(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(9), dp(6), dp(9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        t.setLayoutParams(lp);
        return t;
    }

    private void styleSeg() {
        TextView[] segs = {segFull, segMelody, segNone};
        for (int i = 0; i < segs.length; i++) {
            GradientDrawable g = new GradientDrawable();
            boolean on = (i == mode);
            g.setColor(on ? BTN2 : Color.TRANSPARENT);
            g.setCornerRadius(dp(9));
            segs[i].setBackground(g);
            segs[i].setTextColor(on ? Color.WHITE : MUTED);
            segs[i].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }




    /** v1.39: one visibility rule for the score sheet area — the
     *  notation stack shows only in a score mode WITH a score; the
     *  placeholder shows in a score mode WITHOUT one; MODE_NONE
     *  hides both (same end states as v1.38's loadResults/setMode). */
    private void updateScoreVisibility() {
        boolean show = (mode != MODE_NONE) && currentHasScore;
        if (scoreStack != null) scoreStack.setVisibility(show ? View.VISIBLE : View.GONE);
        if (scorePlaceholder != null)
            scorePlaceholder.setVisibility(mode != MODE_NONE && !currentHasScore
                    ? View.VISIBLE : View.GONE);
    }

    private void setMode(int m) {
        mode = m;
        styleSeg();
        updateScoreVisibility();
        if (currentAbc != null && mode != MODE_NONE) renderNotation();
    }

    private void buildScoreCard(LinearLayout root) {
        LinearLayout sc = card();
        scoreCard = sc;
        // v1.38: card header row — "SCORE (ABC)" title on the left,
        // the Full screen chip right-aligned on the SAME row. In
        // v1.37 the Full screen button sat mid-grid (row 3, beside
        // "Instrumental") and read as randomly placed (Rabby); its
        // proper place is the header, next to the title of the thing
        // it enlarges. ~36dp tall, accent-filled (same treatment as
        // the Listen button), enabled only when a score exists —
        // the enable call lives in loadResults, as before.
        LinearLayout scoreHead = row();
        TextView scoreTitle = label("SCORE (ABC)", 15, TEXT, true);
        scoreTitle.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        scoreHead.addView(scoreTitle);
        fullScreenBtn = chipButton("⛶ Full screen");
        fullScreenBtn.setTextSize(12.5f);
        fullScreenBtn.setEnabled(false);
        fullScreenBtn.setContentDescription("Open the score full screen with zoom");
        LinearLayout.LayoutParams fslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        fslp.setMargins(dp(8), 0, 0, 0);
        fullScreenBtn.setLayoutParams(fslp);
        fullScreenBtn.setPadding(dp(12), 0, dp(12), 0);
        setToggle(fullScreenBtn, true);   // accent fill + white text
        fullScreenBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openScoreViewer(); }
        });
        scoreHead.addView(fullScreenBtn);
        sc.addView(scoreHead);

        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(BTN); sbg.setCornerRadius(dp(11));
        seg.setBackground(sbg);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(10), 0, dp(6));
        seg.setLayoutParams(slp);
        segFull = segButton("Melody + chords");
        segMelody = segButton("Melody");
        segNone = segButton("No score");
        segFull.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setMode(MODE_FULL); } });
        segMelody.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setMode(MODE_MELODY); } });
        segNone.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setMode(MODE_NONE); } });
        seg.addView(segFull); seg.addView(segMelody); seg.addView(segNone);
        sc.addView(seg);
        styleSeg();

        sc.addView(label("Melody + chords / Melody also sets the next transcription.", 11.5f, MUTED, false));

        // white score sheet
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable wbg = new GradientDrawable();
        wbg.setColor(Color.WHITE); wbg.setCornerRadius(dp(12));
        sheet.setBackground(wbg);
        sheet.setPadding(dp(6), dp(6), dp(6), dp(6));
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.setMargins(0, dp(10), 0, dp(10));
        sheet.setLayoutParams(shlp);
        scorePlaceholder = new TextView(this);
        scorePlaceholder.setText("Your score will appear here after transcription.");
        scorePlaceholder.setTextColor(Color.rgb(90, 90, 105));
        scorePlaceholder.setTextSize(12.5f);
        scorePlaceholder.setPadding(dp(10), dp(16), dp(10), dp(16));
        sheet.addView(scorePlaceholder);
        // v1.39: the sheet area is GenerateMIDI's notation_stack in
        // Android form — a FrameLayout holding the ABCjs WebView
        // (layer 0) and an ABC-text fallback in its own scroller
        // (layer 1). The WebView scrolls the engraved sheet inside
        // the same fixed-height window (v1.24) the hand-drawn view
        // used; visibility toggles target the stack.
        scoreStack = new FrameLayout(this);
        scoreStack.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(360)));
        scoreStack.setVisibility(View.GONE);
        scoreWeb = makeNotationWebView(false);
        scoreWeb.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return true; }
            @Override public void onPageFinished(WebView v, String url) {
                // Mirror of GenerateMIDI's _notation_loaded: renders
                // issued before the page is ready are deferred to here.
                notationPageLoaded = true;
                if (currentAbc != null && !notationAbc.isEmpty()) renderNotation();
            }
        });
        scoreWeb.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scoreStack.addView(scoreWeb);
        scoreFallbackScroll = new ScrollView(this);
        scoreFallbackScroll.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scoreFallbackScroll.setVisibility(View.GONE);
        scoreFallbackText = new TextView(this);
        scoreFallbackText.setText("Notation appears here after a run.");
        scoreFallbackText.setTextColor(Color.rgb(35, 35, 45));
        scoreFallbackText.setTextSize(11.5f);
        scoreFallbackText.setTypeface(Typeface.MONOSPACE);
        scoreFallbackText.setPadding(dp(10), dp(10), dp(10), dp(10));
        scoreFallbackScroll.addView(scoreFallbackText);
        scoreStack.addView(scoreFallbackScroll);
        // Debounced re-render when the sheet's width changes
        // (rotation, split-screen) — GenerateMIDI's resize hook.
        scoreWeb.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int orr, int ob) {
                if ((r - l) == (orr - ol)) return;
                ui.removeCallbacks(notationResizeRunnable);
                ui.postDelayed(notationResizeRunnable, 300);
            }
        });
        scoreWeb.loadUrl("file:///android_asset/notation.html");
        sheet.addView(scoreStack);
        sc.addView(sheet);

        // player row
        LinearLayout pr = row();
        listenBtn = button("▷ Listen", true);
        listenBtn.setEnabled(false);
        listenBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleListen(); }
        });
        pr.addView(listenBtn);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setProgressTintList(ColorStateList.valueOf(PINK));
        seekBar.setThumbTintList(ColorStateList.valueOf(PINK));
        LinearLayout.LayoutParams sklp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        seekBar.setLayoutParams(sklp);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser && scorePlayer != null) {
                    int dur = scorePlayer.getDuration();
                    if (dur > 0) scorePlayer.seekTo(dur * p / 1000);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        pr.addView(seekBar);
        timeLabel = label("0:00 / 0:00", 11.5f, MUTED, false);
        pr.addView(timeLabel);
        sc.addView(pr);

        GridLayout actions = new GridLayout(this);
        actions.setColumnCount(2);
        actions.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Button editBtn = chipButton("✎ Edit");
        editBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { editAbc(); }
        });
        Button songbookBtn = chipButton("Songbook");
        songbookBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSongbook(); }
        });
        midiBtn = chipButton("⬇ MIDI");
        midiBtn.setEnabled(false);
        midiBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportMidi(); }
        });
        pdfBtn = chipButton("PDF");
        pdfBtn.setEnabled(false);
        pdfBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportPdf(); }
        });
        // v1.38: the Full screen button is NO longer a grid cell —
        // it lives in the SCORE card header (see above).
        instrBtn = chipButton("Instrumental");
        instrBtn.setEnabled(false);
        instrBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                instrumental = !instrumental;
                setToggle(instrBtn, instrumental);
                restartPlaybackKeepingPosition();
            }
        });
        voiceDownBtn = chipButton("↓ Voice −8va");
        voiceDownBtn.setEnabled(false);
        voiceDownBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                transpose = (transpose == -12) ? 0 : -12;
                refreshVoiceToggles();
                restartPlaybackKeepingPosition();
            }
        });
        voiceUpBtn = chipButton("↑ Voice +8va");
        voiceUpBtn.setEnabled(false);
        voiceUpBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                transpose = (transpose == 12) ? 0 : 12;
                refreshVoiceToggles();
                restartPlaybackKeepingPosition();
            }
        });
        voice2Btn = chipButton("Voice 2");
        voice2Btn.setEnabled(false);
        voice2Btn.setContentDescription("Show or hide the second voice staff");
        voice2Btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showVoice2 = !showVoice2;
                setToggle(voice2Btn, showVoice2);
                renderNotation();   // v1.39: display ABC drops/adds the V:2 voice
            }
        });
        shareBtn = chipButton("Share…");
        shareBtn.setEnabled(false);
        shareBtn.setContentDescription("Share or export the score, MIDI, PDF or MusicXML");
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showExportShareMenu(); }
        });
        // v1.38 grid order (Full screen moved to the header):
        // Edit/Songbook, MIDI/PDF, Instrumental/Voice 2,
        // Voice −8va/Share…, Voice +8va (full width).
        gridCell(actions, editBtn);
        gridCell(actions, songbookBtn);
        gridCell(actions, midiBtn);
        gridCell(actions, pdfBtn);
        gridCell(actions, instrBtn);
        gridCell(actions, voice2Btn);
        gridCell(actions, voiceDownBtn);
        gridCell(actions, shareBtn);
        gridCell(actions, voiceUpBtn, 2);
        sc.addView(actions);

        // Playback extras — transpose/tempo sliders, shown only when a
        // score is loaded (v1.30, inside the Listen area, no new card).
        playbackExtras = new LinearLayout(this);
        playbackExtras.setOrientation(LinearLayout.VERTICAL);
        playbackExtras.setVisibility(View.GONE);
        final TextView transposeLabel = label("Transpose: 0 semitones", 12, MUTED, false);
        playbackExtras.addView(transposeLabel);
        SeekBar transposeSeek = new SeekBar(this);
        transposeSeek.setMax(12); transposeSeek.setProgress(6);
        transposeSeek.setContentDescription("Transpose playback, minus 6 to plus 6 semitones");
        transposeSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int pr, boolean fromUser) {
                transposeLabel.setText("Transpose: " + (pr - 6) + " semitones");
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                semiTranspose = sb.getProgress() - 6;
                lastGenTranspose = Integer.MIN_VALUE;
                restartPlaybackKeepingPosition();
            }
        });
        playbackExtras.addView(transposeSeek);
        final TextView tempoLabel = label("Tempo: 100%", 12, MUTED, false);
        playbackExtras.addView(tempoLabel);
        SeekBar tempoSeek = new SeekBar(this);
        tempoSeek.setMax(100); tempoSeek.setProgress(50);
        tempoSeek.setContentDescription("Playback tempo, 50 to 150 percent");
        tempoSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int pr, boolean fromUser) {
                tempoPct = 50 + pr;
                tempoLabel.setText("Tempo: " + tempoPct + "%");
                if (fromUser) applyTempo();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        playbackExtras.addView(tempoSeek);
        sc.addView(playbackExtras);

        root.addView(sc);
    }

    private void refreshVoiceToggles() {
        setToggle(voiceDownBtn, transpose == -12);
        setToggle(voiceUpBtn, transpose == 12);
    }

    private TextView chip(final String name) {
        TextView t = new TextView(this);
        t.setText(name + "\n—");
        t.setTextColor(TEXT); t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(BTN); g.setCornerRadius(dp(12)); g.setStroke(dp(1), CARD_LINE);
        t.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(58), 1f);
        lp.setMargins(dp(3), dp(6), dp(3), dp(8));
        t.setLayoutParams(lp);
        return t;
    }

    private void setChip(TextView chip, String name, String value) {
        chip.setText(name + "\n" + value);
    }

    private static String fmtTime(int ms) {
        int s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    // ------------------------------------------------------------ helpers
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void log(final String s) {
        ui.post(new Runnable() {
            @Override public void run() {
                logBuf.append(s).append('\n');
                while (logBuf.length() > 6000) {
                    int nl = logBuf.indexOf("\n", logBuf.length() - 6000);
                    if (nl < 0) break;
                    logBuf.delete(0, nl + 1);
                }
                logView.setText(logBuf.toString());
            }
        });
    }

    private static String fmtSize(long bytes) {
        if (bytes >= 1_000_000_000L) return String.format(Locale.US, "%.2f GB", bytes / 1e9);
        if (bytes >= 1_000_000L) return String.format(Locale.US, "%.1f MB", bytes / 1e6);
        return (bytes / 1024) + " KB";
    }

    private File headFile() { return new File(modelsDir, HEAD_FILE); }
    private File mertFile() { return new File(modelsDir, MERT_FILE); }
    private File headF32File() { return new File(modelsDir, HEAD_F32_FILE); }
    private File mertF32File() { return new File(modelsDir, MERT_F32_FILE); }

    private boolean modelReady() {
        return headFile().length() > HEAD_MIN && mertFile().length() > MERT_MIN;
    }

    private boolean f32Ready() {
        return headF32File().length() > HEAD_F32_MIN && mertF32File().length() > MERT_F32_MIN;
    }



    private void refreshModelStatus() {
        if (modelReady()) {
            modelStatus.setText("CPU model (Q8): Ready ✓ (" + fmtSize(headFile().length() + mertFile().length()) + ")");
            downloadBtn.setText("Re-download");
            if (modelDesc != null) modelDesc.setVisibility(View.GONE);
        } else {
            if (modelDesc != null) modelDesc.setVisibility(View.VISIBLE);
            String have = "";
            if (headFile().exists()) have += " head " + fmtSize(headFile().length());
            if (mertFile().exists()) have += " mert " + fmtSize(mertFile().length());
            modelStatus.setText("CPU model (Q8): Not downloaded" + (have.isEmpty() ? "" : " (" + have.trim() + ")"));
            downloadBtn.setText("Download model (~1.0 GB)");
        }
        if (deleteQ8Btn != null) {
            deleteQ8Btn.setVisibility(headFile().length() + mertFile().length() > 0
                    ? View.VISIBLE : View.GONE);
        }
        if (deleteF32Btn != null) {
            deleteF32Btn.setVisibility(headF32File().length() + mertF32File().length() > 0
                    ? View.VISIBLE : View.GONE);
        }
        if (f32Status != null) {
            if (f32Ready()) {
                f32Status.setText("GPU model (F32): Ready ✓ (" + fmtSize(headF32File().length() + mertF32File().length()) + ")");
                if (downloadF32Btn != null) downloadF32Btn.setText("Re-download F32");
                if (f32Desc != null) f32Desc.setVisibility(View.GONE);
            } else {
                if (f32Desc != null) f32Desc.setVisibility(View.VISIBLE);
                String have = "";
                if (headF32File().exists()) have += " head " + fmtSize(headF32File().length());
                if (mertF32File().exists()) have += " mert " + fmtSize(mertF32File().length());
                f32Status.setText("GPU model (F32): Not downloaded" + (have.isEmpty() ? "" : " (" + have.trim() + ")"));
                if (downloadF32Btn != null) downloadF32Btn.setText("Download F32 for GPU (~2.76 GB)");
            }
        }
    }

    // ------------------------------------------------------------ download
    private void toggleDownload() {
        if (downloading) {
            if (downloader != null) downloader.cancel();
            return;
        }
        downloading = true;
        downloader = new Downloader();
        downloadBtn.setText("Cancel download");
        modelProgress.setVisibility(View.VISIBLE);
        modelProgress.setProgress(0);
        acquireWakeLock();
        new Thread(new Runnable() {
            @Override public void run() {
                Downloader.Listener listener = new Downloader.Listener() {
                    @Override public void onProgress(final String name, final long done, final long total) {
                        ui.post(new Runnable() {
                            @Override public void run() {
                                modelStatus.setText("Downloading " + name + " — " + fmtSize(done)
                                        + (total > 0 ? " / " + fmtSize(total) : ""));
                                if (total > 0) modelProgress.setProgress((int) (1000 * done / total));
                            }
                        });
                    }
                    @Override public void onFileDone(String name) { log("Downloaded: " + name); }
                    @Override public void onError(final String message) { log("Download error: " + message); }
                };
                boolean ok = true;
                if (headFile().length() <= HEAD_MIN) ok = downloader.download(MODEL_REPO + HEAD_FILE, headFile(), listener);
                if (ok && mertFile().length() <= MERT_MIN) ok = downloader.download(MODEL_REPO + MERT_FILE, mertFile(), listener);
                final boolean success = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        downloading = false;
                        modelProgress.setVisibility(View.GONE);
                        releaseWakeLock();
                        refreshModelStatus();
                        if (success && modelReady()) {
                            log("Model ready ✓ — pick a song and TRANSCRIBE.");
                            toast("Model ready ✓");
                        }
                    }
                });
            }
        }).start();
    }



    /** Delete one model pair (with confirmation) to reclaim storage. */
    private void confirmDeleteModels(final boolean f32) {
        if (downloading) { toast("Wait for the download to finish"); return; }
        if (transcribing) { toast("Wait for the transcription to finish"); return; }
        final File head = f32 ? headF32File() : headFile();
        final File mert = f32 ? mertF32File() : mertFile();
        long size = head.length() + mert.length();
        if (size == 0) { toast("Nothing to delete"); return; }
        styledConfirm("Delete " + (f32 ? "F32" : "Q8") + " models?",
                "Frees " + fmtSize(size) + ". You can re-download them anytime from this card.",
                "Delete", true, new StyledAction() {
                    @Override public void run(Dialog d) {
                        long freed = head.length() + mert.length();
                        head.delete();
                        mert.delete();
                        new File(head.getAbsolutePath() + ".part").delete();
                        new File(mert.getAbsolutePath() + ".part").delete();
                        refreshModelStatus();
                        log("Deleted the " + (f32 ? "F32" : "Q8") + " models — freed " + fmtSize(freed) + ".");
                        toast("Models deleted");
                    }
                });
    }

    /** F32 pair download (GPU mode) — same flow as the Q8 pair. */
    private void toggleDownloadF32() {
        if (downloading) {
            if (downloader != null) downloader.cancel();
            return;
        }
        downloading = true;
        downloader = new Downloader();
        if (downloadF32Btn != null) downloadF32Btn.setText("Cancel download");
        modelProgress.setVisibility(View.VISIBLE);
        modelProgress.setProgress(0);
        acquireWakeLock();
        new Thread(new Runnable() {
            @Override public void run() {
                Downloader.Listener listener = new Downloader.Listener() {
                    @Override public void onProgress(final String name, final long done, final long total) {
                        ui.post(new Runnable() {
                            @Override public void run() {
                                f32Status.setText("Downloading " + name + " — " + fmtSize(done)
                                        + (total > 0 ? " / " + fmtSize(total) : ""));
                                if (total > 0) modelProgress.setProgress((int) (1000 * done / total));
                            }
                        });
                    }
                    @Override public void onFileDone(String name) { log("Downloaded: " + name); }
                    @Override public void onError(final String message) { log("Download error: " + message); }
                };
                boolean ok = true;
                if (headF32File().length() <= HEAD_F32_MIN) ok = downloader.download(MODEL_REPO + HEAD_F32_FILE, headF32File(), listener);
                if (ok && mertF32File().length() <= MERT_F32_MIN) ok = downloader.download(MODEL_REPO + MERT_F32_FILE, mertF32File(), listener);
                final boolean success = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        downloading = false;
                        modelProgress.setVisibility(View.GONE);
                        releaseWakeLock();
                        refreshModelStatus();
                        if (success && f32Ready()) {
                            log("F32 models ready ✓ — set Settings → GPU (Vulkan) and transcribe.");
                            toast("F32 models ready ✓");
                        }
                    }
                });
            }
        }).start();
    }

    private void acquireWakeLock() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SheetSage2:work");
        wakeLock.acquire(20 * 60 * 1000L);
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    // ------------------------------------------------------------ song pick/play
    private void pickSong() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        startActivityForResult(intent, 42);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 43) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) importSettingsBackup(data.getData());
            return;
        }
        if (requestCode != 42 || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String name = displayName(uri);
                    if (name == null || name.isEmpty()) name = "song.mp3";
                    File dest = new File(songsDir, sanitize(name));
                    ContentResolver cr = getContentResolver();
                    InputStream in = cr.openInputStream(uri);
                    FileOutputStream out = new FileOutputStream(dest);
                    byte[] buf = new byte[256 * 1024];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.close(); in.close();
                    final File f = dest; final String nm = name;
                    ui.post(new Runnable() {
                        @Override public void run() { setSong(f, nm); }
                    });
                } catch (Exception e) {
                    log("Could not load song: " + e.getMessage());
                }
            }
        }).start();
    }

    private String displayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    private static String sanitize(String name) {
        String s = name.replaceAll("[^\\w\\-. ]+", "_").trim();
        return s.isEmpty() ? "song.mp3" : s;
    }

    private void setSong(File f, String display) {
        stopPlayer();
        currentSong = f;
        currentSongName = display;
        songTitle.setText(display);
        final File ff = f;
        songMeta.setText(f.getName() + " · " + fmtSize(f.length()));
        new Thread(new Runnable() {
            @Override public void run() {
                final double dur = AudioTools.durationSec(ff);
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (currentSong == ff) songMeta.setText(ff.getName() + " · " + fmtSize(ff.length())
                                + (dur > 0 ? " · " + fmtTime((int) (dur * 1000)) : " · format will be converted if needed"));
                    }
                });
            }
        }).start();
        setChip(chipBpm, "BPM", "—"); setChip(chipKey, "KEY", "—"); setChip(chipMeter, "METER", "—");
        log("Loaded: " + display);
    }

    private void playSong() {
        if (currentSong == null) { toast("Open a song first"); return; }
        try {
            if (player == null) {
                player = new MediaPlayer();
                player.setDataSource(currentSong.getAbsolutePath());
                player.prepare();
            }
            player.start();
        } catch (Exception e) {
            log("Playback error: " + e.getMessage());
        }
    }

    private void stopPlayer() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            player.release();
            player = null;
        }
    }

    // ------------------------------------------------------------ score playback (Listen)
    private File playbackFile() {
        File f = new File(currentOutDir, "playback.mid");
        int effTranspose = transpose + semiTranspose;
        if (lastGenTranspose != effTranspose || lastGenInstr != instrumental || !f.exists()) {
            if (AbcMidi.convert(currentAbc, f, effTranspose, !instrumental)) {
                lastGenTranspose = effTranspose;
                lastGenInstr = instrumental;
            }
        }
        return f;
    }

    private void applyTempo() {
        if (scorePlayer == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                PlaybackParams pp = new PlaybackParams();
                pp.setSpeed(tempoPct / 100f);
                scorePlayer.setPlaybackParams(pp);
            }
        } catch (Exception ignored) {}
    }

    private void toggleListen() {
        if (currentAbc == null || currentOutDir == null) { toast("Transcribe a song first"); return; }
        if (scorePlayer != null && scorePlayer.isPlaying()) {
            scorePlayer.pause();
            listenBtn.setText("▷ Listen");
            return;
        }
        startScorePlayback(0);
    }


    private void startScorePlayback(int seekMs) {
        try {
            stopScorePlayer();
            File f = playbackFile();
            if (!f.exists()) { toast("No MIDI yet"); return; }
            scorePlayer = new MediaPlayer();
            scorePlayer.setDataSource(f.getAbsolutePath());
            scorePlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) {
                    listenBtn.setText("▷ Listen");
                    seekBar.setProgress(0);
                    // v1.39: no staff playhead to reset (see playUpdater).
                }
            });
            scorePlayer.prepare();
            if (seekMs > 0) scorePlayer.seekTo(seekMs);
            applyTempo();
            scorePlayer.start();
            listenBtn.setText("❚❚ Pause");
            ui.post(playUpdater);
        } catch (Exception e) {
            log("Listen error: " + e.getMessage());
        }
    }

    private void restartPlaybackKeepingPosition() {
        if (currentAbc == null) return;
        if (scorePlayer != null && scorePlayer.isPlaying()) {
            int pos = scorePlayer.getCurrentPosition();
            startScorePlayback(pos);
        }
    }

    private void stopScorePlayer() {
        if (scorePlayer != null) {
            try { scorePlayer.stop(); } catch (Exception ignored) {}
            scorePlayer.release();
            scorePlayer = null;
        }
        if (listenBtn != null) listenBtn.setText("▷ Listen");
    }

    // ------------------------------------------------------------ notation (v1.39: ABCjs, the GenerateMIDI pattern)
    /** One WebView configuration for every notation surface (card,
     *  full-screen viewer, PDF): JavaScript on ONLY for the bundled
     *  local page, file access limited to the app assets, network
     *  loads blocked, all navigation refused by the clients. The
     *  page (assets/notation.html) and the ABCjs bundle are local
     *  files — the score renders fully offline. */
    private WebView makeNotationWebView(boolean zoomable) {
        WebView wv = new WebView(this);
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setAllowContentAccess(false);
        s.setBlockNetworkLoads(true);
        s.setBuiltInZoomControls(zoomable);
        s.setDisplayZoomControls(false);
        s.setSupportZoom(zoomable);
        s.setUseWideViewPort(zoomable);
        s.setLoadWithOverviewMode(zoomable);
        wv.setBackgroundColor(Color.WHITE);
        return wv;
    }

    /** ABCjs's in-SVG margins, MEASURED in the Node/jsdom harness
     *  against the vendored bundle (v1.40): the rendered SVG's total
     *  width is ALWAYS staffwidth + 30 — ABCjs lays the staff span
     *  from x=15 to x=staffwidth+15 inside a viewBox of
     *  staffwidth+30, regardless of staff labels (long, short or
     *  none), title, chords or the responsive option. v1.39 passed
     *  viewport−20 and the harness page padded 8+8, so the sheet's
     *  intrinsic width exceeded its container and the right edge
     *  (last bar, last chord) clipped on device. v1.40 zeroes the
     *  page's horizontal padding and subtracts the full 30 here, so
     *  viewBox width == WebView CSS width exactly. */
    private static final int ABCJS_SVG_EXTRA = 30;

    /** The staff width for the card's WebView, in CSS px — the same
     *  formula shape as GenerateMIDI's _notation_width (pane width
     *  minus what the renderer adds around the staff; 720 before
     *  first layout). */
    private int notationWidthCss() {
        int px = scoreWeb != null ? scoreWeb.getWidth() : 0;
        float density = getResources().getDisplayMetrics().density;
        int css = density > 0 ? Math.round(px / density) : px;
        if (css > 100) return Math.max(240, css - ABCJS_SVG_EXTRA);
        return 720;
    }

    private static int parseJsInt(String v) {
        if (v == null) return 0;
        try { return Integer.parseInt(v.trim().replace("\"", "")); }
        catch (Exception e) { return 0; }
    }

    private static String htmlEscape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private void showScoreWebLayer() {
        if (scoreWeb != null) scoreWeb.setVisibility(View.VISIBLE);
        if (scoreFallbackScroll != null) scoreFallbackScroll.setVisibility(View.GONE);
    }

    private void showScoreTextLayer() {
        if (scoreWeb != null) scoreWeb.setVisibility(View.GONE);
        if (scoreFallbackScroll != null) scoreFallbackScroll.setVisibility(View.VISIBLE);
    }

    /** GenerateMIDI's _render_notation, mirrored: prepare the
     *  display ABC (DisplayAbc — stored ABC untouched), hand it to
     *  the page's renderAbc at the current width, then verify.
     *  Calls made before the harness page has loaded are deferred
     *  by the page-finished callback, exactly as on the PC. */
    private void renderNotation() {
        if (currentAbc == null) { notationAbc = ""; return; }
        notationAbc = DisplayAbc.prepare(currentAbc, showVoice2, mode == MODE_FULL);
        notationGen++;
        notationVerifyAttempts = 0;
        notationFallbackReason = null;
        if (scoreWeb == null) {
            notationFallBack("Notation renderer produced no output — showing score text.");
            return;
        }
        showScoreWebLayer();
        if (!notationPageLoaded) return;   // _notation_loaded equivalent renders it
        notationLastWidthCss = notationWidthCss();
        scoreWeb.evaluateJavascript(
                "renderAbc(" + JSONObject.quote(notationAbc) + ", "
                        + notationLastWidthCss + ", false)", null);
        if (!notationAbc.trim().isEmpty()) {
            ui.removeCallbacks(notationVerifyRunnable);
            ui.postDelayed(notationVerifyRunnable, 300);
        }
    }

    /** The self-verification poll, GenerateMIDI's _notation_verify_tick:
     *  every 300 ms, up to 10 attempts (~3 s), check that a real SVG
     *  exists in #notation; a newer render (generation change)
     *  supersedes the check. */
    private final Runnable notationVerifyRunnable = new Runnable() {
        @Override public void run() {
            if (scoreWeb == null) return;
            final int gen = notationGen;
            notationVerifyAttempts++;
            scoreWeb.evaluateJavascript(
                    "document.querySelectorAll('#notation svg').length",
                    new ValueCallback<String>() {
                        @Override public void onReceiveValue(String v) {
                            if (gen != notationGen) return;   // superseded
                            if (parseJsInt(v) > 0) return;    // engraved — done
                            if (notationVerifyAttempts >= 10) {
                                notationFallBack("Notation renderer produced no output — showing score text.");
                            } else {
                                ui.postDelayed(notationVerifyRunnable, 300);
                            }
                        }
                    });
        }
    };

    /** GenerateMIDI's _notation_maybe_rerender: debounced (300 ms)
     *  re-render when the sheet's width actually changed, only
     *  while the web layer is the one showing. */
    private final Runnable notationResizeRunnable = new Runnable() {
        @Override public void run() {
            if (scoreWeb == null || notationAbc == null || notationAbc.isEmpty()) return;
            if (scoreWeb.getVisibility() != View.VISIBLE) return;
            int w = notationWidthCss();
            if (Math.abs(w - notationLastWidthCss) < 8) return;
            renderNotation();
        }
    };

    /** GenerateMIDI's _notation_fall_back: switch the stack to the
     *  ABC text and put the reason in the status line as well as
     *  the log — never a silent blank. */
    private void notationFallBack(String reason) {
        notationFallbackReason = reason;
        if (scoreFallbackText != null) {
            scoreFallbackText.setText(notationAbc == null || notationAbc.isEmpty()
                    ? "Notation appears here after a run." : notationAbc);
        }
        showScoreTextLayer();
        if (statusLabel != null) {
            String cur = statusLabel.getText().toString();
            if (!cur.contains(reason)) statusLabel.setText((cur + " " + reason).trim());
        }
        log(reason);
    }

    // ------------------------------------------------------------ full-screen score viewer (v1.39)
    /** The full-screen viewer Rabby asked for in v1.37, rebuilt on
     *  the ABCjs rendering: the same styled dialog and title/Close
     *  header, but the sheet is the engraved SVG in a WebView with
     *  ANDROID'S OWN zoom — built-in pinch zoom, wide viewport and
     *  load-with-overview, so it opens fit-to-width. The Fit button
     *  re-renders at the viewport width and steps the native zoom
     *  back out to the overview scale. The hand-built TwoAxisScrollView
     *  machinery is gone. If the engraver produces nothing, the
     *  dialog falls back to the ABC text (same pattern as the card). */
    private void openScoreViewer() {
        if (currentAbc == null || !currentHasScore) {
            toast("Transcribe a song first");
            return;
        }
        final String displayAbc = DisplayAbc.prepare(currentAbc, showVoice2, mode == MODE_FULL);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(14), dp(14), dp(14));

        // header row: song title + close (unchanged from v1.37/38)
        LinearLayout head = row();
        TextView title = label(currentSongName == null || currentSongName.isEmpty()
                ? "Score" : currentSongName, 17, TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        final Dialog[] dlgHolder = new Dialog[1];
        Button closeBtn = button("✕ Close", false);
        closeBtn.setContentDescription("Close the full-screen score");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        closeBtn.setLayoutParams(clp);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (dlgHolder[0] != null) dlgHolder[0].dismiss(); }
        });
        head.addView(closeBtn);
        content.addView(head);
        content.addView(gap(10));

        // zoom controls: Fit to width / − / + driving the WebView's
        // native zoom (pinch works on the sheet itself).
        LinearLayout controls = row();
        final Button fitBtn = button("Fit to width", false);
        fitBtn.setContentDescription("Fit the score to the screen width");
        Button outBtn = button("−", false);
        outBtn.setContentDescription("Zoom out");
        Button inBtn = button("+", false);
        inBtn.setContentDescription("Zoom in");
        LinearLayout.LayoutParams zlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        zlp.setMargins(0, 0, dp(8), 0);
        fitBtn.setLayoutParams(zlp);
        outBtn.setLayoutParams(zlp);
        inBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46)));
        controls.addView(fitBtn);
        controls.addView(outBtn);
        controls.addView(inBtn);
        content.addView(controls);
        content.addView(gap(10));

        // the sheet stack: engraved WebView, ABC-text fallback below it
        final FrameLayout stack = new FrameLayout(this);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(Color.WHITE); sbg.setCornerRadius(dp(12));
        stack.setBackground(sbg);
        stack.setClipToOutline(true);
        stack.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        final WebView web = makeNotationWebView(true);
        web.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stack.addView(web);
        final ScrollView fbScroll = new ScrollView(this);
        fbScroll.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fbScroll.setVisibility(View.GONE);
        final TextView fbText = new TextView(this);
        fbText.setTextColor(Color.rgb(35, 35, 45));
        fbText.setTextSize(11.5f);
        fbText.setTypeface(Typeface.MONOSPACE);
        fbText.setPadding(dp(10), dp(10), dp(10), dp(10));
        fbScroll.addView(fbText);
        stack.addView(fbScroll);
        content.addView(stack);

        final Dialog dlg = styledDialog(content, false);
        dlgHolder[0] = dlg;

        final int[] verifyAttempts = {0};
        final boolean[] pageLoaded = {false};
        final Runnable[] fitRender = new Runnable[1];
        fitRender[0] = new Runnable() {
            @Override public void run() {
                float density = getResources().getDisplayMetrics().density;
                int css = density > 0 ? Math.round(web.getWidth() / density) : web.getWidth();
                // v1.40: minus ABCjs's measured in-SVG margins (see
                // notationWidthCss) so the sheet fits the viewport.
                int w = css > 100 ? Math.max(240, css - ABCJS_SVG_EXTRA) : 720;
                web.evaluateJavascript(
                        "renderAbc(" + JSONObject.quote(displayAbc) + ", " + w + ", false)", null);
                web.post(new Runnable() {
                    @Override public void run() {
                        // Native zoom back out to the overview (fit)
                        // scale, then back to the top of the sheet.
                        while (web.zoomOut()) { /* step out to fit */ }
                        web.scrollTo(0, 0);
                    }
                });
            }
        };
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return true; }
            @Override public void onPageFinished(WebView v, String url) {
                pageLoaded[0] = true;
                web.post(fitRender[0]);
                // Self-verification, same ~3 s poll as the card: if
                // no SVG appears, the dialog shows the ABC text with
                // the reason instead of a blank sheet.
                final Runnable[] poll = new Runnable[1];
                poll[0] = new Runnable() {
                    @Override public void run() {
                        verifyAttempts[0]++;
                        web.evaluateJavascript(
                                "document.querySelectorAll('#notation svg').length",
                                new ValueCallback<String>() {
                                    @Override public void onReceiveValue(String val) {
                                        if (parseJsInt(val) > 0) return;
                                        if (verifyAttempts[0] >= 10) {
                                            fbText.setText("Notation renderer produced no output — showing score text.\n\n" + displayAbc);
                                            web.setVisibility(View.GONE);
                                            fbScroll.setVisibility(View.VISIBLE);
                                            log("Score viewer: notation renderer produced no output — showing score text.");
                                        } else {
                                            ui.postDelayed(poll[0], 300);
                                        }
                                    }
                                });
                    }
                };
                ui.postDelayed(poll[0], 300);
            }
        });
        fitBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (pageLoaded[0]) fitRender[0].run(); }
        });
        outBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { web.zoomOut(); }
        });
        inBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { web.zoomIn(); }
        });
        dlg.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface d) {
                try { web.destroy(); } catch (Exception ignored) {}
            }
        });

        // Full-screen sizing, same as v1.37/38 (98% x 96%, dim 0.6).
        dlg.show();
        if (dlg.getWindow() != null) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = dlg.getWindow().getAttributes();
            lp.width = (int) (dm.widthPixels * 0.98);
            lp.height = (int) (dm.heightPixels * 0.96);
            lp.dimAmount = 0.6f;
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            dlg.getWindow().setAttributes(lp);
        }
        // Load only after the dialog is shown and sized, so the
        // first fit render measures the real viewport width.
        web.loadUrl("file:///android_asset/notation.html");
    }

    // ------------------------------------------------------------ settings
    private TextView settingsChip(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13.5f);
        t.setGravity(Gravity.CENTER);
        // Full button height (46dp) like every other control — the
        // old padding-sized chips measured ~30dp and read as cropped
        // next to real buttons (user screenshot, 29 Nov 2026).
        t.setPadding(dp(14), 0, dp(14), 0);
        t.setMinWidth(dp(52));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        lp.setMargins(0, 0, dp(8), dp(8));
        t.setLayoutParams(lp);
        return t;
    }

    private void styleSettingsChip(TextView t, boolean on, int onColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(on ? onColor : BTN);
        g.setCornerRadius(dp(12));
        t.setBackground(g);
        t.setTextColor(on ? Color.WHITE : TEXT);
        t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private View gap(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(h)));
        return v;
    }

    /** One selectable settings row: optional colored dot, title,
     *  description, and a check mark when selected. The check view is
     *  kept in the row's tag for paintOptionRow(). */
    private LinearLayout optionRow(String title, String desc, int dotColor) {
        LinearLayout rowL = new LinearLayout(this);
        rowL.setOrientation(LinearLayout.HORIZONTAL);
        rowL.setGravity(Gravity.CENTER_VERTICAL);
        rowL.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 0, 0, dp(6));
        rowL.setLayoutParams(rlp);
        if (dotColor != 0) {
            TextView dot = new TextView(this);
            dot.setText("●");
            dot.setTextColor(dotColor);
            dot.setTextSize(13);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.setMargins(0, 0, dp(10), 0);
            dot.setLayoutParams(dlp);
            rowL.addView(dot);
        }
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(TEXT);
        t.setTextSize(14.5f);
        texts.addView(t);
        if (desc != null) {
            TextView d = new TextView(this);
            d.setText(desc);
            d.setTextColor(MUTED);
            d.setTextSize(11.5f);
            texts.addView(d);
        }
        rowL.addView(texts);
        TextView check = new TextView(this);
        check.setText("✓");
        check.setTextColor(ACCENT);
        check.setTextSize(16);
        check.setVisibility(View.INVISIBLE);
        rowL.addView(check);
        rowL.setTag(check);
        return rowL;
    }

    private void paintOptionRow(LinearLayout rowL, boolean selected) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(selected ? BTN : Color.TRANSPARENT);
        g.setCornerRadius(dp(10));
        if (selected) g.setStroke(dp(1), ACCENT);
        rowL.setBackground(g);
        Object tag = rowL.getTag();
        if (tag instanceof TextView) {
            ((TextView) tag).setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private void paintGroup(java.util.List<LinearLayout> rows, String[][] options, String selected) {
        for (int k = 0; k < rows.size(); k++) {
            paintOptionRow(rows.get(k), options[k][1].equals(selected));
        }
    }

    // ------------------------------------------------------------ styled dialogs (v1.34)
    // Every dialog/menu in the app is built here, in the app's own
    // environment — the same construction as the Settings dialog
    // (Dialog + rounded CARD surface + clipToOutline + transparent
    // window + dim). Before v1.34 the nine dialogs below were stock
    // stock system dialogs and rendered as flat gray rectangles with
    // no accent (user screenshot of the Library entry menu).
    // ACCENT / CARD / TEXT / MUTED are the live theme fields assigned
    // by applyTheme() from prefAccent/prefTheme, read at build time —
    // change the accent in Settings and every dialog follows.
    /** Destructive-action colour. The pre-v1.34 palette had no
     *  warning/red treatment anywhere; this is now THE danger colour
     *  for dialog rows and buttons. */
    private static final int DANGER = Color.rgb(255, 95, 95);

    /** Callback for styled-dialog buttons. */
    private interface StyledAction { void run(Dialog dlg); }

    /** Callback for styled-dialog list rows. */
    private interface StyledItemAction { void run(Dialog dlg, int which); }

    private GradientDrawable dialogBg() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(24));
        g.setStroke(dp(1), CARD_LINE);
        return g;
    }

    /** Dialog content column with Settings padding and an optional
     *  title in the app's title style (20sp, TEXT, bold). */
    private LinearLayout dialogContent(String title) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(18), dp(20), dp(18));
        if (title != null) {
            content.addView(label(title, 20, TEXT, true));
            content.addView(gap(12));
        }
        return content;
    }

    /** Wraps dialog content in a Dialog with the Settings shell:
     *  rounded background on the outer view (ScrollView when
     *  scrollable, the content itself otherwise), outline clipping,
     *  transparent window. */
    private Dialog styledDialog(LinearLayout content, boolean scrollable) {
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (scrollable) {
            ScrollView sv = new ScrollView(this);
            sv.setVerticalFadingEdgeEnabled(false);
            sv.setFadingEdgeLength(0);
            sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            sv.setBackground(dialogBg());
            sv.setClipToOutline(true);
            sv.addView(content);
            dlg.setContentView(sv);
        } else {
            content.setBackground(dialogBg());
            content.setClipToOutline(true);
            dlg.setContentView(content);
        }
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        return dlg;
    }

    /** Shows a styled dialog as a floating card: 92% width (the
     *  Settings width), 0.6 dim behind. heightFrac > 0 also fixes the
     *  height to that fraction of the screen (Settings uses 0.80);
     *  heightFrac <= 0 leaves the height wrap-content. */
    private void showStyledDialog(Dialog dlg, float heightFrac) {
        dlg.show();
        if (dlg.getWindow() != null) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = dlg.getWindow().getAttributes();
            lp.width = (int) (dm.widthPixels * 0.92);
            if (heightFrac > 0) lp.height = (int) (dm.heightPixels * heightFrac);
            lp.dimAmount = 0.6f;
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            dlg.getWindow().setAttributes(lp);
        }
    }

    /** One row of a styled-dialog list: same metrics as a Settings
     *  optionRow (12/10 padding, 14.5sp title), transparent at rest,
     *  BTN fill + ACCENT stroke while pressed. */
    private LinearLayout dialogItemRow(String text, boolean danger) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12), dp(13), dp(12), dp(13));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 0, 0, dp(2));
        r.setLayoutParams(rlp);
        TextView t = label(text, 14.5f, danger ? DANGER : TEXT, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(t);
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(BTN);
        pressed.setCornerRadius(dp(10));
        pressed.setStroke(dp(1), ACCENT);
        android.graphics.drawable.StateListDrawable sld = new android.graphics.drawable.StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        r.setBackground(sld);
        r.setClickable(true);
        return r;
    }

    /** The Settings button-row convention for dialogs: button()
     *  helpers at 46dp, equal halves with an 8dp gap (a lone button
     *  takes the full width). The positive button is accent-filled,
     *  or — when positiveDanger — a neutral button with DANGER text.
     *  The negative button just dismisses unless onNegative is given.
     *  When positiveDismisses is true the dialog dismisses after the
     *  positive action runs (the old stock-dialog positive semantics);
     *  the first-run guide passes false and dismisses itself. */
    private LinearLayout dialogButtonRow(final Dialog dlg, String negativeText,
                                         final StyledAction onNegative,
                                         String positiveText, boolean positiveDanger,
                                         final StyledAction onPositive,
                                         final boolean positiveDismisses) {
        LinearLayout btnRow = row();
        if (negativeText != null) {
            Button neg = button(negativeText, false);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, dp(46), 1f);
            nlp.setMargins(0, 0, positiveText != null ? dp(8) : 0, 0);
            neg.setLayoutParams(nlp);
            neg.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (onNegative != null) onNegative.run(dlg);
                    dlg.dismiss();
                }
            });
            btnRow.addView(neg);
        }
        if (positiveText != null) {
            Button pos = button(positiveText, !positiveDanger);
            if (positiveDanger) {
                GradientDrawable g = new GradientDrawable();
                g.setColor(BTN);
                g.setCornerRadius(dp(12));
                pos.setBackground(g);
                pos.setTextColor(DANGER);
            }
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, dp(46), 1f);
            pos.setLayoutParams(plp);
            pos.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (onPositive != null) onPositive.run(dlg);
                    if (positiveDismisses) dlg.dismiss();
                }
            });
            btnRow.addView(pos);
        }
        return btnRow;
    }

    /** Styles an EditText for a styled dialog: BTN surface with
     *  rounded corners and a CARD_LINE stroke, TEXT colour, MUTED
     *  hint, accent selection highlight (and accent cursor on
     *  Android 10+, where the API allows setting it). */
    private void styleDialogInput(EditText input) {
        input.setTextColor(TEXT);
        input.setHintTextColor(MUTED);
        GradientDrawable g = new GradientDrawable();
        g.setColor(BTN);
        g.setCornerRadius(dp(12));
        g.setStroke(dp(1), CARD_LINE);
        input.setBackground(g);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setHighlightColor(Color.argb(90, Color.red(ACCENT), Color.green(ACCENT), Color.blue(ACCENT)));
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                GradientDrawable cursor = new GradientDrawable();
                cursor.setColor(ACCENT);
                cursor.setSize(dp(2), dp(24));
                input.setTextCursorDrawable(cursor);
            } catch (Exception ignored) {}
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(2), 0, dp(10));
        input.setLayoutParams(lp);
    }

    /** Styled confirmation dialog (title + message +
     *  positive/negative, in the app's own style). Cancel just dismisses. */
    private void styledConfirm(String title, String message, String positiveText,
                               boolean positiveDanger, StyledAction onPositive) {
        LinearLayout content = dialogContent(title);
        if (message != null) {
            content.addView(label(message, 13.5f, MUTED, false));
            content.addView(gap(16));
        }
        Dialog dlg = styledDialog(content, false);
        content.addView(dialogButtonRow(dlg, "Cancel", null, positiveText, positiveDanger, onPositive, true));
        showStyledDialog(dlg, 0);
    }

    /** Styled item-list dialog.
     *  Tapping a row runs the action, then dismisses — the old
     *  stock item-tap semantics. dangerFlags may be null. */
    private void styledItems(String title, final String[] items, boolean[] dangerFlags,
                             float heightFrac, final StyledItemAction action) {
        LinearLayout content = dialogContent(title);
        final Dialog dlg = styledDialog(content, true);
        for (int i = 0; i < items.length; i++) {
            final int which = i;
            boolean danger = dangerFlags != null && dangerFlags[i];
            LinearLayout r = dialogItemRow(items[i], danger);
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    action.run(dlg, which);
                    dlg.dismiss();
                }
            });
            content.addView(r);
        }
        // (Rows are added after styledDialog wrapped the content in
        // its ScrollView — same object, so they appear in the dialog.)
        showStyledDialog(dlg, heightFrac);
    }

    /** Styled text-input dialog (input view +
     *  positive/negative, in the app's own style). Save runs the action, then dismisses. */
    private void styledInput(String title, EditText input, String positiveText,
                             float heightFrac, StyledAction onPositive) {
        styleDialogInput(input);
        LinearLayout content = dialogContent(title);
        content.addView(input);
        content.addView(gap(6));
        Dialog dlg = styledDialog(content, heightFrac > 0);
        content.addView(dialogButtonRow(dlg, "Cancel", null, positiveText, false, onPositive, true));
        showStyledDialog(dlg, heightFrac);
    }

    private void openSettings() {
        final String[] tTheme = {prefTheme};
        final String[] tAccent = {prefAccent};
        final String[] tDevice = {prefDevice};
        final String[] tModel = {prefModel};
        final int[] tThreads = {prefThreads};

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(18), dp(20), dp(18));
        // v1.24 (user request): the rounded card background lives on
        // the ScrollView (with outline clipping), not on the content —
        // on the content, the rounded corners scrolled away and the
        // dialog read as a full page instead of a floating card.
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(CARD);
        cbg.setCornerRadius(dp(24));
        cbg.setStroke(dp(1), CARD_LINE);

        TextView title = label("Settings", 20, TEXT, true);
        content.addView(title);
        content.addView(gap(14));

        // THEME
        content.addView(label("THEME", 11, MUTED, true));
        content.addView(gap(6));
        final String[][] themes = {
                {"Dark", "dark", "Default deep dark"},
                {"OLED", "oled", "True black — saves battery"},
                {"Dusk", "dusk", "Blue-gray dark"},
                {"Light", "light", "Bright theme"}};
        final java.util.List<LinearLayout> themeRows = new java.util.ArrayList<LinearLayout>();
        for (int i = 0; i < themes.length; i++) {
            final String val = themes[i][1];
            LinearLayout r = optionRow(themes[i][0], themes[i][2], 0);
            themeRows.add(r);
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tTheme[0] = val;
                    paintGroup(themeRows, themes, tTheme[0]);
                }
            });
            content.addView(r);
        }
        paintGroup(themeRows, themes, tTheme[0]);
        content.addView(gap(10));

        // PALETTE
        content.addView(label("PALETTE", 11, MUTED, true));
        content.addView(gap(6));
        final String[][] pals = {
                {"Orion", "orion", null},
                {"Ocean", "ocean", null},
                {"Forest", "forest", null},
                {"Sunset", "sunset", null},
                {"Rose", "rose", null}};
        final java.util.List<LinearLayout> palRows = new java.util.ArrayList<LinearLayout>();
        for (int i = 0; i < pals.length; i++) {
            final String val = pals[i][1];
            LinearLayout r = optionRow(pals[i][0], null, accentColor(val));
            palRows.add(r);
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tAccent[0] = val;
                    paintGroup(palRows, pals, tAccent[0]);
                }
            });
            content.addView(r);
        }
        paintGroup(palRows, pals, tAccent[0]);
        content.addView(gap(10));

        // DEVICE
        content.addView(label("ENGINE — COMPUTE DEVICE", 11, MUTED, true));
        content.addView(gap(6));
        final String[][] devs = {
                {"CPU — full strength", "cpu", "Proven path. Speed depends on threads below."},
                {"GPU — Vulkan", "gpu", "Adreno GPU via Vulkan. A failed GPU run retries on CPU."},
                {"GPU — OpenCL", "opencl", "Adreno GPU via Qualcomm's OpenCL driver — the path ggml tunes for Adreno."}};
        final java.util.List<LinearLayout> devRows = new java.util.ArrayList<LinearLayout>();
        for (int i = 0; i < devs.length; i++) {
            final String val = devs[i][1];
            LinearLayout r = optionRow(devs[i][0], devs[i][2], 0);
            devRows.add(r);
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tDevice[0] = val;
                    paintGroup(devRows, devs, tDevice[0]);
                }
            });
            content.addView(r);
        }
        paintGroup(devRows, devs, tDevice[0]);
        content.addView(gap(10));

        // MODEL
        content.addView(label("MODEL", 11, MUTED, true));
        content.addView(gap(6));
        final String[][] models = {
                {"Auto", "auto", "Q8 on CPU, F32 on GPU — recommended"},
                {"Q8_0 — 1.01 GB", "q8", "Small and fast on CPU."},
                {"F32 — 2.76 GB", "f32", "Unquantized. The GPU pair; also runs on CPU, slower."}};
        final java.util.List<LinearLayout> modelRows = new java.util.ArrayList<LinearLayout>();
        for (int i = 0; i < models.length; i++) {
            final String val = models[i][1];
            LinearLayout r = optionRow(models[i][0], models[i][2], 0);
            modelRows.add(r);
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tModel[0] = val;
                    paintGroup(modelRows, models, tModel[0]);
                }
            });
            content.addView(r);
        }
        paintGroup(modelRows, models, tModel[0]);
        content.addView(gap(10));

        // THREADS
        content.addView(label("CPU THREADS", 11, MUTED, true));
        content.addView(gap(6));
        LinearLayout thRow = row();
        final int[] thVals = {0, 4, 5, 6, 8};
        final String[] thNames = {"Auto (smart)", "4", "5", "6", "8"};
        final java.util.List<TextView> thChips = new java.util.ArrayList<TextView>();
        for (int i = 0; i < thVals.length; i++) {
            final int val = thVals[i];
            TextView chip = settingsChip(thNames[i]);
            // Weighted width in the row (Auto wider), never wrap-content
            // — see the header Settings button note (ShapeTest proof).
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, dp(46), val == 0 ? 1.7f : 1f);
            clp.setMargins(0, 0, i == thVals.length - 1 ? 0 : dp(8), dp(8));
            chip.setLayoutParams(clp);
            thChips.add(chip);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tThreads[0] = val;
                    for (int k = 0; k < thChips.size(); k++)
                        styleSettingsChip(thChips.get(k), thVals[k] == tThreads[0], ACCENT);
                }
            });
            thRow.addView(chip);
        }
        for (int k = 0; k < thChips.size(); k++)
            styleSettingsChip(thChips.get(k), thVals[k] == tThreads[0], ACCENT);
        content.addView(thRow);
        content.addView(label("Auto (smart) uses only the fast performance cores — using all cores is slower on most phones, because the slow efficiency cores hold the fast ones back and add heat.", 11, MUTED, false));
        content.addView(gap(16));

        // ADVANCED (v1.30): F32/GPU + backup + crash share live here,
        // NOT on the main screen.
        content.addView(label("ADVANCED — GPU (F32) · BACKUP", 11, MUTED, true));
        content.addView(gap(6));
        content.addView(label("Warning: GPU does not work on many phones. A failed GPU run retries on CPU. CPU + Q8 is the proven path.", 11.5f, MUTED, false));
        content.addView(gap(6));
        f32Status = label("GPU model (F32): Checking…", 13, TEXT, false);
        content.addView(f32Status);
        LinearLayout advRow = row();
        downloadF32Btn = chipButton("Download F32 for GPU (~2.76 GB)");
        downloadF32Btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDownloadF32(); }
        });
        deleteF32Btn = chipButton("Delete F32");
        deleteF32Btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmDeleteModels(true); }
        });
        LinearLayout.LayoutParams af1 = new LinearLayout.LayoutParams(0, dp(46), 2f);
        af1.setMargins(0, dp(4), dp(8), dp(4));
        downloadF32Btn.setLayoutParams(af1);
        LinearLayout.LayoutParams af2 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        af2.setMargins(0, dp(4), 0, dp(4));
        deleteF32Btn.setLayoutParams(af2);
        advRow.addView(downloadF32Btn); advRow.addView(deleteF32Btn);
        content.addView(advRow);
        f32Desc = label("The GPU needs the unquantized F32 pair. CPU keeps using the smaller Q8 pair.", 11, MUTED, false);
        content.addView(f32Desc);
        LinearLayout bakRow = row();
        Button bakExportBtn = chipButton("Export settings backup");
        bakExportBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportSettingsBackup(); }
        });
        Button bakImportBtn = chipButton("Import backup…");
        bakImportBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                startActivityForResult(intent, 43);
            }
        });
        LinearLayout.LayoutParams ab1 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        ab1.setMargins(0, dp(4), dp(8), dp(4));
        bakExportBtn.setLayoutParams(ab1);
        LinearLayout.LayoutParams ab2 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        ab2.setMargins(0, dp(4), 0, dp(4));
        bakImportBtn.setLayoutParams(ab2);
        bakRow.addView(bakExportBtn); bakRow.addView(bakImportBtn);
        content.addView(bakRow);
        Button shareCrashBtn2 = chipButton("Share crash log");
        shareCrashBtn2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { shareCrashLog(); }
        });
        content.addView(shareCrashBtn2);
        content.addView(label("Backup = settings + library index only. Model files are re-downloaded, not backed up.", 11, MUTED, false));
        content.addView(gap(14));
        try { refreshModelStatus(); } catch (Exception ignored) {}

        // Buttons — same helper, same height, equal halves. (Was:
        // chipButton Cancel at 40dp beside button() Save at 46dp —
        // the shorter one read as "cropped" in the user's screenshot.)
        LinearLayout btnRow = row();
        Button cancelBtn = button("Cancel", false);
        Button saveBtn = button("Save", true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        clp.setMargins(0, 0, dp(8), 0);
        cancelBtn.setLayoutParams(clp);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        saveBtn.setLayoutParams(slp);
        btnRow.addView(cancelBtn);
        btnRow.addView(saveBtn);
        content.addView(btnRow);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalFadingEdgeEnabled(false);
        sv.setFadingEdgeLength(0);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setBackground(cbg);
        sv.setClipToOutline(true);
        sv.addView(content);

        final Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setContentView(sv);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefTheme = tTheme[0];
                prefAccent = tAccent[0];
                prefDevice = tDevice[0];
                prefModel = tModel[0];
                prefThreads = tThreads[0];
                savePrefs();
                dlg.dismiss();
                recreate();
            }
        });
        dlg.show();
        if (dlg.getWindow() != null) {
            // Floating card: clear margins on every side + a stronger
            // dim behind it (v1.24; was 94% x 88%, nearly full page).
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = dlg.getWindow().getAttributes();
            lp.width = (int) (dm.widthPixels * 0.92);
            lp.height = (int) (dm.heightPixels * 0.80);
            lp.dimAmount = 0.6f;
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            dlg.getWindow().setAttributes(lp);
        }
    }

    // ------------------------------------------------------------ edit / songbook
    private void editAbc() {
        if (currentAbc == null) { toast("Transcribe a song first"); return; }
        final EditText input = new EditText(this);
        input.setText(currentAbc);
        input.setTypeface(Typeface.MONOSPACE);
        input.setTextSize(11.5f);
        input.setGravity(Gravity.TOP | Gravity.LEFT);
        input.setMinLines(12);
        styledInput("Edit score.abc", input, "Save", 0.85f, new StyledAction() {
            @Override public void run(Dialog d) {
                try {
                    writeText(new File(currentOutDir, "score.abc"), input.getText().toString());
                    stopScorePlayer();
                    loadResults(currentOutDir);
                    toast("Score updated");
                } catch (Exception e) {
                    log("Save failed: " + e.getMessage());
                }
            }
        });
    }

    private void openSongbook() {
        final JSONArray arr = readHistory();
        if (arr.length() == 0) { toast("Songbook is empty — transcribe something first"); return; }
        String[] names = new String[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject e = arr.optJSONObject(i);
            names[i] = e == null ? "?" : e.optString("song") + "  ·  " + e.optString("date");
        }
        styledItems("Songbook", names, null, 0.8f, new StyledItemAction() {
            @Override public void run(Dialog d, int which) {
                JSONObject e = arr.optJSONObject(which);
                if (e == null) return;
                File out = new File(e.optString("out"));
                File audio = new File(e.optString("audio"));
                if (audio.exists()) setSong(audio, e.optString("song"));
                if (out.exists()) {
                    stopScorePlayer();
                    loadResults(out);
                    log("Loaded from Songbook: " + e.optString("song"));
                } else {
                    log("That Songbook entry's files are gone.");
                }
            }
        });
    }

    // ------------------------------------------------------------ exports
    private void exportResults() {
        if (currentOutDir == null) return;
        if (Build.VERSION.SDK_INT < 29) {
            toast("Export needs Android 10+ — use Copy ABC instead");
            return;
        }
        int done = 0;
        File abc = new File(currentOutDir, "score.abc");
        File mid = new File(currentOutDir, "transcription.mid");
        if (abc.exists() && exportOne(abc, "text/vnd.abc")) done++;
        if (mid.exists() && exportOne(mid, "audio/midi", currentOutDir.getName())) done++;
        toast(done > 0 ? "Exported to Downloads/SheetSage2" : "Export failed");
        log("Exported " + done + " file(s) to Downloads/SheetSage2");
    }

    private void exportMidi() {
        if (currentOutDir == null || Build.VERSION.SDK_INT < 29) { toast("Nothing to export yet"); return; }
        File mid = new File(currentOutDir, "transcription.mid");
        if (mid.exists() && exportOne(mid, "audio/midi", currentOutDir.getName())) {
            toast("MIDI saved to Downloads/SheetSage2");
            log("MIDI exported: " + exportDisplayName("transcription.mid", currentOutDir.getName()));
        } else {
            toast("MIDI export failed");
        }
    }

    // ------------------------------------------------------------ PDF (v1.39)
    private void exportPdf() { exportPdf(null); }

    /** v1.39 primary PDF path: the SAME ABCjs engraving as the
     *  screen, captured to A4 — render the display ABC in an
     *  offscreen WebView at print width, verify an SVG actually
     *  appeared (the same ~3 s poll), then slice the full-height
     *  capture into A4 pages at whitespace breaks (captureWebToPdf).
     *  The page carries the v1.38 header (song, BPM/key/meter,
     *  version) as content so it prints on page 1. If the engraver
     *  or the capture produces nothing on this device, the PDF
     *  falls back to the v1.38 hand-drawn ScoreView path — and says
     *  so in the log, never silently. */
    private void exportPdf(final Runnable onDone) {
        if (currentAbc == null) { toast("Transcribe a song first"); return; }
        final String displayAbc = DisplayAbc.prepare(currentAbc, showVoice2, mode == MODE_FULL);
        final File pdfFile = new File(currentOutDir, "score.pdf");
        toast("Preparing PDF…");
        final WebView pdfWeb = makeNotationWebView(false);
        pdfWeb.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        pdfWeb.setClickable(false);
        pdfWeb.setFocusable(false);
        pdfWeb.setAlpha(0f);
        // The print path needs a laid-out page: park the WebView in
        // the activity's content root, invisible and shifted away,
        // for the duration of the export only.
        final ViewGroup rootView = (ViewGroup) findViewById(android.R.id.content);
        rootView.addView(pdfWeb, new ViewGroup.LayoutParams(dp(320), dp(240)));
        pdfWeb.setTranslationX(-dp(4000));
        pdfWeb.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return true; }
            @Override public void onPageFinished(WebView v, String url) {
                renderPdfInPage(pdfWeb, displayAbc, pdfFile, onDone, rootView);
            }
        });
        pdfWeb.loadUrl("file:///android_asset/notation.html");
    }

    private void renderPdfInPage(final WebView pdfWeb, final String displayAbc,
                                 final File pdfFile, final Runnable onDone,
                                 final ViewGroup rootView) {
        // Header as page content (prints on page 1): the v1.38
        // header line, version now v1.40.
        Abc abc = Abc.parse(currentAbc);
        String title = currentSongName == null || currentSongName.isEmpty()
                ? "SheetSage2 transcription" : currentSongName;
        String head = "<div style=\"font-family:sans-serif;padding:2px 2px 10px 2px\">"
                + "<div style=\"font-size:22px;font-weight:bold;color:#18181e\">"
                + htmlEscape(title) + "</div>"
                + "<div style=\"font-size:13px;color:#5a5a69\">BPM " + abc.bpmText()
                + "  ·  Key " + abc.keyText() + "  ·  Meter " + abc.meterText()
                + "  ·  SheetSage2 Android v1.40</div></div>";
        pdfWeb.evaluateJavascript(
                "document.getElementById('paper').insertAdjacentHTML('afterbegin', "
                        + JSONObject.quote(head) + ");", null);
        // A4 printable width is 595-72 = 523 pt = ~697 CSS px at
        // print density. v1.40: staffwidth 666 + ABCjs's measured
        // 30 in-SVG margins = the 696 CSS px page width below, so
        // the engraved sheet exactly fills the PDF page (v1.39's
        // 680 staff overflowed the same page by 14).
        pdfWeb.evaluateJavascript(
                "renderAbc(" + JSONObject.quote(displayAbc) + ", 666, false)", null);
        final int[] attempts = {0};
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            @Override public void run() {
                attempts[0]++;
                pdfWeb.evaluateJavascript(
                        "document.querySelectorAll('#notation svg').length",
                        new ValueCallback<String>() {
                            @Override public void onReceiveValue(String v) {
                                if (parseJsInt(v) > 0) {
                                    // one beat for layout to settle, then capture
                                    ui.postDelayed(new Runnable() {
                                        @Override public void run() {
                                            captureWebToPdf(pdfWeb, pdfFile, onDone);
                                        }
                                    }, 350);
                                } else if (attempts[0] >= 10) {
                                    cleanupPdfWeb(pdfWeb);
                                    log("PDF: ABCjs produced no output — used the built-in score drawing for this PDF.");
                                    exportPdfHandDrawn(onDone);
                                } else {
                                    ui.postDelayed(poll[0], 300);
                                }
                            }
                        });
            }
        };
        ui.postDelayed(poll[0], 300);
    }

    /** Capture path (replaces the print-adapter plan — see the
     *  build report: PrintDocumentAdapter's result callbacks have
     *  package-private constructors in the SDK stub, so app code
     *  cannot drive the adapter directly in this build setup).
     *  The engraved page is laid out at its full height, a low-res
     *  thumbnail is scanned for whitespace rows so pages break
     *  BETWEEN systems, and each page band is drawn from the
     *  WebView into an A4 PdfDocument at ~150 dpi. */
    private void captureWebToPdf(final WebView pdfWeb, final File pdfFile, final Runnable onDone) {
        pdfWeb.evaluateJavascript("contentHeight()", new ValueCallback<String>() {
            @Override public void onReceiveValue(String v) {
                try {
                    int hCss = parseJsInt(v);
                    if (hCss <= 0) throw new Exception("zero content height");
                    buildPdfFromWeb(pdfWeb, pdfFile, hCss);
                    cleanupPdfWeb(pdfWeb);
                    finishPdfExport(pdfFile, onDone);
                } catch (Exception e) {
                    cleanupPdfWeb(pdfWeb);
                    log("PDF: engraved capture failed (" + e.getMessage() + ") — used the built-in score drawing for this PDF.");
                    exportPdfHandDrawn(onDone);
                }
            }
        });
    }

    private void buildPdfFromWeb(WebView pdfWeb, File pdfFile, int hCss) throws Exception {
        try { WebView.enableSlowWholeDocumentDraw(); } catch (Exception ignored) {}
        final int cssW = 696;                    // 666 staff + 30 ABCjs in-SVG margins (v1.40)
        final float density = getResources().getDisplayMetrics().density;
        final int devW = Math.round(cssW * density);
        final int devH = Math.round(hCss * density);
        pdfWeb.measure(View.MeasureSpec.makeMeasureSpec(devW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(devH, View.MeasureSpec.EXACTLY));
        pdfWeb.layout(0, 0, devW, devH);
        // Low-res full-height thumbnail for whitespace break detection.
        final int tScale = 4;
        android.graphics.Bitmap thumb = android.graphics.Bitmap.createBitmap(
                cssW / tScale, hCss / tScale, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas tc = new android.graphics.Canvas(thumb);
        tc.drawColor(Color.WHITE);
        tc.scale(1f / (tScale * density), 1f / (tScale * density));
        pdfWeb.draw(tc);
        // A4 content box: 595-72 = 523 pt wide, 770 pt tall; the page
        // is cssW CSS px wide, so a page holds 770 * cssW / 523 CSS px.
        final int pageCssH = Math.round(770f * cssW / 523f);
        java.util.List<Integer> breaks = new java.util.ArrayList<Integer>();
        breaks.add(0);
        int startAt = 0;
        while (hCss - startAt > pageCssH) {
            int target = startAt + pageCssH;
            int brk = findBreakRow(thumb, target / tScale,
                    Math.max(startAt / tScale + 40, target / tScale - 160), tScale);
            if (brk <= startAt) brk = target;    // no whitespace found: hard slice
            breaks.add(brk);
            startAt = brk;
        }
        breaks.add(hCss);
        int pages = breaks.size() - 1;
        PdfDocument doc = new PdfDocument();
        final int bandW = 1089;                  // ~150 dpi at 523 pt
        for (int i = 0; i < pages; i++) {
            int topCss = breaks.get(i), botCss = breaks.get(i + 1);
            int sliceCss = botCss - topCss;
            int bandH = Math.max(1, Math.round(sliceCss * bandW / (float) cssW));
            android.graphics.Bitmap band = android.graphics.Bitmap.createBitmap(
                    bandW, bandH, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas bc = new android.graphics.Canvas(band);
            bc.drawColor(Color.WHITE);
            bc.scale(bandW / (float) devW, bandW / (float) devW);
            bc.translate(0, -topCss * density);
            pdfWeb.draw(bc);
            PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(595, 842, i + 1).create();
            PdfDocument.Page page = doc.startPage(info);
            android.graphics.Canvas pc = page.getCanvas();
            pc.drawColor(Color.WHITE);
            float dstH = sliceCss * 523f / cssW;
            pc.drawBitmap(band, null, new android.graphics.RectF(36, 36, 36 + 523, 36 + dstH), null);
            android.graphics.Paint pp = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            pp.setColor(Color.rgb(120, 120, 135)); pp.setTextSize(9);
            pp.setTextAlign(android.graphics.Paint.Align.RIGHT);
            pc.drawText("Page " + (i + 1) + " of " + pages, 595 - 36, 842 - 18, pp);
            doc.finishPage(page);
            band.recycle();
        }
        thumb.recycle();
        FileOutputStream fos = new FileOutputStream(pdfFile);
        doc.writeTo(fos);
        fos.close();
        doc.close();
        log("PDF: engraved (ABCjs), " + pages + " page(s)");
    }

    /** The middle CSS-y of a run of >=4 blank rows at or above the
     *  target row in the thumbnail, or -1 when there is none. */
    private int findBreakRow(android.graphics.Bitmap thumb, int targetRow, int minRow, int tScale) {
        int h = thumb.getHeight(), w = thumb.getWidth();
        targetRow = Math.min(targetRow, h - 1);
        minRow = Math.max(0, minRow);
        int runStart = -1;
        for (int r = targetRow; r >= minRow; r--) {
            if (isBlankRow(thumb, r, w)) {
                if (runStart < 0) runStart = r;
                if (runStart - r >= 3) return ((runStart + r) / 2) * tScale;
            } else {
                runStart = -1;
            }
        }
        return -1;
    }

    private boolean isBlankRow(android.graphics.Bitmap bmp, int row, int w) {
        for (int x = 0; x < w; x += 2) {
            int px = bmp.getPixel(x, row);
            if (Color.red(px) < 248 || Color.green(px) < 248 || Color.blue(px) < 248) return false;
        }
        return true;
    }

    private void cleanupPdfWeb(WebView wv) {
        try {
            if (wv.getParent() != null) ((ViewGroup) wv.getParent()).removeView(wv);
        } catch (Exception ignored) {}
        try { wv.destroy(); } catch (Exception ignored) {}
    }

    /** Shared tail of both PDF paths (v1.38 behaviour): copy to
     *  Downloads, toast, then run the caller's follow-up (Share). */
    private void finishPdfExport(File pdf, Runnable onDone) {
        if (Build.VERSION.SDK_INT >= 29 && exportOne(pdf, "application/pdf")) {
            toast("PDF saved to Downloads/SheetSage2");
            log("PDF exported: " + exportDisplayName("score.pdf", currentOutDir.getName()));
        } else {
            toast("PDF made (in app storage) — export needs Android 10+");
        }
        if (onDone != null) onDone.run();
    }

    /** The v1.38 hand-drawn ScoreView PDF, kept ONLY as the
     *  last-resort path when the ABCjs engraving or the print
     *  engine produces nothing on device (the caller logs that this
     *  path was used). Header version updated to v1.40; staff
     *  labels shortened to VOC / INS, same as the ABCjs view. */
    private void exportPdfHandDrawn(final Runnable onDone) {
        if (currentAbc == null) { toast("Transcribe a song first"); return; }
        try {
            ScoreView.Data data = ScoreView.parse(currentAbc);
            if (data.notes.isEmpty()) { toast("No notes to print"); if (onDone != null) onDone.run(); return; }
            Abc abc = Abc.parse(currentAbc);
            int pageW = 595, pageH = 842, margin = 36;
            float drawW = pageW - 2 * margin;
            int mps = ScoreView.MEASURES_PER_SYSTEM_PDF;
            float singleH = ScoreView.systemHeight(drawW);
            boolean withV2 = showVoice2 && data.voice2Data != null
                    && !data.voice2Data.notes.isEmpty();
            float unitH = withV2 ? ScoreView.pairHeight(drawW) : singleH;
            float stride = unitH + (withV2 ? ScoreView.interPairGap(drawW) : 0);
            float headerH = 44;
            int systems = ScoreView.systemCount(data, mps);
            int totalSystems = systems;
            int perPageFirst = Math.max(1, (int) ((pageH - 2 * margin - headerH) / stride));
            int perPageRest = Math.max(1, (int) ((pageH - 2 * margin) / stride));
            int totalPages = 1;
            {
                int left = totalSystems - perPageFirst;
                if (left > 0) totalPages += (left + perPageRest - 1) / perPageRest;
            }
            PdfDocument doc = new PdfDocument();
            int sys = 0, pageNo = 1;
            while (sys < totalSystems) {
                PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create();
                PdfDocument.Page page = doc.startPage(info);
                android.graphics.Canvas canvas = page.getCanvas();
                canvas.drawColor(Color.WHITE);
                float y = margin;
                if (pageNo == 1) {
                    android.graphics.Paint tp = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                    tp.setColor(Color.rgb(24, 24, 30)); tp.setTextSize(16); tp.setTypeface(Typeface.DEFAULT_BOLD);
                    canvas.drawText(currentSongName == null || currentSongName.isEmpty() ? "SheetSage2 transcription" : currentSongName, margin, y + 14, tp);
                    android.graphics.Paint hp = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                    hp.setColor(Color.rgb(90, 90, 105)); hp.setTextSize(10.5f);
                    canvas.drawText("BPM " + abc.bpmText() + "  ·  Key " + abc.keyText() + "  ·  Meter " + abc.meterText()
                            + "  ·  SheetSage2 Android v1.40", margin, y + 30, hp);
                    y += headerH;
                }
                int perPage = pageNo == 1 ? perPageFirst : perPageRest;
                for (int k = 0; k < perPage && sys < totalSystems; k++, sys++) {
                    ScoreView.drawSystem(canvas, data, sys, margin, y, drawW, -1,
                            mode == MODE_FULL, "VOC", mps, sys == 0,
                            ScoreView.HEADROOM_CHORDS_U);
                    if (withV2) {
                        ScoreView.drawSystem(canvas, data.voice2Data, sys, margin,
                                y + singleH, drawW, -1,
                                false, "INS", mps, false,
                                ScoreView.HEADROOM_PLAIN_U);
                    }
                    y += stride;
                }
                android.graphics.Paint pp = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                pp.setColor(Color.rgb(120, 120, 135)); pp.setTextSize(9);
                pp.setTextAlign(android.graphics.Paint.Align.RIGHT);
                canvas.drawText("Page " + pageNo + " of " + totalPages, pageW - margin, pageH - 18, pp);
                doc.finishPage(page);
                pageNo++;
            }
            File pdf = new File(currentOutDir, "score.pdf");
            FileOutputStream fos = new FileOutputStream(pdf);
            doc.writeTo(fos);
            fos.close();
            doc.close();
            log("PDF (built-in drawing): " + (pageNo - 1) + " page(s)");
            finishPdfExport(pdf, onDone);
        } catch (Exception e) {
            log("PDF failed: " + e.getMessage());
            toast("PDF failed — see log");
            if (onDone != null) onDone.run();
        }
    }

    private boolean exportOne(File src, String mime) {
        return exportOne(src, mime, currentOutDir == null ? null : currentOutDir.getName());
    }

    /** The name a result file gets in Downloads: the song's name, so
     *  files are findable outside their folder too (v1.25, user
     *  request). score.abc → <Song>.abc, transcription.mid →
     *  <Song>.mid, score.pdf → <Song>.pdf; the extras keep their
     *  kind after the song name (<Song>_melody_vocal.mid, …).
     *  Internal app files keep their original names — only the
     *  Downloads copies are renamed. */
    private static String exportDisplayName(String srcName, String sub) {

        if (sub == null || sub.isEmpty()) return srcName;
        String base = sub.replaceAll("[_\\s]+$", "");
        if (base.isEmpty()) return srcName;
        if (srcName.equals("score.abc")) return base + ".abc";
        if (srcName.equals("transcription.mid")) return base + ".mid";
        if (srcName.equals("score.pdf")) return base + ".pdf";
        if (srcName.equals("score.musicxml")) return base + ".musicxml";
        int dot = srcName.lastIndexOf('.');
        String stem = dot > 0 ? srcName.substring(0, dot) : srcName;
        String ext = dot > 0 ? srcName.substring(dot) : "";
        return base + "_" + stem + ext;
    }

    /** Copy one file into Download/SheetSage2/<sub>/ via MediaStore.
     *  Any earlier copy of the same name in that folder is replaced,
     *  so re-exports never pile up "(1)" duplicates. */
    private boolean exportOne(File src, String mime, String sub) {
        try {
            String rel = "Download/SheetSage2" + (sub == null || sub.isEmpty() ? "" : "/" + sub);
            String disp = exportDisplayName(src.getName(), sub);
            try {
                getContentResolver().delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                                + MediaStore.Downloads.DISPLAY_NAME + "=?",
                        new String[]{ rel + "/", disp });
                // Also clear the pre-v1.25 generic name (score.abc…)
                // so the folder doesn't keep a stale duplicate.
                if (!disp.equals(src.getName())) {
                    getContentResolver().delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                                    + MediaStore.Downloads.DISPLAY_NAME + "=?",
                            new String[]{ rel + "/", src.getName() });
                }
            } catch (Exception ignored) {}
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, disp);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, rel);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return false;
            OutputStream out = getContentResolver().openOutputStream(uri);
            FileInputStream in = new FileInputStream(src);
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            in.close(); out.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String mimeFor(File f) {
        String n = f.getName().toLowerCase(java.util.Locale.US);
        if (n.endsWith(".musicxml")) return "application/vnd.recordare.musicxml+xml";
        if (n.endsWith(".abc")) return "text/vnd.abc";
        if (n.endsWith(".mid") || n.endsWith(".midi")) return "audio/midi";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".lab") || n.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    /** Copy every result file of one song into
     *  Download/SheetSage2/<song>/ so the user can reach them from
     *  any file manager (the app sandbox is invisible to other
     *  apps). Returns how many files were copied. */
    private int exportSongOutputs(File outDir) {
        if (outDir == null || Build.VERSION.SDK_INT < 29) return 0;
        String[] names = { "score.abc", "transcription.mid", "score.pdf", "score.musicxml",
                "melody_vocal.mid", "melody_instrumental.mid", "chords.mid",
                "events.json", "beat.lab", "downbeat.lab" };
        int done = 0;
        for (String name : names) {
            File f = new File(outDir, name);
            if (f.exists() && f.length() > 0 && exportOne(f, mimeFor(f), outDir.getName())) done++;
        }
        return done;
    }

    // ------------------------------------------------------------ transcribe (via EngineService)
    private String enginePath() {
        return getApplicationInfo().nativeLibraryDir + "/libyue_transcribe.so";
    }



    private File runAudioFile = null;

    private void startTranscription() {
        if (transcribing) return;
        if (currentSong == null) { toast("Open a song first"); return; }
        if (!modelReady() && !f32Ready()) {
            log("ERROR: no model pair ready — tap Download model first.");
            toast("Download the model first");
            return;
        }
        // Format preparation only (v1.31): decode non-MP3/WAV formats
        // to WAV off the UI thread. The FULL song is always transcribed
        // \u2014 the whole file, no partial transcription.
        final File src = currentSong;
        statusLabel.setText("Preparing audio\u2026");
        new Thread(new Runnable() {
            @Override public void run() {
                String[] err = {null};
                File prepared = src;
                try {
                    boolean needsDecode = !WavUtil.isWav(src) && !AudioTools.isMp3(src);
                    if (needsDecode) {
                        File workDir = new File(getCacheDir(), "prep");
                        workDir.mkdirs();
                        File wav = new File(workDir, "full.wav");
                        if (!AudioTools.decodeToWav(src, wav, err)) {
                            final String msg = err[0];
                            ui.post(new Runnable() { @Override public void run() {
                                statusLabel.setText("Audio not supported");
                                log("ERROR: " + msg); toast(msg); expandLog();
                            }});
                            return;
                        }
                        prepared = wav;
                    }
                } catch (final Exception e) {
                    ui.post(new Runnable() { @Override public void run() {
                        statusLabel.setText("Audio preparation failed");
                        log("ERROR: preparing audio failed: " + e.getMessage());
                        toast("Could not prepare that audio \u2014 see log");
                    }});
                    return;
                }
                final File fp = prepared;
                ui.post(new Runnable() { @Override public void run() {
                    runAudioFile = fp;
                    startTranscriptionPrepared();
                }});
            }
        }).start();
    }

    private void startTranscriptionPrepared() {
        if (transcribing) return;
        if (currentSong == null) { toast("Open a song first"); return; }
        if (!modelReady() && !f32Ready()) {
            log("ERROR: no model pair ready — tap Download model first.");
            toast("Download the model first");
            return;
        }
        // Device × model (Settings): Auto pairs Q8→CPU and F32→GPU;
        // a manual model choice is honored, with a fallback to whichever
        // pair is actually downloaded.
        final boolean wantGpu = !"cpu".equals(prefDevice);
        final boolean wantOpenCl = "opencl".equals(prefDevice);
        File picked = null;
        String pairName = "";
        if ("q8".equals(prefModel)) {
            if (modelReady()) { picked = headFile(); pairName = "Q8"; }
        } else if ("f32".equals(prefModel)) {
            if (f32Ready()) { picked = headF32File(); pairName = "F32"; }
        } else { // auto
            if (wantGpu && f32Ready()) { picked = headF32File(); pairName = "F32"; }
            else if (modelReady()) { picked = headFile(); pairName = "Q8"; }
            else if (f32Ready()) { picked = headF32File(); pairName = "F32"; }
        }
        if (picked == null) {
            if (modelReady()) { picked = headFile(); pairName = "Q8"; }
            else { picked = headF32File(); pairName = "F32"; }
            log("The selected model is not downloaded — using the " + pairName + " pair instead.");
        }
        final File runModel = picked;
        final String runDevice = wantOpenCl ? "GPUOpenCL" : (wantGpu ? "Vulkan0" : "CPU");
        if (wantGpu && !wantOpenCl && "Q8".equals(pairName)) {
            log("Note: Q8 + Vulkan can fail on some GPU drivers — if it fails, the CPU retry rescues the song.");
        }
        if (wantGpu && "F32".equals(pairName) && !modelReady()) {
            log("Warning: the Q8 pair is not downloaded, so if this GPU run fails there is no fast CPU "
                    + "fallback — the run will stop instead of crawling on F32 + CPU (~2× slower). "
                    + "Re-download Q8 (1.01 GB) from the MODEL card to restore the safety net.");
        }
        String stem = currentSong.getName().replaceAll("\\.[^.]+$", "");
        final File outDir = new File(outputsDir, sanitize(stem));
        outDir.mkdirs();
        currentOutDir = outDir;
        pendingDisplay = currentSongName;
        pendingAudio = currentSong;
        lastEngineLogPos = 0;
        try { writeText(currentRunFile, outDir.getAbsolutePath()); } catch (Exception ignored) {}

        Intent svc = new Intent(this, EngineService.class);
        svc.putExtra(EngineService.EXTRA_AUDIO, (runAudioFile != null ? runAudioFile : currentSong).getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_OUTDIR, outDir.getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_MODEL, runModel.getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_MODEL_CPU, headFile().getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_ENGINE, enginePath());
        svc.putExtra(EngineService.EXTRA_LIBDIR, getApplicationInfo().nativeLibraryDir);
        svc.putExtra(EngineService.EXTRA_MELODY_ONLY, mode == MODE_MELODY);
        svc.putExtra(EngineService.EXTRA_SONG_NAME, currentSongName);
        svc.putExtra(EngineService.EXTRA_DEVICE, runDevice);
        // v1.35 Smart Auto: prefThreads==0 (Auto) no longer means
        // "all cores" — compute the performance-core count instead.
        // Manual 4/5/6/8 choices pass through unchanged. If the
        // capacity map can't be read, SmartThreads returns 0 and the
        // engine falls back to all cores, as before.
        final int runThreads = prefThreads > 0 ? prefThreads : SmartThreads.compute();
        svc.putExtra(EngineService.EXTRA_THREADS, runThreads);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc); else startService(svc);
        } catch (Exception e) {
            expandLog();
            log("Could not start the engine service: " + e);
            toast("Engine service would not start — see log");
            return;
        }

        transcribing = true;
        runStarted = System.currentTimeMillis();
        runStage = 0; decN = 0; decTotal = 0;
        transcribeBtn.setEnabled(false);
        if (stopTranscribeBtn != null) stopTranscribeBtn.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        log("Transcribing → " + currentSongName);
        log("Engine: " + ("Vulkan0".equals(runDevice) ? "GPU (Vulkan)" : "CPU")
                + " · model " + runModel.getName()
                + " · threads " + (runThreads > 0 ? "" + runThreads : "all")
                + (prefThreads == 0 ? (runThreads > 0 ? " (smart auto)" : " (auto — capacity map unavailable)") : "")
                + " · protected service — safe to leave this screen. Fan on for long songs.");
        ui.post(poller);
    }

    /** Tail-read only — never load a whole engine log into memory.
     *  (v1.1.1 read the full file on the UI thread; a big log from a
     *  long run froze the reopened app on a gray screen.) */
    private String engineLogTail(File outDir, int maxChars) {
        try {
            File f = EngineService.logFile(outDir);
            if (!f.exists() || f.length() == 0) return null;
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            long len = raf.length();
            int take = (int) Math.min(len, maxChars * 2L);
            raf.seek(len - take);
            byte[] d = new byte[take];
            raf.readFully(d);
            raf.close();
            String s = new String(d, "UTF-8");
            return s.length() > maxChars ? s.substring(s.length() - maxChars) : s;
        } catch (Exception e) {
            return null;
        }
    }

    /** Reattach to a run that is still going after the UI was recreated. */
    private void reattachRun() {
        try {
            if (!currentRunFile.exists()) return;
            File outDir = new File(readText(currentRunFile).trim());
            String st = readStatus(outDir);
            if (st != null && st.startsWith("RUNNING")) {
                File sf = EngineService.statusFile(outDir);
                if (System.currentTimeMillis() - sf.lastModified() > 60000) {
                    // Stale heartbeat: the process died mid-run.
                    statusLabel.setText("Last transcription was interrupted — the app died during it.");
                    log("The last transcription was interrupted (app/service died). Engine's last words:");
                    String tail = engineLogTail(outDir, 2500);
                    if (tail != null) log(tail);
                    return;
                }
                currentOutDir = outDir;
                transcribing = true;
                runStage = 0; decN = 0; decTotal = 0;
                transcribeBtn.setEnabled(false);
                if (stopTranscribeBtn != null) stopTranscribeBtn.setVisibility(View.VISIBLE);
                progress.setVisibility(View.VISIBLE);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                String[] parts = st.split(" ");
                if (parts.length > 1) {
                    try { runStarted = Long.parseLong(parts[1]); } catch (Exception ignored) {}
                }
                if (runStarted == 0) runStarted = System.currentTimeMillis();
                log("Reattached to the running transcription — it kept going while the screen was away.");
                ui.post(poller);
            }
        } catch (Exception ignored) {}
    }

    private String readStatus(File outDir) {
        try {
            File f = EngineService.statusFile(outDir);
            if (f.exists()) return readText(f).trim();
        } catch (Exception ignored) {}
        return null;
    }

    private void pollRun() {
        if (currentOutDir == null) return;
        drainEngineLog();
        String st = readStatus(currentOutDir);
        if (st == null) return;
        if (st.startsWith("CANCELLED")) {
            transcribing = false;
            transcribeBtn.setEnabled(true);
            if (stopTranscribeBtn != null) stopTranscribeBtn.setVisibility(View.GONE);
            progress.setVisibility(View.GONE);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            statusLabel.setText("Transcription cancelled — partial output kept and marked INCOMPLETE.");
            log("Transcription cancelled by you. The song folder is marked INCOMPLETE.");
            return;
        }
        if (st.startsWith("RUNNING")) {
            File sf = EngineService.statusFile(currentOutDir);
            if (System.currentTimeMillis() - sf.lastModified() > 90000) {
                transcribing = false;
                transcribeBtn.setEnabled(true);
                if (stopTranscribeBtn != null) stopTranscribeBtn.setVisibility(View.GONE);
                progress.setVisibility(View.GONE);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                statusLabel.setText("Transcription interrupted — the engine service died.");
                log("INTERRUPTED: the engine service stopped reporting (killed or crashed). Its last words are above.");
                return;
            }
            long s = (System.currentTimeMillis() - runStarted) / 1000;
            int pct;
            String stageText;
            if (runStage >= 4) {
                pct = 1000; stageText = "Finishing";
            } else if (runStage == 3 && decTotal > 0) {
                pct = 600 + (int) (380L * decN / decTotal);
                stageText = "Decoding score " + decN + "/" + decTotal;
            } else if (runStage == 2) {
                // Encoding prints nothing until it ends — creep the bar
                // toward 58% so it visibly moves without lying.
                pct = 80 + (int) (500 * (1 - Math.exp(-s / 300.0)));
                stageText = "Encoding audio (the long part)";
            } else {
                pct = 30; stageText = "Loading model";
            }
            progress.setProgress(pct);
            // v1.33: no time estimate anywhere (Rabby's ruling) — stage + elapsed + % only.
            statusLabel.setText(String.format(Locale.US,
                    "%s… %d:%02d elapsed · %d%% — safe to switch apps",
                    stageText, s / 60, s % 60, pct / 10));
            return;
        }
        if (st.startsWith("DONE")) {
            int code = -1;
            try { code = Integer.parseInt(st.substring(4).trim()); } catch (Exception ignored) {}
            transcribing = false;
            transcribeBtn.setEnabled(true);
            if (stopTranscribeBtn != null) stopTranscribeBtn.setVisibility(View.GONE);
            progress.setProgress(1000); // stays visible with the total time
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            String display = pendingDisplay;
            File audio = pendingAudio;
            if (display == null) {
                display = currentOutDir.getName();
                audio = findAudioForOutDir(currentOutDir);
            }
            onTranscriptionDone(code, currentOutDir, display, audio);
        }
    }

    private void drainEngineLog() {
        try {
            File f = EngineService.logFile(currentOutDir);
            if (!f.exists()) return;
            long len = f.length();
            if (len < lastEngineLogPos) lastEngineLogPos = 0;
            // Huge backlog (e.g. reattaching after a long run): skip to
            // the last chunk instead of replaying megabytes of progress.
            if (len - lastEngineLogPos > 65536) lastEngineLogPos = len - 8192;
            if (len == lastEngineLogPos) return;
            FileInputStream in = new FileInputStream(f);
            in.skip(lastEngineLogPos);
            byte[] buf = new byte[(int) Math.min(len - lastEngineLogPos, 8192)];
            int n = in.read(buf);
            in.close();
            if (n > 0) {
                lastEngineLogPos += n;
                String chunk = new String(buf, 0, n, "UTF-8").trim();
                if (!chunk.isEmpty()) {
                    for (String line : chunk.split("\\r?\\n")) {
                        trackStage(line);
                        log("· " + line);
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    /** Stage tracking for the progress bar, from engine log lines. */
    private void trackStage(String line) {
        try {
            if (line.contains("[run] device=")) {          // a (re)start — e.g. GPU→CPU retry
                runStage = 1; decN = 0; decTotal = 0;
            } else if (line.contains("Transcribed:")) {
                runStage = 4;
            } else if (line.contains("Encoded:")) {
                if (runStage < 3) runStage = 3;
            } else if (line.contains("Decoding ")) {
                String t = line.substring(line.indexOf("Decoding ") + 9).trim();
                int slash = t.indexOf('/');
                if (slash > 0) {
                    decN = Integer.parseInt(t.substring(0, slash).trim());
                    decTotal = Integer.parseInt(t.substring(slash + 1).trim());
                    runStage = 3;
                }
            } else if (line.contains("Window ")) {
                if (runStage < 2) runStage = 2;
            } else if (line.contains("backend:")) {
                if (runStage < 1) runStage = 1;
            }
        } catch (Exception ignored) {}
    }

    private File findAudioForOutDir(File outDir) {
        File[] files = songsDir.listFiles();
        if (files != null) {
            for (File f : files) {
                String stem = f.getName().replaceAll("\\.[^.]+$", "");
                if (sanitize(stem).equals(outDir.getName())) return f;
            }
        }
        return null;
    }

    private void onTranscriptionDone(int exit, File outDir, String display, File audio) {
        long s = (System.currentTimeMillis() - runStarted) / 1000;
        statusLabel.setText("Done in " + (s / 60) + ":" + String.format(Locale.US, "%02d", s % 60));
        File abcFile = new File(outDir, "score.abc");
        if (exit != 0 || !abcFile.exists() || abcFile.length() == 0) {
            progress.setProgress(0);
            progress.setVisibility(View.GONE);
            statusLabel.setText("Transcription failed — see log");
            expandLog();
            log("Transcription FAILED (exit " + exit + "). Engine's words are in the log above.");
            return;
        }
        log("Transcription finished ✓");
        loadResults(outDir);
        // Auto-export: the user wants the sheet, MIDI and data files
        // in a phone location he can open — not buried in the app
        // sandbox. Lands in Download/SheetSage2/<song>/.
        int exported = exportSongOutputs(outDir);
        if (exported > 0) {
            log("Files saved to Download/SheetSage2/" + outDir.getName() + "/ (" + exported + " file(s))");
            toast("Saved to Downloads/SheetSage2/" + outDir.getName());
            try { new FileOutputStream(new File(outDir, ".exported")).close(); } catch (Exception ignored) {}
        }
        if (audio != null && display != null) {
            addHistory(display, audio, outDir);
            refreshLibrary();
        }
        pendingDisplay = null;
        pendingAudio = null;
    }



    private void loadResults(File outDir) {
        try {
            File abcFile = new File(outDir, "score.abc");
            currentAbc = readText(abcFile);
            currentOutDir = outDir;
            Abc abc = Abc.parse(currentAbc);
            setChip(chipBpm, "BPM", abc.bpmText());
            setChip(chipKey, "KEY", abc.keyText());
            setChip(chipMeter, "METER", abc.meterText());
            abcView.setText(currentAbc);
            abcView.setTextColor(TEXT);
            File mid = new File(outDir, "transcription.mid");
            boolean ok = AbcMidi.convert(currentAbc, mid);
            log(ok ? "MIDI generated: transcription.mid (" + fmtSize(mid.length()) + ")"
                   : "MIDI generation skipped (no notes parsed).");
            // v1.30: MusicXML alongside the MIDI, same ABC data.
            try {
                File xml = new File(outDir, "score.musicxml");
                if (MusicXml.convert(currentAbc, xml, currentSongName)) {
                    log("MusicXML generated: score.musicxml (" + fmtSize(xml.length()) + ") — opens in MuseScore/Dorico");
                }
            } catch (Exception ignored) {}
            // score panel
            transpose = 0;
            semiTranspose = 0;
            instrumental = false;
            lastGenTranspose = Integer.MIN_VALUE;
            refreshVoiceToggles();
            setToggle(instrBtn, false);
            // v1.39: the has-score / has-voice-2 checks still come
            // from the ScoreView PARSER (the class is retained for
            // parsing + the PDF fallback); the staff itself is
            // engraved by ABCjs via renderNotation().
            ScoreView.Data parsedScore = ScoreView.parse(currentAbc);
            currentHasScore = parsedScore != null && !parsedScore.notes.isEmpty();
            currentHasVoice2 = parsedScore != null && parsedScore.voice2Data != null
                    && !parsedScore.voice2Data.notes.isEmpty();
            boolean has = currentHasScore;
            if (voice2Btn != null) {
                voice2Btn.setEnabled(currentHasVoice2);
                // v1.36: pairing is ON by default when the score has
                // a second voice (Rabby's reference layout); the
                // Voice 2 toggle still hides the instrumental staff.
                showVoice2 = currentHasVoice2;
                setToggle(voice2Btn, showVoice2);
            }
            updateScoreVisibility();
            if (has) renderNotation();
            if (!has) scorePlaceholder.setText("The engine produced a score, but no notes could be drawn from it — the raw ABC is in RESULTS below.");
            listenBtn.setEnabled(has);
            midiBtn.setEnabled(ok);
            pdfBtn.setEnabled(has);
            if (fullScreenBtn != null) fullScreenBtn.setEnabled(has);
            if (shareBtn != null) shareBtn.setEnabled(has || ok);
            if (playbackExtras != null) playbackExtras.setVisibility(has ? View.VISIBLE : View.GONE);
            instrBtn.setEnabled(has);
            voiceDownBtn.setEnabled(has);
            voiceUpBtn.setEnabled(has);
            exportBtn.setEnabled(true);
            copyAbcBtn.setEnabled(true);
        } catch (Exception e) {
            log("Could not load results: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ history/library
    private JSONArray readHistory() {
        try {
            if (historyFile.exists()) return new JSONArray(readText(historyFile));
        } catch (Exception ignored) {}
        return new JSONArray();
    }

    /** De-duplicated view of a history array (v1.31): newest first,
     *  an entry is dropped when its song+output key OR its audio path
     *  matches an entry already kept. Same JSON keys as v1.26/v1.30 —
     *  old history files load unchanged. */
    private static JSONArray dedupedHistory(JSONArray arr) {
        try {
            java.util.List<String> soKeys = new java.util.ArrayList<String>();
            java.util.List<String> auKeys = new java.util.ArrayList<String>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                soKeys.add(o == null ? ("\u0000" + i) : LibraryDedupe.songOutKey(o.optString("song"), o.optString("out")));
                auKeys.add(o == null ? "" : o.optString("audio"));
            }
            boolean[] keep = LibraryDedupe.keepIndices(soKeys, auKeys);
            JSONArray out = new JSONArray();
            for (int i = 0; i < arr.length(); i++) if (keep[i]) out.put(arr.get(i));
            return out;
        } catch (Exception e) {
            return arr;
        }
    }

    private void addHistory(String display, File audio, File outDir) {
        try {
            Abc abc = Abc.parse(currentAbc == null ? "" : currentAbc);
            JSONObject e = new JSONObject();
            e.put("song", display);
            e.put("date", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()));
            e.put("audio", audio.getAbsolutePath());
            e.put("out", outDir.getAbsolutePath());
            e.put("bpm", abc.bpmText()); e.put("key", abc.keyText()); e.put("meter", abc.meterText());
            JSONArray arr = readHistory();
            JSONArray withNew = new JSONArray();
            withNew.put(e);
            for (int i = 0; i < arr.length(); i++) withNew.put(arr.get(i));
            JSONArray dedup = dedupedHistory(withNew);
            JSONArray next = new JSONArray();
            for (int i = 0; i < dedup.length() && next.length() < 50; i++) next.put(dedup.get(i));
            writeText(historyFile, next.toString(2));
        } catch (Exception ignored) {}
    }

    private void refreshLibrary() {
        if (libraryList == null) return;
        libraryList.removeAllViews();
        JSONArray raw = readHistory();
        JSONArray arr = dedupedHistory(raw);
        if (arr.length() != raw.length()) saveHistoryArray(arr);
        long total = 0;
        File[] od = outputsDir.listFiles();
        if (od != null) for (File d : od) total += dirSize(d);
        if (libStorageLabel != null) libStorageLabel.setText(fmtSize(total) + " \u00b7 " + arr.length() + " song(s)");
        if (arr.length() == 0) {
            libraryList.addView(label("No transcriptions yet.", 12, MUTED, false));
            return;
        }
        java.util.List<JSONObject> entries = new java.util.ArrayList<JSONObject>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject e = arr.optJSONObject(i);
            if (e == null) continue;
            if (!libSearch.isEmpty() && !e.optString("song").toLowerCase(Locale.US).contains(libSearch.toLowerCase(Locale.US))) continue;
            entries.add(e);
        }
        if (libSortName) {
            java.util.Collections.sort(entries, new java.util.Comparator<JSONObject>() {
                @Override public int compare(JSONObject a, JSONObject b) {
                    return a.optString("song").compareToIgnoreCase(b.optString("song"));
                }
            });
        }
        if (entries.isEmpty()) {
            libraryList.addView(label("No songs match the search.", 12, MUTED, false));
            return;
        }
        // Compact rows (v1.31): at most 5 shown unless expanded.
        int show = (libShowAll || !libSearch.isEmpty()) ? entries.size() : Math.min(5, entries.size());
        for (int idx = 0; idx < show; idx++) {
            final JSONObject e = entries.get(idx);
            LinearLayout rowL = row();
            rowL.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 0, 0, dp(2));
            rowL.setLayoutParams(rlp);
            rowL.setPadding(dp(4), dp(6), dp(2), dp(6));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView title = label(e.optString("song"), 14, TEXT, false);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(title);
            File outDir = new File(e.optString("out"));
            long sz = outDir.exists() ? dirSize(outDir) : 0;
            String sub = e.optString("date") + (sz > 0 ? " \u00b7 " + fmtSize(sz) : "")
                    + " \u00b7 BPM " + e.optString("bpm") + " \u00b7 " + e.optString("key");
            TextView subTv = label(sub, 11, MUTED, false);
            subTv.setSingleLine(true);
            subTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(subTv);
            rowL.addView(texts);
            TextView menuBtn = label("\u22ee", 18, ACCENT, true);
            menuBtn.setContentDescription("Actions for " + e.optString("song"));
            menuBtn.setPadding(dp(10), dp(4), dp(6), dp(4));
            menuBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showEntryMenu(e); }
            });
            rowL.addView(menuBtn);
            rowL.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { loadLibraryEntry(e); }
            });
            rowL.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) { showEntryMenu(e); return true; }
            });
            libraryList.addView(rowL);
        }
        if (entries.size() > 5 && libSearch.isEmpty()) {
            final boolean expanded = libShowAll;
            TextView toggle = label(expanded ? "Show less" : "Show all (" + entries.size() + ")", 12, ACCENT, false);
            toggle.setGravity(Gravity.CENTER);
            toggle.setPadding(0, dp(6), 0, dp(6));
            toggle.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { libShowAll = !libShowAll; refreshLibrary(); }
            });
            libraryList.addView(toggle);
        }
    }

    /** Per-entry actions (v1.31): one menu instead of a button stack. */
    private void showEntryMenu(final JSONObject e) {
        String[] items = {"Load", "Rename", "Share MIDI", "Delete"};
        styledItems(e.optString("song"), items, new boolean[]{false, false, false, true}, 0,
                new StyledItemAction() {
                    @Override public void run(Dialog d, int which) {
                        switch (which) {
                            case 0: loadLibraryEntry(e); break;
                            case 1: promptRenameEntry(e); break;
                            case 2: {
                                File out = new File(e.optString("out"));
                                File mid = new File(out, "transcription.mid");
                                if (mid.exists()) shareFile(mid, "audio/midi");
                                else toast("No MIDI file for that entry");
                                break;
                            }
                            case 3: confirmDeleteEntry(e); break;
                        }
                    }
                });
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long t = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) t += dirSize(k);
        return t;
    }

    private void loadLibraryEntry(JSONObject e) {
        File out = new File(e.optString("out"));
        File audio = new File(e.optString("audio"));
        if (audio.exists()) setSong(audio, e.optString("song"));
        if (out.exists()) {
            stopScorePlayer();
            currentSongName = e.optString("song");
            loadResults(out);
            log("Loaded previous results: " + e.optString("song"));
        } else {
            log("Output folder for that entry is gone.");
        }
    }

    private void saveHistoryArray(JSONArray arr) {
        try { writeText(historyFile, arr.toString(2)); } catch (Exception ignored) {}
    }

    private void promptRenameEntry(final JSONObject e) {
        final EditText input = new EditText(this);
        input.setText(e.optString("song"));
        input.setSingleLine(true);
        styledInput("Rename song", input, "Save", 0, new StyledAction() {
            @Override public void run(Dialog d) {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) { toast("Name cannot be empty"); return; }
                try {
                    JSONArray arr = readHistory();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null && o.optString("out").equals(e.optString("out"))) o.put("song", name);
                    }
                    saveHistoryArray(arr);
                    refreshLibrary();
                    toast("Renamed");
                } catch (Exception ex) { log("Rename failed: " + ex.getMessage()); }
            }
        });
    }

    private void confirmDeleteEntry(final JSONObject e) {
        styledConfirm("Delete \"" + e.optString("song") + "\"?",
                "Removes the library entry and its output folder (score, MIDI, PDF). The original audio file in the app's songs folder is also removed if it belongs only to this entry. Files already exported to Downloads stay.",
                "Delete", true, new StyledAction() {
                    @Override public void run(Dialog d) {
                        try {
                            File out = new File(e.optString("out"));
                            deleteRecursive(out);
                            JSONArray arr = readHistory();
                            JSONArray next = new JSONArray();
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.optJSONObject(i);
                                if (o != null && !o.optString("out").equals(e.optString("out"))) next.put(o);
                            }
                            saveHistoryArray(next);
                            refreshLibrary();
                            toast("Deleted");
                        } catch (Exception ex) { log("Delete failed: " + ex.getMessage()); }
                    }
                });
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }

    private void confirmClearOldOutputs() {
        JSONArray arr = readHistory();
        if (arr.length() <= 5) { toast("Nothing old to clear — the 5 newest are always kept"); return; }
        styledConfirm("Clear old outputs?",
                "Keeps the 5 newest library entries and deletes the older output folders to free storage. Exported Downloads copies stay.",
                "Clear", false, new StyledAction() {
                    @Override public void run(Dialog d) {
                        try {
                            JSONArray arr2 = readHistory();
                            JSONArray next = new JSONArray();
                            for (int i = 0; i < arr2.length(); i++) {
                                JSONObject o = arr2.optJSONObject(i);
                                if (o == null) continue;
                                if (i < 5) next.put(o);
                                else deleteRecursive(new File(o.optString("out")));
                            }
                            saveHistoryArray(next);
                            refreshLibrary();
                            toast("Old outputs cleared");
                        } catch (Exception ex) { log("Clear failed: " + ex.getMessage()); }
                    }
                });
    }

    // ------------------------------------------------------------ v1.30 features
    private void cancelTranscription() {
        if (!transcribing) return;
        try {
            Intent svc = new Intent(this, EngineService.class);
            svc.putExtra(EngineService.EXTRA_CANCEL, true);
            startService(svc);
            statusLabel.setText("Cancelling…");
            log("Stop requested — killing the engine process.");
        } catch (Exception e) {
            log("Cancel failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ share / export menu
    private File shareCopy(File src) throws Exception {
        File dir = new File(getFilesDir(), "share");
        dir.mkdirs();
        File dst = new File(dir, src.getName());
        AudioTools.copyFile(src, dst);
        return dst;
    }

    private void shareFile(File src, String mime) {
        try {
            File copy = shareCopy(src);
            Uri uri = new Uri.Builder().scheme("content")
                    .authority("com.rabby.sheetsage2.share")
                    .appendPath(copy.getName()).build();
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share " + src.getName()));
        } catch (Exception e) {
            log("Share failed: " + e.getMessage());
            toast("Share failed — see log");
        }
    }

    private void showExportShareMenu() {
        if (currentOutDir == null || currentAbc == null) { toast("Transcribe a song first"); return; }
        final File abcF = new File(currentOutDir, "score.abc");
        final File midF = new File(currentOutDir, "transcription.mid");
        final File pdfF = new File(currentOutDir, "score.pdf");
        final File xmlF = new File(currentOutDir, "score.musicxml");
        String[] items = {
                "Export all to Downloads",
                "Share ABC", "Share MIDI", "Share PDF", "Share MusicXML",
                "Export MusicXML to Downloads", "Generate PDF first (for sharing)"};
        styledItems("Export / Share", items, null, 0, new StyledItemAction() {
                    @Override public void run(Dialog d, int which) {
                        switch (which) {
                            case 0: exportResults(); break;
                            case 1: if (abcF.exists()) shareFile(abcF, "text/vnd.abc"); break;
                            case 2: if (midF.exists()) shareFile(midF, "audio/midi"); else toast("No MIDI yet"); break;
                            case 3:
                                // v1.39: PDF generation is async (ABCjs
                                // engraving) — share when it lands.
                                if (pdfF.exists()) shareFile(pdfF, "application/pdf");
                                else exportPdf(new Runnable() {
                                    @Override public void run() {
                                        if (pdfF.exists()) shareFile(pdfF, "application/pdf");
                                        else toast("PDF failed — see log");
                                    }
                                });
                                break;
                            case 4:
                                if (!xmlF.exists()) MusicXml.convert(currentAbc, xmlF, currentSongName);
                                if (xmlF.exists()) shareFile(xmlF, "application/vnd.recordare.musicxml+xml");
                                else toast("MusicXML generation failed");
                                break;
                            case 5:
                                if (!xmlF.exists()) MusicXml.convert(currentAbc, xmlF, currentSongName);
                                if (xmlF.exists() && Build.VERSION.SDK_INT >= 29 && exportOne(xmlF, "application/vnd.recordare.musicxml+xml")) {
                                    toast("MusicXML saved to Downloads/SheetSage2");
                                } else toast("MusicXML export failed");
                                break;
                            case 6: exportPdf(); break;
                        }
                    }
                });
    }

    private void shareCrashLog() {
        String crash = CrashLog.read(this);
        if (crash == null || crash.trim().isEmpty()) { toast("No crash log saved"); return; }
        try {
            File f = new File(getFilesDir(), "share/crash-log.txt");
            f.getParentFile().mkdirs();
            writeText(f, crash);
            shareFile(f, "text/plain");
        } catch (Exception e) {
            // fall back to clipboard
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("SheetSage2 crash log", crash));
            toast("Crash log copied — paste it where you report the bug");
        }
    }

    // ------------------------------------------------------------ settings backup
    private void exportSettingsBackup() {
        try {
            JSONObject root = new JSONObject();
            root.put("app", "SheetSage2");
            root.put("backupVersion", 1);
            android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
            JSONObject st = new JSONObject();
            for (java.util.Map.Entry<String, ?> e : sp.getAll().entrySet()) st.put(e.getKey(), e.getValue());
            root.put("settings", st);
            root.put("history", readHistory());
            File f = new File(getFilesDir(), "share/sheetsage2-backup.json");
            f.getParentFile().mkdirs();
            writeText(f, root.toString(2));
            shareFile(f, "application/json");
            log("Settings backup created (settings + library index; models not included).");
        } catch (Exception e) {
            log("Backup failed: " + e.getMessage());
            toast("Backup failed — see log");
        }
    }

    private void importSettingsBackup(final Uri uri) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    InputStream in = getContentResolver().openInputStream(uri);
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                    in.close();
                    JSONObject root = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
                    JSONObject st = root.optJSONObject("settings");
                    if (st != null) {
                        android.content.SharedPreferences.Editor ed = getSharedPreferences("settings", MODE_PRIVATE).edit();
                        java.util.Iterator<String> keys = st.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            Object v = st.get(k);
                            if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
                            else if (v instanceof Number) ed.putInt(k, ((Number) v).intValue());
                            else ed.putString(k, String.valueOf(v));
                        }
                        ed.apply();
                    }
                    JSONArray hist = root.optJSONArray("history");
                    if (hist != null) writeText(historyFile, dedupedHistory(hist).toString(2));
                    ui.post(new Runnable() { @Override public void run() {
                        toast("Backup imported — restarting");
                        recreate();
                    }});
                } catch (final Exception e) {
                    ui.post(new Runnable() { @Override public void run() {
                        log("Import failed: " + e.getMessage());
                        toast("That file is not a SheetSage2 backup");
                    }});
                }
            }
        }).start();
    }

    // ------------------------------------------------------------ first-run guide + update check
    private void maybeShowFirstRunGuide() {
        android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (sp.getBoolean("guideShown130", false)) return;
        final String[] panels = {
                "1 of 3 — What it does\n\nSheetSage2 turns a song on your phone into a lead sheet: staff score, chords, MIDI, PDF and MusicXML. Everything runs on your phone — no account, no upload, works offline after the model download.",
                "2 of 3 — One-time model download\n\nTap Download model once (~1.0 GB, Q8). It is stored in the app and never downloaded again. GPU/F32 options are in Settings → Advanced — CPU + Q8 is the proven path.",
                "3 of 3 — How long it takes\n\nA 5-minute song takes about 7–9 minutes on a fast phone — the app always transcribes the full song file you pick. Keep the phone cool — heat slows it down."};
        final int[] idx = {0};
        LinearLayout content = dialogContent("Welcome to SheetSage2 v1.38");
        final TextView body = label(panels[0], 14, TEXT, false);
        body.setPadding(0, dp(4), 0, dp(8));
        content.addView(body);
        content.addView(gap(10));
        final Dialog dlg = styledDialog(content, false);
        // Same 3-panel flow as before (Skip marks the guide seen and
        // closes; Next advances and becomes Done on the last panel) —
        // buttons are the app's own button() helpers in a
        // dialogButtonRow, with positiveDismisses=false so Next does
        // not close the dialog between panels.
        final Button[] nextBtn = new Button[1];
        LinearLayout btnRow = dialogButtonRow(dlg, "Skip", new StyledAction() {
                    @Override public void run(Dialog d) {
                        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("guideShown130", true).apply();
                    }
                }, "Next", false, new StyledAction() {
                    @Override public void run(Dialog d) {
                        idx[0]++;
                        if (idx[0] >= panels.length) {
                            getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("guideShown130", true).apply();
                            d.dismiss();
                        } else {
                            body.setText(panels[idx[0]]);
                            if (idx[0] == panels.length - 1 && nextBtn[0] != null)
                                nextBtn[0].setText("Done");
                        }
                    }
                }, false);
        // dialogButtonRow builds: [Skip][Next] — keep a handle on Next
        // so the last panel can rename it to Done, as before.
        nextBtn[0] = (Button) btnRow.getChildAt(1);
        content.addView(btnRow);
        showStyledDialog(dlg, 0);
    }

    private void maybeCheckForUpdate() {
        android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        long last = sp.getLong("lastUpdateCheck", 0);
        if (System.currentTimeMillis() - last < 24L * 3600 * 1000) return;
        sp.edit().putLong("lastUpdateCheck", System.currentTimeMillis()).apply();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                            "https://api.github.com/repos/Rabbyorton/SheetSage2-Android/releases/latest").openConnection();
                    c.setConnectTimeout(8000); c.setReadTimeout(8000);
                    c.setRequestProperty("User-Agent", "SheetSage2-Android");
                    if (c.getResponseCode() != 200) return;
                    InputStream in = c.getInputStream();
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                    in.close();
                    JSONObject rel = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
                    String tag = rel.optString("tag_name", "").replaceFirst("^v", "");
                    String url = rel.optString("html_url", "https://github.com/Rabbyorton/SheetSage2-Android/releases");
                    String mine = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                    if (tag.compareTo(mine) > 0) {
                        final String text = "Update available: v" + tag + " — tap to open the release page  ✕";
                        final String fUrl = url;
                        ui.post(new Runnable() { @Override public void run() {
                            if (updateBanner == null) return;
                            updateBanner.setText(text);
                            updateBanner.setVisibility(View.VISIBLE);
                            updateBanner.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) {
                                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fUrl))); }
                                    catch (Exception ignored) {}
                                }
                            });
                            updateBanner.setOnLongClickListener(new View.OnLongClickListener() {
                                @Override public boolean onLongClick(View v) {
                                    updateBanner.setVisibility(View.GONE);
                                    return true;
                                }
                            });
                        }});
                    }
                } catch (Exception ignored) {
                    // offline or GitHub unreachable: stay silent (by design)
                }
            }
        }).start();
    }

    // ------------------------------------------------------------ io utils
    /** Streamed read. The old version sized the buffer from
     *  f.length() and looped on read(data, off, len-off): for an
     *  EMPTY file that is read(...,0), which returns 0 (not -1)
     *  forever — an infinite loop on the UI thread that froze the
     *  app with its UI visible. A 0-byte leftover (history, status
     *  or run-pointer file truncated by a crash) triggered it on
     *  every launch. This version cannot spin: the buffer is never
     *  empty and EOF returns -1. */
    private static String readText(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static void writeText(File f, String s) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        out.write(s.getBytes("UTF-8"));
        out.close();
    }
}
