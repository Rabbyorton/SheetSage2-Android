package com.rabby.sheetsage2;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfDocument;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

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
 *  with Listen playback + playhead, MIDI/PDF export, Instrumental and
 *  Voice ±8va playback variants, ABC editing and a Songbook. */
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
    // MuScriptor medium (SheetStudio v2.0) — multi-instrument
    // transcription: audio → multi-track MIDI. Engine muscriptor.cpp
    // (MIT code); weights CC BY-NC 4.0 (non-commercial use only).
    static final String MU_FILE = "muscriptor-medium-f16.gguf";
    static final String MU_URL = "https://huggingface.co/DamRsn/muscriptor-gguf/resolve/main/v1/muscriptor-medium-f16.gguf";
    static final long MU_SIZE = 618_442_496L;   // exact bytes
    static final long MU_MIN = 600_000_000L;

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
    private String prefEngine = "sage";    // sage | mu (SheetStudio v2.0)

    private void loadPrefs() {
        android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        prefTheme = sp.getString("theme", "dark");
        prefAccent = sp.getString("accent", "orion");
        prefDevice = sp.getString("device", "cpu");
        prefModel = sp.getString("model", "auto");
        prefThreads = sp.getInt("threads", 0);
        prefEngine = sp.getString("engine", "sage");
    }

    private void savePrefs() {
        getSharedPreferences("settings", MODE_PRIVATE).edit()
                .putString("theme", prefTheme)
                .putString("accent", prefAccent)
                .putString("device", prefDevice)
                .putString("model", prefModel)
                .putInt("threads", prefThreads)
                .putString("engine", prefEngine)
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
    private LinearLayout libraryList;

    // score panel
    private ScoreView scoreView;
    private ScrollView scoreScroll;
    // SheetStudio v2.0 — engine-mode UI (Lead sheet / Multi-instrument)
    private TextView segEngSage, segEngMu, engineNote;
    private TextView muStatus, muDesc;
    private Button downloadMuBtn, deleteMuBtn;
    private LinearLayout sageRow1, sageRow2, muRow, scoreCard;
    private String pendingKind = "sage";   // engine of the running/last run
    private boolean muResultsActive = false;
    private boolean muListenLoaded = false;
    private TextView scorePlaceholder, timeLabel;
    private SeekBar seekBar;
    private Button listenBtn, midiBtn, pdfBtn, instrBtn, voiceDownBtn, voiceUpBtn;
    private TextView segFull, segMelody, segNone;
    private int mode = MODE_FULL;
    private int transpose = 0;
    private boolean instrumental = false;
    private int lastGenTranspose = Integer.MIN_VALUE;
    private boolean lastGenInstr = false;

    private File modelsDir, songsDir, outputsDir, outputsMuDir, historyFile, currentRunFile;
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
                if (scoreView != null && scoreView.data() != null)
                    scoreView.setPlayheadQ(scoreView.data().totalQ * pos / dur);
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
        outputsMuDir = new File(getFilesDir(), "outputs_mu"); outputsMuDir.mkdirs();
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
        applyEngineMode();
        String vn = "?";
        try { vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        log("SheetStudio v" + vn);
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
        TextView title = label("♪ SheetStudio", 26, TEXT, true);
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
        root.addView(label("Audio → lead sheet · multi-instrument MIDI · score — local, offline, on your phone", 12.5f, MUTED, false));

        // Model card
        LinearLayout mc = card();
        mc.addView(label("MODEL", 11, MUTED, true));
        modelStatus = label("Checking…", 14, TEXT, false);
        mc.addView(modelStatus);
        modelProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        modelProgress.setMax(1000); modelProgress.setVisibility(View.GONE);
        mc.addView(modelProgress);
        LinearLayout mr = row();
        sageRow1 = mr;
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
        f32Status = label("GPU model (F32): Checking…", 13, TEXT, false);
        mc.addView(f32Status);
        LinearLayout fr = row();
        sageRow2 = fr;
        downloadF32Btn = chipButton("Download F32 for GPU (~2.76 GB)");
        downloadF32Btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDownloadF32(); }
        });
        fr.addView(downloadF32Btn);
        deleteF32Btn = chipButton("Delete");
        deleteF32Btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmDeleteModels(true); }
        });
        fr.addView(deleteF32Btn);
        ratioRow(downloadF32Btn, deleteF32Btn);
        mc.addView(fr);
        f32Desc = label("The GPU needs the unquantized F32 pair — your Adreno driver cannot compile the Q8 shaders. CPU keeps using the smaller Q8 pair.", 11, MUTED, false);
        mc.addView(f32Desc);
        // MuScriptor model row (SheetStudio v2.0) — visible only in
        // Multi-instrument mode; applyEngineMode() owns visibility.
        muStatus = label("MuScriptor medium: Checking…", 13, TEXT, false);
        mc.addView(muStatus);
        muRow = row();
        downloadMuBtn = chipButton("Download MuScriptor (~590 MB)");
        downloadMuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDownloadMu(); }
        });
        muRow.addView(downloadMuBtn);
        deleteMuBtn = chipButton("Delete");
        deleteMuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmDeleteMu(); }
        });
        muRow.addView(deleteMuBtn);
        ratioRow(downloadMuBtn, deleteMuBtn);
        mc.addView(muRow);
        muDesc = label("Multi-instrument transcription by Kyutai × Mirelo: every instrument as its own MIDI track. CPU only. Weights are CC BY-NC — personal use, not for paid client work.", 11, MUTED, false);
        mc.addView(muDesc);
        root.addView(mc);

        // Song card
        LinearLayout sc = card();
        sc.addView(label("SONG", 11, MUTED, true));
        songTitle = label("No song loaded", 17, TEXT, true);
        sc.addView(songTitle);
        songMeta = label("Pick an MP3 or WAV from your phone.", 12, MUTED, false);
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
        sc.addView(sr);
        root.addView(sc);

        // Engine selector (SheetStudio v2.0): two transcription
        // engines in one app, same segmented style as the score modes.
        LinearLayout eseg = new LinearLayout(this);
        eseg.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable ebg = new GradientDrawable();
        ebg.setColor(BTN); ebg.setCornerRadius(dp(11));
        eseg.setBackground(ebg);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.setMargins(0, dp(4), 0, dp(6));
        eseg.setLayoutParams(elp);
        segEngSage = segButton("Lead sheet");
        segEngMu = segButton("Multi-instrument");
        segEngSage.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setEngine("sage"); }
        });
        segEngMu.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setEngine("mu"); }
        });
        eseg.addView(segEngSage);
        eseg.addView(segEngMu);
        root.addView(eseg);
        engineNote = label("", 11.5f, MUTED, false);
        root.addView(engineNote);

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
        root.addView(transcribeBtn);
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
        exportBtn = button("Export ABC + MIDI to Downloads", false);
        exportBtn.setEnabled(false);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportResults(); }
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

    // ------------------------------------------------------------ engine mode (v2.0)
    private void setEngine(String e) {
        prefEngine = e;
        savePrefs();
        applyEngineMode();
    }

    private void styleEngineSeg() {
        TextView[] segs = { segEngSage, segEngMu };
        boolean[] ons = { !"mu".equals(prefEngine), "mu".equals(prefEngine) };
        for (int i = 0; i < segs.length; i++) {
            if (segs[i] == null) continue;
            GradientDrawable g = new GradientDrawable();
            g.setColor(ons[i] ? ACCENT : Color.TRANSPARENT);
            g.setCornerRadius(dp(9));
            segs[i].setBackground(g);
            segs[i].setTextColor(ons[i] ? Color.WHITE : MUTED);
            segs[i].setTypeface(ons[i] ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    /** Show the selected engine's model rows and hide the other's;
     *  the SCORE card belongs to Lead sheet mode only. */
    private void applyEngineMode() {
        boolean mu = "mu".equals(prefEngine);
        styleEngineSeg();
        int sageVis = mu ? View.GONE : View.VISIBLE;
        int muVis = mu ? View.VISIBLE : View.GONE;
        if (modelStatus != null) modelStatus.setVisibility(sageVis);
        if (sageRow1 != null) sageRow1.setVisibility(sageVis);
        if (modelDesc != null) modelDesc.setVisibility(!mu && !modelReady() ? View.VISIBLE : View.GONE);
        if (f32Status != null) f32Status.setVisibility(sageVis);
        if (sageRow2 != null) sageRow2.setVisibility(sageVis);
        if (f32Desc != null) f32Desc.setVisibility(!mu && !f32Ready() ? View.VISIBLE : View.GONE);
        if (muStatus != null) muStatus.setVisibility(muVis);
        if (muRow != null) muRow.setVisibility(muVis);
        if (muDesc != null) muDesc.setVisibility(mu && !muReady() ? View.VISIBLE : View.GONE);
        if (scoreCard != null) scoreCard.setVisibility(mu ? View.GONE : View.VISIBLE);
        if (engineNote != null) engineNote.setText(mu
                ? "Multi-instrument: every instrument as its own MIDI track (MuScriptor · CPU). No lead-sheet score in this mode."
                : "Lead sheet: melody + chords with a rendered score (SheetSage2).");
    }

    private void setMode(int m) {
        mode = m;
        styleSeg();
        boolean show = (mode != MODE_NONE);
        if (scoreScroll != null) scoreScroll.setVisibility(show ? View.VISIBLE : View.GONE);
        scorePlaceholder.setVisibility(show && !scoreView.hasScore() ? View.VISIBLE : View.GONE);
        if (currentAbc != null && show) scoreView.setScore(currentAbc, mode == MODE_FULL);
    }

    private void buildScoreCard(LinearLayout root) {
        LinearLayout sc = card();
        scoreCard = sc;
        sc.addView(label("SCORE (ABC)", 15, TEXT, true));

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
        scoreView = new ScoreView(this);
        // The rendered sheet scrolls inside its own fixed-height
        // window (v1.24, user request): a long score used to stretch
        // the whole page. Visibility toggles target the wrapper.
        scoreScroll = new ScrollView(this);
        scoreScroll.setVerticalFadingEdgeEnabled(false);
        scoreScroll.setFadingEdgeLength(0);
        scoreScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scoreScroll.setNestedScrollingEnabled(true);
        scoreScroll.setVerticalScrollBarEnabled(true);
        scoreScroll.addView(scoreView);
        scoreScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(360)));
        scoreScroll.setVisibility(View.GONE);
        sheet.addView(scoreScroll);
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
        gridCell(actions, editBtn);
        gridCell(actions, songbookBtn);
        gridCell(actions, midiBtn);
        gridCell(actions, pdfBtn);
        gridCell(actions, instrBtn);
        gridCell(actions, voiceDownBtn);
        gridCell(actions, voiceUpBtn, 2);
        sc.addView(actions);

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

    private File muFile() { return new File(modelsDir, MU_FILE); }

    private boolean muReady() {
        return muFile().length() > MU_MIN;
    }

    private void refreshModelStatus() {
        if (modelReady()) {
            modelStatus.setText("CPU model (Q8): Ready ✓ (" + fmtSize(headFile().length() + mertFile().length()) + ")");
            downloadBtn.setText("Re-download");
            if (modelDesc != null) modelDesc.setVisibility(View.GONE);
        } else {
            if (modelDesc != null) modelDesc.setVisibility("mu".equals(prefEngine) ? View.GONE : View.VISIBLE);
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
                downloadF32Btn.setText("Re-download F32");
                if (f32Desc != null) f32Desc.setVisibility(View.GONE);
            } else {
                if (f32Desc != null) f32Desc.setVisibility("mu".equals(prefEngine) ? View.GONE : View.VISIBLE);
                String have = "";
                if (headF32File().exists()) have += " head " + fmtSize(headF32File().length());
                if (mertF32File().exists()) have += " mert " + fmtSize(mertF32File().length());
                f32Status.setText("GPU model (F32): Not downloaded" + (have.isEmpty() ? "" : " (" + have.trim() + ")"));
                downloadF32Btn.setText("Download F32 for GPU (~2.76 GB)");
            }
        }
        if (muStatus != null) {
            if (muReady()) {
                muStatus.setText("MuScriptor medium: Ready ✓ (" + fmtSize(muFile().length()) + ")");
                downloadMuBtn.setText("Re-download");
                if (muDesc != null && "mu".equals(prefEngine)) muDesc.setVisibility(View.GONE);
            } else {
                if (muDesc != null && "mu".equals(prefEngine)) muDesc.setVisibility(View.VISIBLE);
                muStatus.setText("MuScriptor medium: Not downloaded");
                downloadMuBtn.setText("Download MuScriptor (~590 MB)");
            }
        }
        if (deleteMuBtn != null) {
            deleteMuBtn.setVisibility(muFile().length() > 0 ? View.VISIBLE : View.GONE);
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

    /** MuScriptor medium download (single file, exact-size verified). */
    private void toggleDownloadMu() {
        if (downloading) {
            if (downloader != null) downloader.cancel();
            return;
        }
        downloading = true;
        downloader = new Downloader();
        downloadMuBtn.setText("Cancel download");
        modelProgress.setVisibility(View.VISIBLE);
        modelProgress.setProgress(0);
        acquireWakeLock();
        new Thread(new Runnable() {
            @Override public void run() {
                Downloader.Listener listener = new Downloader.Listener() {
                    @Override public void onProgress(final String name, final long done, final long total) {
                        ui.post(new Runnable() {
                            @Override public void run() {
                                muStatus.setText("Downloading " + name + " — " + fmtSize(done)
                                        + (total > 0 ? " / " + fmtSize(total) : ""));
                                if (total > 0) modelProgress.setProgress((int) (1000 * done / total));
                            }
                        });
                    }
                    @Override public void onFileDone(String name) { log("Downloaded: " + name); }
                    @Override public void onError(final String message) { log("Download error: " + message); }
                };
                boolean ok = downloader.download(MU_URL, muFile(), listener);
                final boolean success = ok && muFile().length() == MU_SIZE;
                final boolean sizeWrong = ok && !success;
                ui.post(new Runnable() {
                    @Override public void run() {
                        downloading = false;
                        modelProgress.setVisibility(View.GONE);
                        releaseWakeLock();
                        refreshModelStatus();
                        applyEngineMode();
                        if (success) {
                            log("MuScriptor model ready ✓ — Multi-instrument mode can transcribe.");
                            toast("MuScriptor ready ✓");
                        } else if (sizeWrong) {
                            log("MuScriptor download finished but the file size is wrong ("
                                    + muFile().length() + " bytes, expected " + MU_SIZE
                                    + ") — tap Re-download.");
                        }
                    }
                });
            }
        }).start();
    }

    /** Delete the MuScriptor model (with confirmation). */
    private void confirmDeleteMu() {
        if (downloading) { toast("Wait for the download to finish"); return; }
        if (transcribing) { toast("Wait for the transcription to finish"); return; }
        final File f = muFile();
        long size = f.length();
        if (size == 0) { toast("Nothing to delete"); return; }
        new AlertDialog.Builder(this)
                .setTitle("Delete MuScriptor model?")
                .setMessage("Frees " + fmtSize(size) + ". You can re-download it anytime from this card.")
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        long freed = f.length();
                        f.delete();
                        new File(f.getAbsolutePath() + ".part").delete();
                        refreshModelStatus();
                        applyEngineMode();
                        log("Deleted the MuScriptor model — freed " + fmtSize(freed) + ".");
                        toast("Model deleted");
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Delete one model pair (with confirmation) to reclaim storage. */
    private void confirmDeleteModels(final boolean f32) {
        if (downloading) { toast("Wait for the download to finish"); return; }
        if (transcribing) { toast("Wait for the transcription to finish"); return; }
        final File head = f32 ? headF32File() : headFile();
        final File mert = f32 ? mertF32File() : mertFile();
        long size = head.length() + mert.length();
        if (size == 0) { toast("Nothing to delete"); return; }
        new AlertDialog.Builder(this)
                .setTitle("Delete " + (f32 ? "F32" : "Q8") + " models?")
                .setMessage("Frees " + fmtSize(size) + ". You can re-download them anytime from this card.")
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        long freed = head.length() + mert.length();
                        head.delete();
                        mert.delete();
                        new File(head.getAbsolutePath() + ".part").delete();
                        new File(mert.getAbsolutePath() + ".part").delete();
                        refreshModelStatus();
                        log("Deleted the " + (f32 ? "F32" : "Q8") + " models — freed " + fmtSize(freed) + ".");
                        toast("Models deleted");
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** F32 pair download (GPU mode) — same flow as the Q8 pair. */
    private void toggleDownloadF32() {
        if (downloading) {
            if (downloader != null) downloader.cancel();
            return;
        }
        downloading = true;
        downloader = new Downloader();
        downloadF32Btn.setText("Cancel download");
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
        songMeta.setText(f.getName() + " · " + fmtSize(f.length()) + " · MP3/WAV supported by the engine");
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
        if (lastGenTranspose != transpose || lastGenInstr != instrumental || !f.exists()) {
            if (AbcMidi.convert(currentAbc, f, transpose, !instrumental)) {
                lastGenTranspose = transpose;
                lastGenInstr = instrumental;
            }
        }
        return f;
    }

    private void toggleListen() {
        if (muResultsActive) { toggleMuListen(); return; }
        if (currentAbc == null || currentOutDir == null) { toast("Transcribe a song first"); return; }
        if (scorePlayer != null && scorePlayer.isPlaying()) {
            scorePlayer.pause();
            listenBtn.setText("▷ Listen");
            return;
        }
        startScorePlayback(0);
    }

    /** Listen for MuScriptor results: play the multi-track MIDI
     *  file directly (there is no ABC to regenerate variants from). */
    private void toggleMuListen() {
        if (currentOutDir == null) { toast("Transcribe a song first"); return; }
        try {
            if (scorePlayer != null && scorePlayer.isPlaying()) {
                scorePlayer.pause();
                listenBtn.setText("▷ Listen");
                return;
            }
            if (scorePlayer != null && muListenLoaded) {
                scorePlayer.start();
                listenBtn.setText("❚❚ Pause");
                ui.post(playUpdater);
                return;
            }
            stopScorePlayer();
            File f = new File(currentOutDir, "transcription.mid");
            if (!f.exists()) { toast("No MIDI yet"); return; }
            scorePlayer = new MediaPlayer();
            scorePlayer.setDataSource(f.getAbsolutePath());
            scorePlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) {
                    listenBtn.setText("▷ Listen");
                    seekBar.setProgress(0);
                    muListenLoaded = false;
                }
            });
            scorePlayer.prepare();
            scorePlayer.start();
            muListenLoaded = true;
            listenBtn.setText("❚❚ Pause");
            ui.post(playUpdater);
        } catch (Exception e) {
            log("Listen error: " + e.getMessage());
        }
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
                    if (scoreView != null) scoreView.setPlayheadQ(-1);
                }
            });
            scorePlayer.prepare();
            if (seekMs > 0) scorePlayer.seekTo(seekMs);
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
        muListenLoaded = false;
        if (listenBtn != null) listenBtn.setText("▷ Listen");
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
                {"Q8_0 — 1.01 GB", "q8", "Small and fast on CPU. Its shaders fail on your GPU driver."},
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
        final String[] thNames = {"Auto (all)", "4", "5", "6", "8"};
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
        content.addView(label("Measured on your phone: 4 threads beat 8 (8:38 vs 9:53 for the same clip). Heat matters — back-to-back runs throttle.", 11, MUTED, false));
        content.addView(gap(16));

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
        new AlertDialog.Builder(this)
                .setTitle("Edit score.abc")
                .setView(input)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            writeText(new File(currentOutDir, "score.abc"), input.getText().toString());
                            stopScorePlayer();
                            loadResults(currentOutDir);
                            toast("Score updated");
                        } catch (Exception e) {
                            log("Save failed: " + e.getMessage());
                        }
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void openSongbook() {
        final JSONArray arr = readHistory();
        if (arr.length() == 0) { toast("Songbook is empty — transcribe something first"); return; }
        String[] names = new String[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject e = arr.optJSONObject(i);
            names[i] = e == null ? "?" : e.optString("song") + "  ·  " + e.optString("date");
        }
        new AlertDialog.Builder(this)
                .setTitle("Songbook")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        JSONObject e = arr.optJSONObject(which);
                        if (e == null) return;
                        File out = new File(e.optString("out"));
                        File audio = new File(e.optString("audio"));
                        if (audio.exists()) setSong(audio, e.optString("song"));
                        if (out.exists()) {
                            stopScorePlayer();
                            loadAnyResults(out);
                            log("Loaded from Songbook: " + e.optString("song"));
                        } else {
                            log("That Songbook entry's files are gone.");
                        }
                    }
                })
                .show();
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
        if (mid.exists() && exportOne(mid, "audio/midi", currentOutDir.getName(), muResultsActive)) done++;
        toast(done > 0 ? "Exported to Downloads/SheetSage2" : "Export failed");
        log("Exported " + done + " file(s) to Downloads/SheetSage2");
    }

    private void exportMidi() {
        if (currentOutDir == null || Build.VERSION.SDK_INT < 29) { toast("Nothing to export yet"); return; }
        File mid = new File(currentOutDir, "transcription.mid");
        if (mid.exists() && exportOne(mid, "audio/midi", currentOutDir.getName(), muResultsActive)) {
            toast("MIDI saved to Downloads/SheetSage2");
            log("MIDI exported: " + exportDisplayName("transcription.mid", currentOutDir.getName(), muResultsActive));
        } else {
            toast("MIDI export failed");
        }
    }

    private void exportPdf() {
        if (currentAbc == null) { toast("Transcribe a song first"); return; }
        try {
            ScoreView.Data data = ScoreView.parse(currentAbc);
            if (data.notes.isEmpty()) { toast("No notes to print"); return; }
            int pageW = 595, pageH = 842, margin = 36;
            float drawW = pageW - 2 * margin;
            float sysH = ScoreView.systemHeight(drawW);
            int perPage = Math.max(1, (int) ((pageH - 2 * margin) / sysH));
            int systems = ScoreView.systemCount(data);
            PdfDocument doc = new PdfDocument();
            int sys = 0, pageNo = 1;
            while (sys < systems) {
                PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create();
                PdfDocument.Page page = doc.startPage(info);
                android.graphics.Canvas canvas = page.getCanvas();
                canvas.drawColor(Color.WHITE);
                float y = margin;
                for (int k = 0; k < perPage && sys < systems; k++, sys++) {
                    ScoreView.drawSystem(canvas, data, sys, margin, y, drawW, -1, mode == MODE_FULL);
                    y += sysH;
                }
                doc.finishPage(page);
                pageNo++;
            }
            File pdf = new File(currentOutDir, "score.pdf");
            FileOutputStream fos = new FileOutputStream(pdf);
            doc.writeTo(fos);
            fos.close();
            doc.close();
            if (Build.VERSION.SDK_INT >= 29 && exportOne(pdf, "application/pdf")) {
                toast("PDF saved to Downloads/SheetSage2");
                log("PDF exported: " + exportDisplayName("score.pdf", currentOutDir.getName()) + " (" + (pageNo - 1) + " page(s))");
            } else {
                toast("PDF made (in app storage) — export needs Android 10+");
            }
        } catch (Exception e) {
            log("PDF failed: " + e.getMessage());
            toast("PDF failed — see log");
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
        return exportDisplayName(srcName, sub, false);
    }

    /** MuScriptor variant: its transcription.mid is a multi-track
     *  file, distinct from the same song's lead-sheet MIDI — it gets
     *  a _multitrack suffix so the two never overwrite each other in
     *  Downloads. */
    private static String exportDisplayName(String srcName, String sub, boolean mu) {
        if (sub == null || sub.isEmpty()) return srcName;
        String base = sub.replaceAll("[_\\s]+$", "");
        if (base.isEmpty()) return srcName;
        if (srcName.equals("score.abc")) return base + ".abc";
        if (srcName.equals("transcription.mid")) return base + (mu ? "_multitrack.mid" : ".mid");
        if (srcName.equals("score.pdf")) return base + ".pdf";
        int dot = srcName.lastIndexOf('.');
        String stem = dot > 0 ? srcName.substring(0, dot) : srcName;
        String ext = dot > 0 ? srcName.substring(dot) : "";
        return base + "_" + stem + ext;
    }

    /** Copy one file into Download/SheetSage2/<sub>/ via MediaStore.
     *  Any earlier copy of the same name in that folder is replaced,
     *  so re-exports never pile up "(1)" duplicates. */
    private boolean exportOne(File src, String mime, String sub) {
        return exportOne(src, mime, sub, false);
    }

    private boolean exportOne(File src, String mime, String sub, boolean mu) {
        try {
            String rel = "Download/SheetSage2" + (sub == null || sub.isEmpty() ? "" : "/" + sub);
            String disp = exportDisplayName(src.getName(), sub, mu);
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
        return exportSongOutputs(outDir, false);
    }

    private int exportSongOutputs(File outDir, boolean mu) {
        if (outDir == null || Build.VERSION.SDK_INT < 29) return 0;
        String[] names = { "score.abc", "transcription.mid", "score.pdf",
                "melody_vocal.mid", "melody_instrumental.mid", "chords.mid",
                "events.json", "beat.lab", "downbeat.lab" };
        int done = 0;
        for (String name : names) {
            File f = new File(outDir, name);
            if (f.exists() && f.length() > 0 && exportOne(f, mimeFor(f), outDir.getName(), mu)) done++;
        }
        return done;
    }

    // ------------------------------------------------------------ transcribe (via EngineService)
    private String enginePath() {
        return getApplicationInfo().nativeLibraryDir + "/libyue_transcribe.so";
    }

    private String muEnginePath() {
        return getApplicationInfo().nativeLibraryDir + "/libmuscriptor.so";
    }

    /** MuScriptor run (SheetStudio v2.0): its own output root so its
     *  transcription.mid never collides with the lead-sheet one, and
     *  an engine_kind.txt marker so completion/history know which
     *  results screen to show. */
    private void startMuTranscription() {
        if (transcribing) return;
        if (currentSong == null) { toast("Open a song first"); return; }
        if (!muReady()) {
            log("ERROR: MuScriptor model not downloaded — tap Download MuScriptor in the MODEL card.");
            toast("Download the MuScriptor model first");
            return;
        }
        String stem = currentSong.getName().replaceAll("\\.[^.]+$", "");
        final File outDir = new File(outputsMuDir, sanitize(stem));
        outDir.mkdirs();
        currentOutDir = outDir;
        pendingDisplay = currentSongName;
        pendingAudio = currentSong;
        pendingKind = "mu";
        lastEngineLogPos = 0;
        try { writeText(currentRunFile, outDir.getAbsolutePath()); } catch (Exception ignored) {}
        try { writeText(new File(outDir, "engine_kind.txt"), "mu"); } catch (Exception ignored) {}

        Intent svc = new Intent(this, EngineService.class);
        svc.putExtra(EngineService.EXTRA_KIND, "mu");
        svc.putExtra(EngineService.EXTRA_AUDIO, currentSong.getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_OUTDIR, outDir.getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_MODEL, muFile().getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_ENGINE, muEnginePath());
        svc.putExtra(EngineService.EXTRA_LIBDIR, getApplicationInfo().nativeLibraryDir);
        svc.putExtra(EngineService.EXTRA_SONG_NAME, currentSongName);
        svc.putExtra(EngineService.EXTRA_DEVICE, "CPU");
        svc.putExtra(EngineService.EXTRA_THREADS, prefThreads);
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
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        log("Transcribing → " + currentSongName);
        log("Engine: MuScriptor (multi-instrument) · model muscriptor-medium · threads "
                + (prefThreads > 0 ? "" + prefThreads : "all")
                + " · protected service — safe to leave this screen. Fan on for long songs.");
        ui.post(poller);
    }

    private void startTranscription() {
        if (transcribing) return;
        if ("mu".equals(prefEngine)) { startMuTranscription(); return; }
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
            log("Note: Q8 + Vulkan is the combination your driver rejects — if it fails, the CPU retry rescues the song.");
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
        pendingKind = "sage";
        lastEngineLogPos = 0;
        try { writeText(currentRunFile, outDir.getAbsolutePath()); } catch (Exception ignored) {}
        try { writeText(new File(outDir, "engine_kind.txt"), "sage"); } catch (Exception ignored) {}

        Intent svc = new Intent(this, EngineService.class);
        svc.putExtra(EngineService.EXTRA_AUDIO, currentSong.getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_OUTDIR, outDir.getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_MODEL, runModel.getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_MODEL_CPU, headFile().getAbsolutePath());
        svc.putExtra(EngineService.EXTRA_ENGINE, enginePath());
        svc.putExtra(EngineService.EXTRA_LIBDIR, getApplicationInfo().nativeLibraryDir);
        svc.putExtra(EngineService.EXTRA_MELODY_ONLY, mode == MODE_MELODY);
        svc.putExtra(EngineService.EXTRA_SONG_NAME, currentSongName);
        svc.putExtra(EngineService.EXTRA_DEVICE, runDevice);
        svc.putExtra(EngineService.EXTRA_THREADS, prefThreads);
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
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        log("Transcribing → " + currentSongName);
        log("Engine: " + ("Vulkan0".equals(runDevice) ? "GPU (Vulkan)" : "CPU")
                + " · model " + runModel.getName()
                + " · threads " + (prefThreads > 0 ? "" + prefThreads : "all")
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
                try { pendingKind = readText(new File(outDir, "engine_kind.txt")).trim(); }
                catch (Exception ignored) { pendingKind = "sage"; }
                transcribeBtn.setEnabled(false);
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
        if (st.startsWith("RUNNING")) {
            File sf = EngineService.statusFile(currentOutDir);
            if (System.currentTimeMillis() - sf.lastModified() > 90000) {
                transcribing = false;
                transcribeBtn.setEnabled(true);
                progress.setVisibility(View.GONE);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                statusLabel.setText("Transcription interrupted — the engine service died.");
                log("INTERRUPTED: the engine service stopped reporting (killed or crashed). Its last words are above.");
                return;
            }
            long s = (System.currentTimeMillis() - runStarted) / 1000;
            if ("mu".equals(pendingKind)) {
                // MuScriptor prints no stage lines the poller can key
                // off — creep the bar and show elapsed time honestly.
                int pct = 60 + (int) (400 * (1 - Math.exp(-s / 420.0)));
                progress.setProgress(pct);
                statusLabel.setText(String.format(Locale.US,
                        "Transcribing all instruments (MuScriptor)… %d:%02d elapsed · %d%% — safe to switch apps",
                        s / 60, s % 60, pct / 10));
                return;
            }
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
        boolean mu = false;
        try { mu = "mu".equals(readText(new File(outDir, "engine_kind.txt")).trim()); }
        catch (Exception ignored) {}
        if (mu) {
            File mid = new File(outDir, "transcription.mid");
            if (exit != 0 || !mid.exists() || mid.length() == 0) {
                progress.setProgress(0);
                progress.setVisibility(View.GONE);
                statusLabel.setText("Transcription failed — see log");
                expandLog();
                log("Transcription FAILED (exit " + exit + "). Engine's words are in the log above.");
                return;
            }
            log("Transcription finished ✓");
            loadMuResults(outDir);
            int exported = exportSongOutputs(outDir, true);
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
            return;
        }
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

    /** Show whichever results an output folder holds: the marker
     *  file decides (MuScriptor folders carry engine_kind.txt=mu;
     *  everything else is a lead-sheet result). */
    private void loadAnyResults(File outDir) {
        boolean mu = false;
        try { mu = "mu".equals(readText(new File(outDir, "engine_kind.txt")).trim()); }
        catch (Exception ignored) {}
        if (mu) loadMuResults(outDir); else loadResults(outDir);
    }

    /** MuScriptor results: a multi-track MIDI + the engine's summary
     *  (total notes, per-instrument counts). No ABC, no rendered
     *  score — Listen plays the multi-track MIDI directly. */
    private void loadMuResults(File outDir) {
        try {
            currentOutDir = outDir;
            currentAbc = null;
            muResultsActive = true;
            muListenLoaded = false;
            File mid = new File(outDir, "transcription.mid");
            int total = 0, tracks = 0;
            StringBuilder sb = new StringBuilder();
            try {
                String s = readText(new File(outDir, "transcription.mid.summary"));
                for (String line : s.split("\n")) {
                    String t = line.trim();
                    if (t.startsWith("total ")) {
                        total = Integer.parseInt(t.substring(6).trim());
                    } else if (t.startsWith("track ")) {
                        String[] p = t.split(" ");
                        if (p.length >= 5) {
                            tracks++;
                            StringBuilder lab = new StringBuilder();
                            for (int i = 3; i < p.length - 1; i++) {
                                if (lab.length() > 0) lab.append(' ');
                                lab.append(p[i]);
                            }
                            sb.append("• ").append(lab.toString().replace('_', ' '))
                              .append(" — ").append(p[p.length - 1]).append(" notes\n");
                        }
                    }
                }
            } catch (Exception ignored) {}
            setChip(chipBpm, "TRACKS", "" + tracks);
            setChip(chipKey, "NOTES", "" + total);
            setChip(chipMeter, "ENGINE", "MuScriptor");
            abcView.setText("Multi-instrument transcription (MuScriptor)\n"
                    + total + " notes in " + tracks + " track(s):\n\n" + sb
                    + "\nThe multi-track MIDI is saved to Downloads and plays with Listen.");
            abcView.setTextColor(TEXT);
            if (scoreScroll != null) scoreScroll.setVisibility(View.GONE);
            scorePlaceholder.setVisibility(View.VISIBLE);
            scorePlaceholder.setText("Multi-instrument mode produces MIDI tracks, not a lead-sheet score. Switch the engine to Lead sheet for a rendered score.");
            boolean hasMid = mid.exists() && mid.length() > 0;
            listenBtn.setEnabled(hasMid);
            midiBtn.setEnabled(hasMid);
            pdfBtn.setEnabled(false);
            instrBtn.setEnabled(false);
            voiceDownBtn.setEnabled(false);
            voiceUpBtn.setEnabled(false);
            exportBtn.setEnabled(true);
            copyAbcBtn.setEnabled(false);
        } catch (Exception e) {
            log("Could not load MuScriptor results: " + e.getMessage());
        }
    }

    private void loadResults(File outDir) {
        try {
            File abcFile = new File(outDir, "score.abc");
            currentAbc = readText(abcFile);
            currentOutDir = outDir;
            muResultsActive = false;
            muListenLoaded = false;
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
            // score panel
            transpose = 0;
            instrumental = false;
            lastGenTranspose = Integer.MIN_VALUE;
            refreshVoiceToggles();
            setToggle(instrBtn, false);
            scoreView.setScore(currentAbc, mode == MODE_FULL);
            boolean has = scoreView.hasScore();
            if (scoreScroll != null) scoreScroll.setVisibility(mode != MODE_NONE && has ? View.VISIBLE : View.GONE);
            scorePlaceholder.setVisibility(mode != MODE_NONE && has ? View.GONE : View.VISIBLE);
            if (!has) scorePlaceholder.setText("The engine produced a score, but no notes could be drawn from it — the raw ABC is in RESULTS below.");
            listenBtn.setEnabled(has);
            midiBtn.setEnabled(ok);
            pdfBtn.setEnabled(has);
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
            JSONArray next = new JSONArray();
            next.put(e);
            for (int i = 0; i < arr.length() && next.length() < 50; i++) {
                JSONObject old = arr.getJSONObject(i);
                if (!old.optString("out").equals(outDir.getAbsolutePath())) next.put(old);
            }
            writeText(historyFile, next.toString(2));
        } catch (Exception ignored) {}
    }

    private void refreshLibrary() {
        libraryList.removeAllViews();
        JSONArray arr = readHistory();
        if (arr.length() == 0) {
            libraryList.addView(label("No transcriptions yet.", 12, MUTED, false));
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            final JSONObject e = arr.optJSONObject(i);
            if (e == null) continue;
            String text = e.optString("song") + "\n" + e.optString("date")
                    + " · BPM " + e.optString("bpm") + " · " + e.optString("key");
            Button b = button(text, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, dp(6));
            b.setLayoutParams(lp);
            b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    File out = new File(e.optString("out"));
                    File audio = new File(e.optString("audio"));
                    if (audio.exists()) setSong(audio, e.optString("song"));
                    if (out.exists()) {
                        stopScorePlayer();
                        loadAnyResults(out);
                        log("Loaded previous results: " + e.optString("song"));
                    } else {
                        log("Output folder for that entry is gone.");
                    }
                }
            });
            libraryList.addView(b);
        }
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
