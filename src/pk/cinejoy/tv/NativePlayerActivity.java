package pk.cinejoy.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NativePlayerActivity extends Activity {

    public static final String EXTRA_STREAM_URL = "stream_url";
    public static final String EXTRA_PAGE_URL = "page_url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_REFERER = "referer";
    public static final String EXTRA_WATCHED_POS_SEC = "watched_pos_sec";
    public static final String EXTRA_WATCHED_DUR_SEC = "watched_dur_sec";

    private static final String TAG = "CineJoyPlayer";
    private static final String PROGRESS_PREFS = "cinejoy_watch_progress";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final String KEY_PREF_QUALITY = "pref_video_quality_max_h";
    private static final String KEY_UI_LANG = "ui_lang";
    private static final String KEY_SUB_FONT = "sub_font";       // 0=Cinejoy, 1=Netflix, 2=Montserrat
    private static final String KEY_SUB_SIZE = "sub_size_pct";   // 70..160, default 100
    private static final String KEY_SUB_COLOR = "sub_color_idx"; // 0=White, 1=Yellow, 2=Cyan, 3=Magenta
    private static final String KEY_SUB_BG = "sub_bg_on";        // true/false
    private static final int[] SUB_COLORS = new int[]{
            Color.WHITE,
            Color.parseColor("#FFF000"),
            Color.parseColor("#00F0FF"),
            Color.parseColor("#FF00FF")
    };

    private ExoPlayer player;
    private DefaultTrackSelector trackSelector;
    private DefaultHttpDataSource.Factory httpFactory;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private ProgressBar loadingSpinner;
    private TextView subtitleView;
    private TextView seekHudView;
    private LinearLayout hudContainer;
    private TextView titleView;
    private TextView elapsedTimeView;
    private TextView totalTimeView;
    private SeekBar seekBar;

    private Button btnBackTop;
    private Button btnRewind;
    private Button btnPlayPause;
    private Button btnForward;
    private Button btnSubtitle;
    private Button btnAudio;
    private Button btnSyncSub;
    private Button btnSubStyle;
    private Button btnQuality;
    private Button btnAspect;
    private Button btnNextEp;
    private Button btnLockScreen;
    private Button btnUnlockOverlay;

    // Unified CineJoy-style Modal Overlay (used for Subtitle, Audio, Sync, Gaya Sub, Kualitas)
    private FrameLayout modalOverlay;
    private LinearLayout modalCard;
    private TextView modalTitleView;
    private LinearLayout modalContentContainer;
    private Button modalReturnFocusTarget = null;

    private String streamUrl = "";
    private String pageUrl = "";
    private String videoTitle = "CineJoy TV";
    private String refererUrl = "https://cinejoy.pk/";
    private String mediaProgressKey = "";
    private int progressTickCounter = 0;

    private int videoWidth = 16;
    private int videoHeight = 9;
    private boolean userSeeking = false;
    private boolean hudVisible = true;
    private boolean zoomFillMode = false;
    private boolean isEnglishUi = false;
    private boolean isTvMode = false;
    private boolean screenLocked = false;
    private int streamRetryCount = 0;
    private String nextEpisodeUrl = null;
    private final Runnable autoNextEpRunnable = new Runnable() {
        @Override
        public void run() {
            if (nextEpisodeUrl != null && !isFinishing()) {
                finishWithNextEpisode();
            }
        }
    };
    private int selectedMaxHeight = Integer.MAX_VALUE;
    private long lastBackPressTime = 0L;

    private int subFontIdx = 0;
    private int subSizePct = 100;
    private int subColorIdx = 0;
    private boolean subBgEnabled = true;

    private static class AudioTrackOption {
        Tracks.Group group;
        int trackIndex;
        String label;
        boolean selected;
    }

    private final List<AudioTrackOption> availableAudioTracks = new ArrayList<AudioTrackOption>();

    private static class CueEntry {
        long startMs;
        long endMs;
        String text;
    }

    private static class SubtitleCandidate {
        String lang; // "id" or "en"
        String url;
        String display;
        String voteRef;
        int upVotes;
        int downVotes;
        int releaseScore;
    }

    private final List<SubtitleCandidate> manualSubtitles = new ArrayList<SubtitleCandidate>();
    private final AtomicInteger subtitleLoadSeq = new AtomicInteger(0);
    private volatile List<CueEntry> activeCues = null;
    private volatile String activeSubUrl = null;
    private volatile long subtitleOffsetMs = 0L;
    private int lastCueIndex = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideHudRunnable = new Runnable() {
        @Override
        public void run() {
            if (player != null && player.isPlaying()
                    && (modalOverlay == null || modalOverlay.getVisibility() != View.VISIBLE)) {
                setHudVisible(false);
            }
        }
    };
    private final Runnable hideSeekHudRunnable = new Runnable() {
        @Override
        public void run() {
            if (seekHudView != null) seekHudView.setVisibility(View.GONE);
        }
    };
    private final Runnable uiTicker = new Runnable() {
        @Override
        public void run() {
            updateSubtitleCue();
            progressTickCounter++;
            if (progressTickCounter % 2 == 0) {
                updateProgressUi();
            }
            if (progressTickCounter >= 20) {
                progressTickCounter = 0;
                if (player != null && player.isPlaying()) {
                    saveWatchProgress();
                }
            }
            handler.postDelayed(this, 250);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyFullscreenUi();

        Intent intent = getIntent();
        streamUrl = intent.getStringExtra(EXTRA_STREAM_URL);
        pageUrl = intent.getStringExtra(EXTRA_PAGE_URL);
        String t = intent.getStringExtra(EXTRA_TITLE);
        String ref = intent.getStringExtra(EXTRA_REFERER);
        if (t != null && t.trim().length() > 0) {
            videoTitle = t.replace(" - Cinejoy", "").replace(" | Cinejoy", "").trim();
        }
        if (ref != null && ref.trim().length() > 0) {
            refererUrl = ref;
        }
        if (streamUrl == null || streamUrl.trim().length() == 0) {
            Toast.makeText(this, t("URL stream tidak tersedia", "Stream URL unavailable"), Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        mediaProgressKey = computeProgressKey();
        isTvMode = intent.getBooleanExtra("is_tv_mode", false);
        nextEpisodeUrl = computeNextEpisodeUrl(pageUrl);
        isEnglishUi = "en".equals(getSharedPreferences("cinejoy_prefs", MODE_PRIVATE).getString(KEY_UI_LANG, "id"));
        subtitleOffsetMs = loadSubtitleOffset();
        selectedMaxHeight = getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE).getInt(KEY_PREF_QUALITY, Integer.MAX_VALUE);
        loadSubtitleStylePrefs();

        buildUi();
        buildModalOverlay();
        applySubtitleStyle();
        updateSyncButtonLabel();
        updateQualityButtonLabel();
        initPlayer();
        fetchSubtitleCandidatesAsync();
        handler.post(uiTicker);
    }

    private void applyFullscreenUi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);
        if (isTvMode) {
            rootLayout.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setHudVisible(!hudVisible);
                }
            });
        } else {
            attachPhoneGestureListener(rootLayout, d);
        }
        setContentView(rootLayout);

        // 1. Direct hardware SurfaceView
        surfaceView = new SurfaceView(this);
        FrameLayout.LayoutParams svParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        svParams.gravity = Gravity.CENTER;
        surfaceView.setLayoutParams(svParams);
        rootLayout.addView(surfaceView);

        // 2. Subtitle text view
        subtitleView = new TextView(this);
        subtitleView.setTextColor(Color.WHITE);
        subtitleView.setTextSize(22f);
        subtitleView.setTypeface(Typeface.DEFAULT_BOLD);
        subtitleView.setGravity(Gravity.CENTER);
        subtitleView.setShadowLayer(7f, 0f, 2.5f, Color.BLACK);
        subtitleView.setVisibility(View.GONE);
        FrameLayout.LayoutParams subParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        subParams.bottomMargin = (int) (108 * d);
        subParams.leftMargin = (int) (44 * d);
        subParams.rightMargin = (int) (44 * d);
        subtitleView.setLayoutParams(subParams);
        rootLayout.addView(subtitleView);

        // 3. Center loading spinner (CineJoy lime-green)
        loadingSpinner = new ProgressBar(this);
        loadingSpinner.setIndeterminateTintList(ColorStateList.valueOf(Color.parseColor("#95FF50")));
        FrameLayout.LayoutParams loadParams = new FrameLayout.LayoutParams((int) (44 * d), (int) (44 * d));
        loadParams.gravity = Gravity.CENTER;
        loadingSpinner.setLayoutParams(loadParams);
        rootLayout.addView(loadingSpinner);

        // 4. Upper-center Seek / Aspect feedback pill
        seekHudView = new TextView(this);
        seekHudView.setTextColor(Color.WHITE);
        seekHudView.setTextSize(17f);
        seekHudView.setTypeface(Typeface.DEFAULT_BOLD);
        seekHudView.setPadding((int) (20 * d), (int) (8 * d), (int) (20 * d), (int) (8 * d));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(Color.parseColor("#CC121612"));
        pillBg.setCornerRadius(22 * d);
        pillBg.setStroke((int) (1.2f * d), Color.parseColor("#8895FF50"));
        seekHudView.setBackground(pillBg);
        seekHudView.setVisibility(View.GONE);
        FrameLayout.LayoutParams shParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        shParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        shParams.topMargin = (int) (68 * d);
        seekHudView.setLayoutParams(shParams);
        rootLayout.addView(seekHudView);

        // 5. CineJoy-style Floating Minimalist Overlay HUD
        hudContainer = new LinearLayout(this);
        hudContainer.setOrientation(LinearLayout.VERTICAL);
        hudContainer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Top Bar: Borderless white <- on left + horizontally centered title
        FrameLayout topBar = new FrameLayout(this);
        GradientDrawable topGrad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#CC000000"), Color.parseColor("#00000000")});
        topBar.setBackground(topGrad);
        topBar.setPadding((int) (28 * d), (int) (18 * d), (int) (28 * d), (int) (26 * d));

        btnBackTop = createBorderlessIconButton("←", 38, 22f, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishWithWatchResult();
            }
        });
        btnBackTop.setId(View.generateViewId());
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams((int) (42 * d), (int) (38 * d));
        backLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        btnBackTop.setLayoutParams(backLp);
        topBar.addView(btnBackTop);

        titleView = new TextView(this);
        titleView.setText(videoTitle);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(17f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setGravity(Gravity.CENTER);
        titleView.setShadowLayer(4f, 0f, 1.5f, Color.BLACK);
        FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.gravity = Gravity.CENTER;
        titleLp.leftMargin = (int) (56 * d);
        titleLp.rightMargin = (int) (56 * d);
        titleView.setLayoutParams(titleLp);
        topBar.addView(titleView);

        if (!isTvMode) {
            btnLockScreen = createBorderlessIconButton("", 38, 18f, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setScreenLocked(true);
                }
            });
            btnLockScreen.setBackground(createMonochromeLockDrawable(false, d));
            FrameLayout.LayoutParams lockLp = new FrameLayout.LayoutParams((int) (36 * d), (int) (36 * d));
            lockLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            btnLockScreen.setLayoutParams(lockLp);
            topBar.addView(btnLockScreen);
        }

        hudContainer.addView(topBar);

        // Center Borderless Transport Controls (↺ 10   |   ❚❚   |   10 ↻)
        LinearLayout centerRow = new LinearLayout(this);
        centerRow.setOrientation(LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER);
        centerRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        btnRewind = createBorderlessIconButton("↺ 10", 64, 17f, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                seekBy(-10000L);
            }
        });
        centerRow.addView(btnRewind);

        btnPlayPause = createBorderlessIconButton("❚❚", 72, 28f, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayPause();
            }
        });
        btnPlayPause.setId(View.generateViewId());
        LinearLayout.LayoutParams ppLp = (LinearLayout.LayoutParams) btnPlayPause.getLayoutParams();
        ppLp.leftMargin = (int) (34 * d);
        ppLp.rightMargin = (int) (34 * d);
        btnPlayPause.setLayoutParams(ppLp);
        centerRow.addView(btnPlayPause);

        btnForward = createBorderlessIconButton("10 ↻", 64, 17f, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                seekBy(10000L);
            }
        });
        centerRow.addView(btnForward);

        hudContainer.addView(centerRow);

        // Bottom Scrim + Thin White Progress Bar + Centered Action Row
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable botGrad = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.parseColor("#E6000000"), Color.parseColor("#88000000"), Color.parseColor("#00000000")});
        bottomBar.setBackground(botGrad);
        bottomBar.setPadding((int) (32 * d), (int) (20 * d), (int) (32 * d), (int) (16 * d));

        // Timestamps row (elapsed left, total right)
        FrameLayout timeRow = new FrameLayout(this);
        elapsedTimeView = new TextView(this);
        elapsedTimeView.setText("0:00");
        elapsedTimeView.setTextColor(Color.WHITE);
        elapsedTimeView.setTextSize(12f);
        elapsedTimeView.setTypeface(Typeface.MONOSPACE);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.START;
        elapsedTimeView.setLayoutParams(elp);
        timeRow.addView(elapsedTimeView);

        totalTimeView = new TextView(this);
        totalTimeView.setText("0:00");
        totalTimeView.setTextColor(Color.parseColor("#B3FFFFFF"));
        totalTimeView.setTextSize(12f);
        totalTimeView.setTypeface(Typeface.MONOSPACE);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.END;
        totalTimeView.setLayoutParams(tlp);
        timeRow.addView(totalTimeView);
        bottomBar.addView(timeRow);

        // Rounded CineJoy SeekBar (#95FF50 progress + buffer + white thumb)
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setFocusable(false);
        seekBar.setSplitTrack(false);
        seekBar.setPadding((int) (8 * d), 0, (int) (8 * d), 0);
        styleCinejoySeekBar(seekBar, d);
        seekBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (30 * d)));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && player != null && player.getDuration() > 0) {
                    long target = (player.getDuration() * progress) / 1000L;
                    elapsedTimeView.setText(formatTime(target));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                userSeeking = true;
                scheduleHideHud();
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                if (player != null && player.getDuration() > 0) {
                    long target = (player.getDuration() * sb.getProgress()) / 1000L;
                    player.seekTo(target);
                    lastCueIndex = 0;
                }
                scheduleHideHud();
            }
        });
        bottomBar.addView(seekBar);

        // Centered borderless bottom action row wrapped in HorizontalScrollView to prevent clipping on narrow/720p screens
        HorizontalScrollView btnRowScroll = new HorizontalScrollView(this);
        btnRowScroll.setHorizontalScrollBarEnabled(false);
        btnRowScroll.setFillViewport(true);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollParams.topMargin = (int) (6 * d);
        btnRowScroll.setLayoutParams(scrollParams);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        btnRow.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        btnSubtitle = createCinejoyActionButton(t("Subtitle", "Subtitles"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSubtitleOverlay();
            }
        });
        btnSubtitle.setId(View.generateViewId());
        btnRow.addView(btnSubtitle);

        btnAudio = createCinejoyActionButton("Audio", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAudioPicker();
            }
        });
        btnAudio.setId(View.generateViewId());
        btnAudio.setVisibility(View.GONE);
        btnRow.addView(btnAudio);

        btnSyncSub = createCinejoyActionButton("Sync", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSubtitleSyncDialog();
            }
        });
        btnSyncSub.setId(View.generateViewId());
        btnRow.addView(btnSyncSub);

        btnSubStyle = createCinejoyActionButton(t("Gaya Sub", "Sub Style"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSubtitleStyleDialog();
            }
        });
        btnSubStyle.setId(View.generateViewId());
        btnRow.addView(btnSubStyle);

        btnQuality = createCinejoyActionButton(t("Kualitas: Auto", "Quality: Auto"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showQualityPicker();
            }
        });
        btnQuality.setId(View.generateViewId());
        btnRow.addView(btnQuality);

        btnAspect = createCinejoyActionButton(t("Aspek: Fit", "Aspect: Fit"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zoomFillMode = !zoomFillMode;
                btnAspect.setText(zoomFillMode ? t("Aspek: Penuh", "Aspect: Fill") : t("Aspek: Fit", "Aspect: Fit"));
                adjustSurfaceAspectRatio();
                showSeekHud(zoomFillMode ? t("Layar Penuh (Zoom)", "Full Screen (Fill)") : t("Rasio Asli (Fit)", "Original Ratio (Fit)"));
            }
        });
        btnAspect.setId(View.generateViewId());
        btnRow.addView(btnAspect);

        if (nextEpisodeUrl != null) {
            btnNextEp = createCinejoyActionButton(t("Ep Berikutnya →", "Next Ep →"), new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finishWithNextEpisode();
                }
            });
            btnNextEp.setId(View.generateViewId());
            btnRow.addView(btnNextEp);
        }

        // Lock clean Up/Down D-Pad focus routing between top back, center transport, and bottom action row
        int backId = btnBackTop.getId();
        int ppId = btnPlayPause.getId();
        int subId = btnSubtitle.getId();
        btnBackTop.setNextFocusDownId(ppId);
        btnPlayPause.setNextFocusUpId(backId);
        btnRewind.setNextFocusUpId(backId);
        btnForward.setNextFocusUpId(backId);
        btnPlayPause.setNextFocusDownId(subId);
        btnRewind.setNextFocusDownId(subId);
        btnForward.setNextFocusDownId(subId);
        btnSubtitle.setNextFocusUpId(ppId);
        btnAudio.setNextFocusUpId(ppId);
        btnSyncSub.setNextFocusUpId(ppId);
        btnSubStyle.setNextFocusUpId(ppId);
        btnQuality.setNextFocusUpId(ppId);
        btnAspect.setNextFocusUpId(ppId);
        if (btnNextEp != null) {
            btnNextEp.setNextFocusUpId(ppId);
        }

        btnRowScroll.addView(btnRow);
        bottomBar.addView(btnRowScroll);
        hudContainer.addView(bottomBar);
        rootLayout.addView(hudContainer);

        if (!isTvMode) {
            btnUnlockOverlay = new Button(this);
            btnUnlockOverlay.setText(t("Layar Terkunci  •  Buka", "Screen Locked  •  Unlock"));
            btnUnlockOverlay.setAllCaps(false);
            btnUnlockOverlay.setTextColor(Color.parseColor("#95FF50"));
            btnUnlockOverlay.setTextSize(13f);
            btnUnlockOverlay.setIncludeFontPadding(true);
            btnUnlockOverlay.setMinHeight(0);
            btnUnlockOverlay.setMinimumHeight(0);
            btnUnlockOverlay.setPadding((int) (16 * d), (int) (8 * d), (int) (16 * d), (int) (8 * d));
            GradientDrawable ulBg = new GradientDrawable();
            ulBg.setColor(Color.parseColor("#CC121612"));
            ulBg.setCornerRadius(20 * d);
            ulBg.setStroke((int) (1.2f * d), Color.parseColor("#95FF50"));
            btnUnlockOverlay.setBackground(ulBg);
            FrameLayout.LayoutParams ulLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ulLp.gravity = Gravity.TOP | Gravity.END;
            ulLp.topMargin = (int) (20 * d);
            ulLp.rightMargin = (int) (20 * d);
            btnUnlockOverlay.setLayoutParams(ulLp);
            btnUnlockOverlay.setVisibility(View.GONE);
            btnUnlockOverlay.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setScreenLocked(false);
                }
            });
            rootLayout.addView(btnUnlockOverlay);
        }
    }

    private android.graphics.drawable.Drawable createMonochromeLockDrawable(final boolean locked, final float d) {
        return new android.graphics.drawable.Drawable() {
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override
            public void draw(android.graphics.Canvas canvas) {
                android.graphics.Rect b = getBounds();
                float cx = b.exactCenterX();
                float cy = b.exactCenterY();
                paint.setColor(Color.WHITE);
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeWidth(1.8f * d);
                paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                // Lock body
                float bw = 13f * d;
                float bh = 10f * d;
                android.graphics.RectF body = new android.graphics.RectF(cx - bw / 2f, cy - 1f * d, cx + bw / 2f, cy - 1f * d + bh);
                canvas.drawRoundRect(body, 2.2f * d, 2.2f * d, paint);
                // Shackle (open if unlocked, closed if locked)
                float sw = 8f * d;
                android.graphics.RectF arc = new android.graphics.RectF(cx - sw / 2f, cy - 8.5f * d, cx + sw / 2f, cy + 1f * d);
                canvas.drawArc(arc, 180f, locked ? 180f : 135f, false, paint);
                if (locked) {
                    canvas.drawLine(cx + sw / 2f, cy - 3.7f * d, cx + sw / 2f, cy - 1f * d, paint);
                }
                canvas.drawLine(cx - sw / 2f, cy - 3.7f * d, cx - sw / 2f, cy - 1f * d, paint);
            }
            @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
            @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
    }

    private void styleCinejoySeekBar(SeekBar sb, float d) {
        int trackH = Math.max(4, (int) (4 * d));
        float radius = trackH / 2f;

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#55FFFFFF"));
        bg.setCornerRadius(radius);

        GradientDrawable sec = new GradientDrawable();
        sec.setColor(Color.parseColor("#88FFFFFF"));
        sec.setCornerRadius(radius);
        ClipDrawable secClip = new ClipDrawable(sec, Gravity.START, ClipDrawable.HORIZONTAL);

        GradientDrawable prog = new GradientDrawable();
        prog.setColor(Color.parseColor("#95FF50"));
        prog.setCornerRadius(radius);
        ClipDrawable progClip = new ClipDrawable(prog, Gravity.START, ClipDrawable.HORIZONTAL);

        LayerDrawable ld = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                bg, secClip, progClip
        });
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.secondaryProgress);
        ld.setId(2, android.R.id.progress);
        for (int i = 0; i < 3; i++) {
            ld.setLayerHeight(i, trackH);
            ld.setLayerGravity(i, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL);
        }
        sb.setProgressDrawable(ld);

        int thumbSize = (int) (14 * d);
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(Color.WHITE);
        thumb.setStroke((int) (2f * d), Color.parseColor("#95FF50"));
        thumb.setSize(thumbSize, thumbSize);
        sb.setThumb(thumb);
        sb.setThumbOffset(thumbSize / 2);
    }

    private Button createBorderlessIconButton(String text, int minWidthDp, float textSp, View.OnClickListener listener) {
        final float d = getResources().getDisplayMetrics().density;
        final Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(textSp);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding((int) (8 * d), 0, (int) (8 * d), 0);
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(false);
        btn.setStateListAnimator(null);

        final GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(Color.TRANSPARENT);
        normalBg.setCornerRadius(10 * d);

        final GradientDrawable focusBg = new GradientDrawable();
        focusBg.setColor(Color.parseColor("#3395FF50"));
        focusBg.setCornerRadius(10 * d);
        focusBg.setStroke((int) (2f * d), Color.parseColor("#95FF50"));

        btn.setBackground(normalBg);
        btn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                btn.setBackground(hasFocus ? focusBg : normalBg);
                btn.setTextColor(hasFocus ? Color.parseColor("#95FF50") : Color.WHITE);
                if (hasFocus) scheduleHideHud();
            }
        });

        btn.setLayoutParams(new LinearLayout.LayoutParams((int) (minWidthDp * d), (int) (54 * d)));
        btn.setOnClickListener(listener);
        return btn;
    }

    private Button createCinejoyActionButton(String text, View.OnClickListener listener) {
        final float d = getResources().getDisplayMetrics().density;
        final Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(Color.parseColor("#E8ECE8"));
        btn.setTextSize(12.5f);
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(false);
        btn.setStateListAnimator(null);
        btn.setPadding((int) (14 * d), 0, (int) (14 * d), 0);

        final GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(Color.TRANSPARENT);
        normalBg.setCornerRadius(8 * d);

        final GradientDrawable focusBg = new GradientDrawable();
        focusBg.setColor(Color.parseColor("#3395FF50"));
        focusBg.setCornerRadius(8 * d);
        focusBg.setStroke((int) (2f * d), Color.parseColor("#95FF50"));

        btn.setBackground(normalBg);
        btn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                btn.setBackground(hasFocus ? focusBg : normalBg);
                btn.setTextColor(hasFocus ? Color.parseColor("#95FF50") : Color.parseColor("#E8ECE8"));
                if (hasFocus) scheduleHideHud();
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (int) (34 * d));
        lp.leftMargin = (int) (4 * d);
        lp.rightMargin = (int) (4 * d);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        return btn;
    }

    // ==================== UNIFIED CINEJOY MODAL OVERLAY (SUBTITLE, AUDIO, SYNC, STYLE, QUALITY) ====================

    private void buildModalOverlay() {
        float d = getResources().getDisplayMetrics().density;

        modalOverlay = new FrameLayout(this);
        modalOverlay.setBackgroundColor(Color.parseColor("#99000000"));
        modalOverlay.setVisibility(View.GONE);
        modalOverlay.setClickable(true);
        modalOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        modalOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeModalOverlay();
            }
        });

        modalCard = new LinearLayout(this);
        modalCard.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * d);
        modalCard.setPadding(pad, pad, pad, pad);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#F2121612"));
        cardBg.setCornerRadius(12 * d);
        cardBg.setStroke((int) (1.5f * d), Color.parseColor("#8895FF50"));
        modalCard.setBackground(cardBg);
        modalCard.setClickable(true);

        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int cardW = Math.min((int) (540 * d), (int) (dm.widthPixels * 0.90f));
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER;
        modalCard.setLayoutParams(cardLp);

        FrameLayout header = new FrameLayout(this);
        modalTitleView = new TextView(this);
        modalTitleView.setTextColor(Color.parseColor("#95FF50"));
        modalTitleView.setTextSize(17f);
        modalTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        modalTitleView.setLayoutParams(tl);
        header.addView(modalTitleView);

        Button btnClose = createCinejoyActionButton(t("Tutup", "Close"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeModalOverlay();
            }
        });
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (int) (32 * d));
        cl.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        btnClose.setLayoutParams(cl);
        header.addView(btnClose);

        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = (int) (10 * d);
        header.setLayoutParams(hp);
        modalCard.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        modalContentContainer = new LinearLayout(this);
        modalContentContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(modalContentContainer);
        modalCard.addView(scroll);

        modalOverlay.addView(modalCard);
        rootLayout.addView(modalOverlay);
    }

    private void showCinejoyModal(String title, boolean lightDim, int fixedHeightDp, Button returnFocusTo, View initialFocusView) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float d = dm.density;
        handler.removeCallbacks(hideHudRunnable);
        handler.removeCallbacks(autoNextEpRunnable);
        modalTitleView.setText(title);
        modalReturnFocusTarget = returnFocusTo;
        modalOverlay.setBackgroundColor(Color.parseColor(lightDim ? "#44000000" : "#99000000"));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) modalCard.getLayoutParams();
        lp.width = Math.min((int) (540 * d), (int) (dm.widthPixels * 0.90f));
        lp.height = (fixedHeightDp > 0)
                ? Math.min((int) (fixedHeightDp * d), (int) (dm.heightPixels * 0.84f))
                : ViewGroup.LayoutParams.WRAP_CONTENT;
        modalCard.setLayoutParams(lp);
        modalOverlay.setVisibility(View.VISIBLE);
        if (initialFocusView != null) {
            initialFocusView.requestFocus();
        }
    }

    private void closeModalOverlay() {
        if (modalOverlay != null) {
            modalOverlay.setVisibility(View.GONE);
        }
        if (hudVisible && modalReturnFocusTarget != null) {
            modalReturnFocusTarget.requestFocus();
            scheduleHideHud();
        }
    }

    private String t(String id, String en) {
        return isEnglishUi ? en : id;
    }

    private void openSubtitleOverlay() {
        if (manualSubtitles.isEmpty()) {
            Toast.makeText(this, t("Subtitle Indonesia/English belum tersedia", "Indonesian/English subtitles not available yet"), Toast.LENGTH_SHORT).show();
            return;
        }
        modalContentContainer.removeAllViews();

        modalContentContainer.addView(createSubtitleRowView(
                null, t("Matikan Subtitle (Off)", "Turn Off Subtitles (Off)"), -1, -1, (activeSubUrl == null),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        activeCues = null;
                        activeSubUrl = null;
                        subtitleOffsetMs = 0L;
                        getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE).edit()
                                .putString("suburl_" + mediaProgressKey, "OFF")
                                .remove("sublang_" + mediaProgressKey)
                                .apply();
                        updateSyncButtonLabel();
                        lastCueIndex = 0;
                        subtitleView.setVisibility(View.GONE);
                        btnSubtitle.setText(t("Subtitle", "Subtitles") + " (" + manualSubtitles.size() + ")");
                        closeModalOverlay();
                        Toast.makeText(NativePlayerActivity.this, t("Subtitle dimatikan", "Subtitles turned off"), Toast.LENGTH_SHORT).show();
                    }
                }));

        for (final SubtitleCandidate c : manualSubtitles) {
            boolean isActive = c.url.equals(activeSubUrl);
            String name = (c.display != null && c.display.length() > 0)
                    ? c.display
                    : ("Subtitle " + c.lang.toUpperCase(Locale.US));
            if (isActive) name = "* " + name;

            modalContentContainer.addView(createSubtitleRowView(
                    c.lang, name, c.upVotes, c.downVotes, isActive,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            closeModalOverlay();
                            loadManualSubtitleAsync(c, false);
                        }
                    }));
        }

        View focusTarget = modalContentContainer.getChildAt(Math.min(1, modalContentContainer.getChildCount() - 1));
        showCinejoyModal(t("Pilih Subtitle", "Select Subtitle"), false, 340, btnSubtitle, focusTarget);
    }

    private View createSubtitleRowView(String langCode, String label, int upVotes, int downVotes, boolean isActive, View.OnClickListener listener) {
        final float d = getResources().getDisplayMetrics().density;
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setFocusableInTouchMode(false);
        row.setClickable(true);
        int ph = (int) (12 * d);
        int pv = (int) (10 * d);
        row.setPadding(ph, pv, ph, pv);

        final GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(Color.parseColor(isActive ? "#263626" : "#1D221D"));
        normalBg.setCornerRadius(8 * d);

        final GradientDrawable focusBg = new GradientDrawable();
        focusBg.setColor(Color.parseColor("#3395FF50"));
        focusBg.setCornerRadius(8 * d);
        focusBg.setStroke((int) (2f * d), Color.parseColor("#95FF50"));

        row.setBackground(normalBg);

        if (langCode != null) {
            FlagIconView flag = new FlagIconView(this, "id".equals(langCode));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams((int) (24 * d), (int) (16 * d));
            flp.rightMargin = (int) (10 * d);
            flag.setLayoutParams(flp);
            row.addView(flag);
        }

        final TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(isActive ? Color.parseColor("#95FF50") : Color.WHITE);
        tv.setTextSize(13f);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tv);

        if (upVotes >= 0) {
            TextView tvUp = new TextView(this);
            tvUp.setText("▲ " + upVotes);
            tvUp.setTextColor(Color.parseColor("#95FF50"));
            tvUp.setTextSize(12f);
            tvUp.setTypeface(Typeface.DEFAULT_BOLD);
            tvUp.setPadding((int) (8 * d), 0, (int) (8 * d), 0);
            row.addView(tvUp);

            TextView tvDown = new TextView(this);
            tvDown.setText("▼ " + downVotes);
            tvDown.setTextColor(Color.parseColor("#FF6B6B"));
            tvDown.setTextSize(12f);
            tvDown.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(tvDown);
        }

        row.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                row.setBackground(hasFocus ? focusBg : normalBg);
            }
        });
        row.setOnClickListener(listener);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = (int) (6 * d);
        row.setLayoutParams(lp);
        return row;
    }

    // Custom crisp drawn Indonesian & UK/English flags (guaranteed colored on Android 7 TV!)
    private static class FlagIconView extends View {
        private final boolean isIndonesia;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        FlagIconView(Context ctx, boolean isIndonesia) {
            super(ctx);
            this.isIndonesia = isIndonesia;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (isIndonesia) {
                paint.setColor(Color.parseColor("#E70011"));
                canvas.drawRect(0, 0, w, h * 0.5f, paint);
                paint.setColor(Color.WHITE);
                canvas.drawRect(0, h * 0.5f, w, h, paint);
            } else {
                // UK / English Union Jack
                paint.setColor(Color.parseColor("#012169"));
                canvas.drawRect(0, 0, w, h, paint);
                // White diagonals
                paint.setColor(Color.WHITE);
                paint.setStrokeWidth(h * 0.22f);
                canvas.drawLine(0, 0, w, h, paint);
                canvas.drawLine(0, h, w, 0, paint);
                // Red diagonals
                paint.setColor(Color.parseColor("#C8102E"));
                paint.setStrokeWidth(h * 0.10f);
                canvas.drawLine(0, 0, w, h, paint);
                canvas.drawLine(0, h, w, 0, paint);
                // White cross
                paint.setColor(Color.WHITE);
                paint.setStrokeWidth(0);
                canvas.drawRect(w * 0.40f, 0, w * 0.60f, h, paint);
                canvas.drawRect(0, h * 0.35f, w, h * 0.65f, paint);
                // Red cross
                paint.setColor(Color.parseColor("#C8102E"));
                canvas.drawRect(w * 0.44f, 0, w * 0.56f, h, paint);
                canvas.drawRect(0, h * 0.41f, w, h * 0.59f, paint);
            }
        }
    }

    // ==================== PLAYER INIT, AUDIO TRACKS & SUBTITLE FETCH ====================

    private void initPlayer() {
        trackSelector = new DefaultTrackSelector(this);
        if (selectedMaxHeight == 2160) {
            trackSelector.setParameters(trackSelector.buildUponParameters()
                    .setMinVideoSize(0, 1440)
                    .setMaxVideoSize(Integer.MAX_VALUE, 2160)
                    .build());
        } else if (selectedMaxHeight != Integer.MAX_VALUE) {
            trackSelector.setParameters(trackSelector.buildUponParameters()
                    .setMaxVideoSize(Integer.MAX_VALUE, selectedMaxHeight)
                    .build());
        }

        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Referer", refererUrl);
        Uri refUri = Uri.parse(refererUrl);
        if (refUri != null && refUri.getScheme() != null && refUri.getHost() != null) {
            headers.put("Origin", refUri.getScheme() + "://" + refUri.getHost());
        }

        httpFactory = new DefaultHttpDataSource.Factory()
                .setUserAgent(DESKTOP_UA)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12000)
                .setReadTimeoutMs(15000)
                .setDefaultRequestProperties(headers);

        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15000, 28000, 1500, 3000)
                .setBackBuffer(4000, false)
                .build();

        AudioAttributes audioAttrs = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build();

        player = new ExoPlayer.Builder(this)
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttrs, true)
                .setHandleAudioBecomingNoisy(true)
                .build();
        player.setVideoSurfaceView(surfaceView);

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_BUFFERING) {
                    loadingSpinner.setVisibility(View.VISIBLE);
                } else if (state == Player.STATE_READY) {
                    streamRetryCount = 0;
                    loadingSpinner.setVisibility(View.GONE);
                    scheduleHideHud();
                } else if (state == Player.STATE_ENDED) {
                    loadingSpinner.setVisibility(View.GONE);
                    clearWatchProgress();
                    setHudVisible(true);
                    if (nextEpisodeUrl != null) {
                        showSeekHud(t("Lanjut ke episode berikutnya...", "Playing next episode..."));
                        handler.removeCallbacks(autoNextEpRunnable);
                        handler.postDelayed(autoNextEpRunnable, 2500L);
                    }
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                btnPlayPause.setText(isPlaying ? "❚❚" : "▶");
                if (isPlaying) scheduleHideHud();
            }

            @Override
            public void onTracksChanged(Tracks tracks) {
                refreshAudioTracks(tracks);
            }

            @Override
            public void onVideoSizeChanged(VideoSize videoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width;
                    videoHeight = videoSize.height;
                    adjustSurfaceAspectRatio();
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Log.e(TAG, "ExoPlayer error: " + error.getMessage(), error);
                if (streamRetryCount < 3 && player != null) {
                    streamRetryCount++;
                    final long resumePos = Math.max(0L, player.getCurrentPosition());
                    showSeekHud(t("Menyambung ulang (" + streamRetryCount + "/3)...", "Reconnecting (" + streamRetryCount + "/3)..."));
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (player == null || isFinishing()) return;
                            try {
                                if (resumePos > 0) player.seekTo(resumePos);
                                player.prepare();
                                player.setPlayWhenReady(true);
                            } catch (Exception ignored) {}
                        }
                    }, 1500L);
                    return;
                }
                Toast.makeText(NativePlayerActivity.this, t("Gagal memutar stream, coba lagi", "Playback failed, please try again"), Toast.LENGTH_SHORT).show();
                setHudVisible(true);
            }
        });

        long savedPos = loadWatchProgress();
        long startPos = 0L;
        if (savedPos > 10000L) {
            startPos = Math.max(0L, savedPos - 2000L);
            Toast.makeText(this, t("Lanjut dari ", "Resuming from ") + formatTime(savedPos), Toast.LENGTH_SHORT).show();
        }

        HlsMediaSource hlsSource = new HlsMediaSource.Factory(httpFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(new MediaItem.Builder().setUri(Uri.parse(streamUrl)).build());

        player.setMediaSource(hlsSource);
        if (startPos > 0) {
            player.seekTo(startPos);
        }
        player.prepare();
        player.setPlayWhenReady(true);
        scheduleHideHud();
    }

    private void refreshAudioTracks(Tracks tracks) {
        availableAudioTracks.clear();
        if (tracks == null) {
            btnAudio.setVisibility(View.GONE);
            return;
        }
        int counter = 1;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                androidx.media3.common.Format fmt = group.getTrackFormat(i);
                String lang = fmt.language;
                String lbl = fmt.label;
                String display;
                if (lbl != null && lbl.trim().length() > 0) {
                    display = lbl.trim();
                } else if (lang != null && lang.trim().length() > 0) {
                    display = new Locale(lang).getDisplayLanguage(Locale.US);
                } else {
                    display = "Audio " + counter;
                }
                AudioTrackOption opt = new AudioTrackOption();
                opt.group = group;
                opt.trackIndex = i;
                opt.label = display;
                opt.selected = group.isTrackSelected(i);
                availableAudioTracks.add(opt);
                counter++;
            }
        }
        btnAudio.setVisibility(availableAudioTracks.size() > 1 ? View.VISIBLE : View.GONE);
    }

    private void showAudioPicker() {
        if (availableAudioTracks.size() <= 1) {
            Toast.makeText(this, t("Hanya tersedia 1 track audio", "Only 1 audio track available"), Toast.LENGTH_SHORT).show();
            return;
        }
        modalContentContainer.removeAllViews();
        View initialFocus = null;
        for (final AudioTrackOption opt : availableAudioTracks) {
            String lbl = (opt.selected ? "* " : "") + opt.label;
            View row = createSubtitleRowView(null, lbl, -1, -1, opt.selected, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    TrackGroup tg = opt.group.getMediaTrackGroup();
                    trackSelector.setParameters(trackSelector.buildUponParameters()
                            .setOverrideForType(new TrackSelectionOverride(tg, opt.trackIndex))
                            .build());
                    closeModalOverlay();
                    Toast.makeText(NativePlayerActivity.this, "Audio: " + opt.label, Toast.LENGTH_SHORT).show();
                }
            });
            if (opt.selected || initialFocus == null) initialFocus = row;
            modalContentContainer.addView(row);
        }
        showCinejoyModal(t("Pilih Audio", "Select Audio Track"), false, 0, btnAudio, initialFocus);
    }

    private void fetchSubtitleCandidatesAsync() {
        if (pageUrl == null) return;
        final String apiUrl;
        final String votesUrl;
        Matcher mMovie = Pattern.compile("/watch/movie/(\\d+)").matcher(pageUrl);
        Matcher mTv = Pattern.compile("/watch/(?:tv|series)/(\\d+)[^/]*/(\\d+)/(\\d+)").matcher(pageUrl);
        if (mMovie.find()) {
            String id = mMovie.group(1);
            apiUrl = "https://subs2.wing.st/subtitles?type=movie&tmdb=" + id;
            votesUrl = "https://subs2.wing.st/votes/movie/" + id;
        } else if (mTv.find()) {
            String id = mTv.group(1);
            String s = mTv.group(2);
            String e = mTv.group(3);
            apiUrl = "https://subs2.wing.st/subtitles?type=tv&tmdb=" + id + "&season=" + s + "&episode=" + e;
            votesUrl = "https://subs2.wing.st/votes/tv/" + id + "/" + s + "/" + e;
        } else {
            handler.post(new Runnable() {
                @Override
                public void run() { btnSubtitle.setText(t("Subtitle: -", "Subtitles: -")); }
            });
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String json = httpGetText(apiUrl);
                    if (json == null || json.length() == 0) return;

                    JSONObject votesMap = null;
                    try {
                        String vJson = httpGetText(votesUrl, 6000, 6000);
                        if (vJson != null && vJson.length() > 0) {
                            JSONObject vRoot = new JSONObject(vJson);
                            if (vRoot.optBoolean("enabled", true)) {
                                votesMap = vRoot.optJSONObject("votes");
                            }
                        }
                    } catch (Exception ve) {
                        Log.w(TAG, "Subtitle votes fetch failed: " + ve.getMessage());
                    }

                    JSONObject root = new JSONObject(json);
                    JSONArray arr = root.optJSONArray("subtitles");
                    if (arr == null) arr = root.optJSONArray("data");
                    if (arr == null) return;

                    List<SubtitleCandidate> ids = new ArrayList<SubtitleCandidate>();
                    List<SubtitleCandidate> ens = new ArrayList<SubtitleCandidate>();

                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String url = o.optString("url", "");
                        if (url.length() == 0) continue;
                        if (url.startsWith("/")) url = "https://subs2.wing.st" + url;
                        String langRaw = o.optString("language", o.optString("lang", "")).toLowerCase(Locale.US);
                        String display = o.optString("display", o.optString("label", ""));
                        String voteRef = o.optString("voteRef", "");

                        String normLang = null;
                        if (langRaw.equals("id") || langRaw.equals("ind") || langRaw.contains("indo")) {
                            normLang = "id";
                        } else if (langRaw.equals("en") || langRaw.equals("eng") || langRaw.contains("english")) {
                            normLang = "en";
                        }
                        if (normLang == null) continue;

                        SubtitleCandidate c = new SubtitleCandidate();
                        c.lang = normLang;
                        c.url = url;
                        c.display = display;
                        c.voteRef = voteRef;
                        c.releaseScore = scoreReleaseName(display);
                        if (votesMap != null && voteRef.length() > 0) {
                            JSONObject vo = votesMap.optJSONObject(voteRef);
                            if (vo != null) {
                                c.upVotes = vo.optInt("up", 0);
                                c.downVotes = vo.optInt("down", 0);
                            }
                        }

                        if ("id".equals(normLang)) ids.add(c);
                        else ens.add(c);
                    }

                    final String prefLangSort = isEnglishUi ? "en" : "id";
                    Comparator<SubtitleCandidate> byScore = new Comparator<SubtitleCandidate>() {
                        @Override
                        public int compare(SubtitleCandidate a, SubtitleCandidate b) {
                            int netA = a.upVotes - a.downVotes;
                            int netB = b.upVotes - b.downVotes;
                            if (netA != netB) return Integer.compare(netB, netA);
                            if (a.upVotes != b.upVotes) return Integer.compare(b.upVotes, a.upVotes);
                            boolean aPref = prefLangSort.equals(a.lang);
                            boolean bPref = prefLangSort.equals(b.lang);
                            if (aPref != bPref) return aPref ? -1 : 1;
                            return Integer.compare(b.releaseScore, a.releaseScore);
                        }
                    };
                    Collections.sort(ids, byScore);
                    Collections.sort(ens, byScore);

                    final List<SubtitleCandidate> combined = new ArrayList<SubtitleCandidate>();
                    combined.addAll(ids.subList(0, Math.min(15, ids.size())));
                    combined.addAll(ens.subList(0, Math.min(15, ens.size())));
                    Collections.sort(combined, byScore);

                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            manualSubtitles.clear();
                            manualSubtitles.addAll(combined);
                            if (manualSubtitles.isEmpty()) {
                                btnSubtitle.setText(t("Subtitle: Tidak ada", "Subtitles: None"));
                            } else {
                                btnSubtitle.setText(t("Subtitle", "Subtitles") + " (" + manualSubtitles.size() + ")");
                                SharedPreferences prefs = getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE);
                                String savedUrl = prefs.getString("suburl_" + mediaProgressKey, "");
                                String savedLang = prefs.getString("sublang_" + mediaProgressKey, "id");
                                if ("OFF".equals(savedUrl)) {
                                    // User explicitly turned subtitles off for this media
                                } else if (savedUrl.length() > 0) {
                                    SubtitleCandidate match = null;
                                    for (SubtitleCandidate c : manualSubtitles) {
                                        if (savedUrl.equals(c.url)) {
                                            match = c;
                                            break;
                                        }
                                    }
                                    if (match == null) {
                                        match = new SubtitleCandidate();
                                        match.url = savedUrl;
                                        match.lang = savedLang;
                                    }
                                    loadManualSubtitleAsync(match, true);
                                } else {
                                    // Auto-load highest-voted subtitle matching preferred UI language (ID/EN)
                                    String prefLang = isEnglishUi ? "en" : "id";
                                    SubtitleCandidate autoPick = null;
                                    for (SubtitleCandidate c : manualSubtitles) {
                                        if (prefLang.equals(c.lang)) {
                                            autoPick = c;
                                            break;
                                        }
                                    }
                                    if (autoPick == null) autoPick = manualSubtitles.get(0);
                                    loadManualSubtitleAsync(autoPick, true);
                                }
                            }
                        }
                    });
                } catch (Exception e) {
                    Log.w(TAG, "Subtitle index fetch failed: " + e.getMessage());
                }
            }
        }).start();
    }

    private int scoreReleaseName(String name) {
        if (name == null) return 0;
        String u = name.toUpperCase(Locale.US);
        int score = 0;
        if (u.contains("WEB-DL") || u.contains("WEBDL")) score += 45;
        else if (u.contains("WEBRIP")) score += 40;
        else if (u.contains("BLURAY") || u.contains("BDRIP") || u.contains("BRRIP")) score += 32;
        if (u.contains("NF") || u.contains("AMZN") || u.contains("DSNP") || u.contains("ATVP")) score += 15;
        if (u.contains("1080P") || u.contains("2160P")) score += 8;
        else if (u.contains("720P")) score += 4;
        if (u.contains("HDTV") || u.contains("PDTV") || u.contains("DVDRIP") || u.contains("XVID")) score -= 30;
        if (u.contains("CAM") || u.contains("HDCAM") || u.contains("TELESYNC") || u.contains("HDTS") || u.contains("TS.")) score -= 90;
        if (u.contains("SDH") || u.contains("HI.")) score -= 5;
        return score;
    }

    private void loadManualSubtitleAsync(final SubtitleCandidate chosen, final boolean silentRestore) {
        final int seq = subtitleLoadSeq.incrementAndGet();
        if (!silentRestore) {
            Toast.makeText(this, t("Memuat subtitle...", "Loading subtitles..."), Toast.LENGTH_SHORT).show();
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                String raw = httpGetText(chosen.url);
                final List<CueEntry> parsed = (raw != null && raw.length() > 0) ? parseSrtOrVtt(raw) : null;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed() || seq != subtitleLoadSeq.get()) return;
                        if (parsed != null && !parsed.isEmpty()) {
                            activeCues = parsed;
                            activeSubUrl = chosen.url;
                            subtitleOffsetMs = loadSubtitleOffset();
                            if (mediaProgressKey != null && mediaProgressKey.length() > 0) {
                                getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE).edit()
                                        .putString("suburl_" + mediaProgressKey, chosen.url)
                                        .putString("sublang_" + mediaProgressKey, chosen.lang)
                                        .apply();
                            }
                            updateSyncButtonLabel();
                            lastCueIndex = 0;
                            String langLabel = "id".equals(chosen.lang) ? "ID" : "EN";
                            btnSubtitle.setText(t("Subtitle: ", "Subtitles: ") + langLabel);
                            if (!silentRestore) {
                                Toast.makeText(NativePlayerActivity.this, t("Subtitle aktif (", "Subtitles enabled (") + langLabel + ")", Toast.LENGTH_SHORT).show();
                            }
                        } else if (!silentRestore) {
                            Toast.makeText(NativePlayerActivity.this, t("Gagal memuat file subtitle, coba pilihan lain", "Failed to load subtitle file, try another"), Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }

    // ==================== SYNC, STYLE, QUALITY, PROGRESS & REMOTE ====================

    private void updateSyncButtonLabel() {
        if (btnSyncSub == null) return;
        double sec = subtitleOffsetMs / 1000.0;
        if (Math.abs(sec) < 0.05) {
            btnSyncSub.setText("Sync");
        } else {
            String sign = (sec > 0.001) ? "+" : "";
            btnSyncSub.setText(String.format(Locale.US, "Sync %s%.1fs", sign, sec));
        }
    }

    private void adjustSubtitleOffset(long deltaMs, TextView statusLabel) {
        subtitleOffsetMs += deltaMs;
        saveSubtitleOffset();
        lastCueIndex = 0;
        updateSyncButtonLabel();
        updateSubtitleCue();
        if (statusLabel != null) {
            statusLabel.setText(formatSyncStatus());
        }
    }

    private long loadSubtitleOffset() {
        if (mediaProgressKey == null || mediaProgressKey.length() == 0) return 0L;
        return getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE)
                .getLong("suboff_" + mediaProgressKey, 0L);
    }

    private void saveSubtitleOffset() {
        if (mediaProgressKey == null || mediaProgressKey.length() == 0) return;
        SharedPreferences prefs = getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE);
        if (subtitleOffsetMs == 0L) {
            prefs.edit().remove("suboff_" + mediaProgressKey).apply();
        } else {
            prefs.edit().putLong("suboff_" + mediaProgressKey, subtitleOffsetMs).apply();
        }
    }

    private String formatSyncStatus() {
        double sec = subtitleOffsetMs / 1000.0;
        if (Math.abs(sec) < 0.05) {
            return t("Offset: 0.0 detik (Normal)", "Offset: 0.0s (Normal)");
        } else if (sec > 0) {
            return String.format(Locale.US, t("Offset: +%.1f detik (Subtitle lebih lambat)", "Offset: +%.1fs (Subtitles delayed)"), sec);
        } else {
            return String.format(Locale.US, t("Offset: %.1f detik (Subtitle lebih cepat)", "Offset: %.1fs (Subtitles earlier)"), sec);
        }
    }

    private Button createDialogPillButton(String text, View.OnClickListener listener) {
        final float d = getResources().getDisplayMetrics().density;
        final Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(13f);
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(false);
        btn.setPadding((int) (12 * d), 0, (int) (12 * d), 0);

        final GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(Color.parseColor("#242A24"));
        normalBg.setCornerRadius(16 * d);

        final GradientDrawable focusBg = new GradientDrawable();
        focusBg.setColor(Color.parseColor("#3395FF50"));
        focusBg.setCornerRadius(16 * d);
        focusBg.setStroke((int) (2f * d), Color.parseColor("#95FF50"));

        btn.setBackground(normalBg);
        btn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                btn.setBackground(hasFocus ? focusBg : normalBg);
                btn.setTextColor(hasFocus ? Color.parseColor("#95FF50") : Color.WHITE);
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (int) (34 * d));
        lp.rightMargin = (int) (8 * d);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        return btn;
    }

    private void showSubtitleSyncDialog() {
        if (activeCues == null || activeCues.isEmpty()) {
            Toast.makeText(this, t("Pilih subtitle dulu sebelum mengatur Sync", "Select a subtitle first before adjusting Sync"), Toast.LENGTH_SHORT).show();
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        modalContentContainer.removeAllViews();

        final TextView statusTv = new TextView(this);
        statusTv.setText(formatSyncStatus());
        statusTv.setTextColor(Color.WHITE);
        statusTv.setTextSize(15f);
        statusTv.setTypeface(Typeface.DEFAULT_BOLD);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, (int) (4 * d), 0, (int) (14 * d));
        modalContentContainer.addView(statusTv);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);

        row.addView(createDialogPillButton("-2.0s", new View.OnClickListener() {
            @Override
            public void onClick(View v) { adjustSubtitleOffset(-2000L, statusTv); }
        }));
        Button btnMinusHalf = createDialogPillButton("-0.5s", new View.OnClickListener() {
            @Override
            public void onClick(View v) { adjustSubtitleOffset(-500L, statusTv); }
        });
        row.addView(btnMinusHalf);
        row.addView(createDialogPillButton("Reset", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                subtitleOffsetMs = 0L;
                adjustSubtitleOffset(0L, statusTv);
            }
        }));
        row.addView(createDialogPillButton("+0.5s", new View.OnClickListener() {
            @Override
            public void onClick(View v) { adjustSubtitleOffset(500L, statusTv); }
        }));
        row.addView(createDialogPillButton("+2.0s", new View.OnClickListener() {
            @Override
            public void onClick(View v) { adjustSubtitleOffset(2000L, statusTv); }
        }));
        modalContentContainer.addView(row);

        TextView hint = new TextView(this);
        hint.setText(t("Subtitle terlalu cepat? Tekan +0.5s / +2.0s\nSubtitle terlalu lambat? Tekan -0.5s / -2.0s",
                "Subtitles too early? Press +0.5s / +2.0s\nSubtitles too late? Press -0.5s / -2.0s"));
        hint.setTextColor(Color.parseColor("#B3FFFFFF"));
        hint.setTextSize(12f);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, (int) (14 * d), 0, (int) (4 * d));
        modalContentContainer.addView(hint);

        showCinejoyModal(t("Sync Subtitle ke Audio", "Sync Subtitles to Audio"), true, 0, btnSyncSub, btnMinusHalf);
    }

    private void loadSubtitleStylePrefs() {
        SharedPreferences p = getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE);
        subFontIdx = p.getInt(KEY_SUB_FONT, 0);
        subSizePct = p.getInt(KEY_SUB_SIZE, 100);
        subColorIdx = p.getInt(KEY_SUB_COLOR, 0);
        subBgEnabled = p.getBoolean(KEY_SUB_BG, true);
    }

    private void saveSubtitleStylePrefs() {
        getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE).edit()
                .putInt(KEY_SUB_FONT, subFontIdx)
                .putInt(KEY_SUB_SIZE, subSizePct)
                .putInt(KEY_SUB_COLOR, subColorIdx)
                .putBoolean(KEY_SUB_BG, subBgEnabled)
                .apply();
    }

    private void applySubtitleStyle() {
        if (subtitleView == null) return;
        float d = getResources().getDisplayMetrics().density;

        if (subFontIdx == 1) {
            subtitleView.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            subtitleView.setLetterSpacing(0.0f);
        } else if (subFontIdx == 2) {
            subtitleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            subtitleView.setLetterSpacing(0.06f);
        } else {
            subtitleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            subtitleView.setLetterSpacing(0.01f);
        }

        float sp = 22f * (subSizePct / 100f);
        subtitleView.setTextSize(sp);

        int idx = Math.max(0, Math.min(SUB_COLORS.length - 1, subColorIdx));
        subtitleView.setTextColor(SUB_COLORS[idx]);

        if (subBgEnabled) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#990A0D0A"));
            bg.setCornerRadius(10 * d);
            subtitleView.setBackground(bg);
            subtitleView.setPadding((int) (14 * d), (int) (6 * d), (int) (14 * d), (int) (6 * d));
            subtitleView.setShadowLayer(4f, 0f, 1.5f, Color.BLACK);
        } else {
            subtitleView.setBackground(null);
            subtitleView.setPadding(0, 0, 0, 0);
            subtitleView.setShadowLayer(8f, 0f, 2.5f, Color.BLACK);
        }
    }

    private void showSubtitleStyleDialog() {
        float d = getResources().getDisplayMetrics().density;
        modalContentContainer.removeAllViews();

        TextView lblFont = new TextView(this);
        lblFont.setText(t("Jenis Font", "Font"));
        lblFont.setTextColor(Color.parseColor("#B3FFFFFF"));
        lblFont.setTextSize(13f);
        lblFont.setTypeface(Typeface.DEFAULT_BOLD);
        modalContentContainer.addView(lblFont);

        LinearLayout fontRow = new LinearLayout(this);
        fontRow.setOrientation(LinearLayout.HORIZONTAL);
        fontRow.setPadding(0, (int) (6 * d), 0, (int) (12 * d));
        final String[] fontNames = new String[]{"Cinejoy", "Netflix", "Montserrat"};
        final Button[] fontBtns = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int fi = i;
            fontBtns[i] = createDialogPillButton(fontNames[i], new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    subFontIdx = fi;
                    saveSubtitleStylePrefs();
                    applySubtitleStyle();
                    for (int k = 0; k < 3; k++) {
                        fontBtns[k].setText((k == subFontIdx ? "* " : "") + fontNames[k]);
                    }
                }
            });
            fontBtns[i].setText((i == subFontIdx ? "* " : "") + fontNames[i]);
            fontRow.addView(fontBtns[i]);
        }
        modalContentContainer.addView(fontRow);

        final TextView lblSize = new TextView(this);
        lblSize.setText(t("Ukuran Teks: ", "Text Size: ") + subSizePct + "%");
        lblSize.setTextColor(Color.parseColor("#B3FFFFFF"));
        lblSize.setTextSize(13f);
        lblSize.setTypeface(Typeface.DEFAULT_BOLD);
        modalContentContainer.addView(lblSize);

        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setPadding(0, (int) (6 * d), 0, (int) (12 * d));
        sizeRow.addView(createDialogPillButton("-10%", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                subSizePct = Math.max(70, subSizePct - 10);
                lblSize.setText(t("Ukuran Teks: ", "Text Size: ") + subSizePct + "%");
                saveSubtitleStylePrefs();
                applySubtitleStyle();
            }
        }));
        sizeRow.addView(createDialogPillButton("100%", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                subSizePct = 100;
                lblSize.setText(t("Ukuran Teks: 100%", "Text Size: 100%"));
                saveSubtitleStylePrefs();
                applySubtitleStyle();
            }
        }));
        sizeRow.addView(createDialogPillButton("+10%", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                subSizePct = Math.min(160, subSizePct + 10);
                lblSize.setText(t("Ukuran Teks: ", "Text Size: ") + subSizePct + "%");
                saveSubtitleStylePrefs();
                applySubtitleStyle();
            }
        }));
        modalContentContainer.addView(sizeRow);

        TextView lblColor = new TextView(this);
        lblColor.setText(t("Warna Teks", "Text Color"));
        lblColor.setTextColor(Color.parseColor("#B3FFFFFF"));
        lblColor.setTextSize(13f);
        lblColor.setTypeface(Typeface.DEFAULT_BOLD);
        modalContentContainer.addView(lblColor);

        LinearLayout colorRow = new LinearLayout(this);
        colorRow.setOrientation(LinearLayout.HORIZONTAL);
        colorRow.setPadding(0, (int) (6 * d), 0, (int) (12 * d));
        final String[] colorNames = isEnglishUi
                ? new String[]{"White", "Yellow", "Cyan", "Magenta"}
                : new String[]{"Putih", "Kuning", "Cyan", "Magenta"};
        final Button[] colorBtns = new Button[4];
        for (int i = 0; i < 4; i++) {
            final int ci = i;
            colorBtns[i] = createDialogPillButton(colorNames[i], new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    subColorIdx = ci;
                    saveSubtitleStylePrefs();
                    applySubtitleStyle();
                    for (int k = 0; k < 4; k++) {
                        colorBtns[k].setText((k == subColorIdx ? "* " : "") + colorNames[k]);
                    }
                }
            });
            colorBtns[i].setText((i == subColorIdx ? "* " : "") + colorNames[i]);
            colorBtns[i].setTextColor(SUB_COLORS[i]);
            colorRow.addView(colorBtns[i]);
        }
        modalContentContainer.addView(colorRow);

        final Button btnBgToggle = createDialogPillButton(
                subBgEnabled ? t("Latar Belakang: AKTIF", "Background Glow: ON") : t("Latar Belakang: MATI", "Background Glow: OFF"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        subBgEnabled = !subBgEnabled;
                        ((Button) v).setText(subBgEnabled ? t("Latar Belakang: AKTIF", "Background Glow: ON") : t("Latar Belakang: MATI", "Background Glow: OFF"));
                        saveSubtitleStylePrefs();
                        applySubtitleStyle();
                    }
                });
        modalContentContainer.addView(btnBgToggle);

        showCinejoyModal(t("Pengaturan Subtitle", "Subtitle Settings"), true, 320, btnSubStyle, fontBtns[0]);
    }

    private void updateQualityButtonLabel() {
        if (btnQuality == null) return;
        String prefix = t("Kualitas: ", "Quality: ");
        if (selectedMaxHeight == Integer.MAX_VALUE) btnQuality.setText(prefix + "Auto");
        else if (selectedMaxHeight == 2160) btnQuality.setText(prefix + "4K");
        else btnQuality.setText(prefix + selectedMaxHeight + "p");
    }

    private void showQualityPicker() {
        final String[] labels = isEnglishUi
                ? new String[]{"Auto (Recommended)", "4K (2160p)", "1080p", "720p (Smooth TV)", "480p", "360p (Data Saver)"}
                : new String[]{"Auto (Rekomendasi)", "4K (2160p)", "1080p", "720p (Ringan TV)", "480p", "360p (Hemat Kuota)"};
        final int[] heights = new int[]{Integer.MAX_VALUE, 2160, 1080, 720, 480, 360};

        modalContentContainer.removeAllViews();
        View initialFocus = null;
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            final int h = heights[i];
            boolean isActive = (selectedMaxHeight == h);
            String rowText = (isActive ? "* " : "") + labels[i];
            View row = createSubtitleRowView(null, rowText, -1, -1, isActive, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectedMaxHeight = h;
                    getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE)
                            .edit().putInt(KEY_PREF_QUALITY, selectedMaxHeight).apply();
                    if (trackSelector != null) {
                        DefaultTrackSelector.Parameters.Builder pb = trackSelector.buildUponParameters();
                        if (selectedMaxHeight == Integer.MAX_VALUE) {
                            pb.clearVideoSizeConstraints();
                        } else if (selectedMaxHeight == 2160) {
                            pb.setMinVideoSize(0, 1440);
                            pb.setMaxVideoSize(Integer.MAX_VALUE, 2160);
                        } else {
                            pb.clearVideoSizeConstraints();
                            pb.setMaxVideoSize(Integer.MAX_VALUE, selectedMaxHeight);
                        }
                        trackSelector.setParameters(pb.build());
                    }
                    updateQualityButtonLabel();
                    closeModalOverlay();
                    Toast.makeText(NativePlayerActivity.this, t("Kualitas: ", "Quality: ") + labels[idx], Toast.LENGTH_SHORT).show();
                }
            });
            if (isActive || initialFocus == null) initialFocus = row;
            modalContentContainer.addView(row);
        }

        showCinejoyModal(t("Pilih Kualitas Video", "Select Video Quality"), false, 0, btnQuality, initialFocus);
    }

    private void updateSubtitleCue() {
        List<CueEntry> cues = activeCues;
        if (player == null || cues == null || cues.isEmpty()) {
            if (subtitleView.getVisibility() != View.GONE) {
                subtitleView.setVisibility(View.GONE);
            }
            return;
        }

        long pos = Math.max(0L, player.getCurrentPosition() - subtitleOffsetMs);
        int n = cues.size();
        if (lastCueIndex >= n || lastCueIndex < 0) lastCueIndex = 0;

        if (lastCueIndex > 0 && cues.get(lastCueIndex).startMs > pos) {
            lastCueIndex = binarySearchCue(cues, pos);
        }

        while (lastCueIndex < n && cues.get(lastCueIndex).endMs < pos) {
            lastCueIndex++;
        }

        StringBuilder sb = new StringBuilder();
        for (int i = lastCueIndex; i < n && i < lastCueIndex + 3; i++) {
            CueEntry c = cues.get(i);
            if (c.startMs > pos) break;
            if (pos >= c.startMs && pos <= c.endMs) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(c.text);
            }
        }

        if (sb.length() > 0) {
            String txt = sb.toString();
            if (!txt.equals(subtitleView.getText().toString())) {
                subtitleView.setText(txt);
            }
            if (subtitleView.getVisibility() != View.VISIBLE) {
                subtitleView.setVisibility(View.VISIBLE);
            }
        } else if (subtitleView.getVisibility() != View.GONE) {
            subtitleView.setVisibility(View.GONE);
        }
    }

    private int binarySearchCue(List<CueEntry> cues, long pos) {
        int lo = 0, hi = cues.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (cues.get(mid).endMs < pos) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private List<CueEntry> parseSrtOrVtt(String raw) {
        List<CueEntry> result = new ArrayList<CueEntry>();
        String normalized = raw.replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n");
        String[] blocks = normalized.split("\n[ \t]*\n+");
        Pattern timePat = Pattern.compile("(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})\\s*-->\\s*(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})");

        for (String block : blocks) {
            String[] lines = block.trim().split("\n");
            if (lines.length < 2) continue;

            int timeLineIdx = -1;
            Matcher m = null;
            for (int i = 0; i < Math.min(3, lines.length); i++) {
                Matcher cand = timePat.matcher(lines[i]);
                if (cand.find()) {
                    timeLineIdx = i;
                    m = cand;
                    break;
                }
            }
            if (timeLineIdx < 0 || m == null) continue;

            long startMs = toMs(m.group(1), m.group(2), m.group(3), m.group(4));
            long endMs = toMs(m.group(5), m.group(6), m.group(7), m.group(8));
            if (endMs <= startMs) continue;

            StringBuilder textSb = new StringBuilder();
            for (int j = timeLineIdx + 1; j < lines.length; j++) {
                String clean = lines[j]
                        .replace("\\n", "\n")
                        .replace("\\N", "\n")
                        .replaceAll("<[^>]*>", "")
                        .replaceAll("\\{\\\\[^}]*\\}", "")
                        .trim();
                if (clean.length() > 0) {
                    if (textSb.length() > 0) textSb.append("\n");
                    textSb.append(clean);
                }
            }
            if (textSb.length() == 0) continue;

            CueEntry entry = new CueEntry();
            entry.startMs = startMs;
            entry.endMs = endMs;
            entry.text = textSb.toString();
            result.add(entry);
        }

        if (result.isEmpty() && normalized.contains("Dialogue:")) {
            Pattern assPat = Pattern.compile("^Dialogue:\\s*[^,]*,(\\d+):(\\d{2}):(\\d{2})\\.(\\d{1,3}),(\\d+):(\\d{2}):(\\d{2})\\.(\\d{1,3}),[^,]*,[^,]*,[^,]*,[^,]*,[^,]*,[^,]*,(.*)$");
            for (String line : normalized.split("\n")) {
                if (!line.startsWith("Dialogue:")) continue;
                Matcher am = assPat.matcher(line);
                if (am.find()) {
                    long startMs = toMs(am.group(1), am.group(2), am.group(3), am.group(4));
                    long endMs = toMs(am.group(5), am.group(6), am.group(7), am.group(8));
                    String text = am.group(9)
                            .replace("\\N", "\n")
                            .replace("\\n", "\n")
                            .replaceAll("\\{[^}]*\\}", "")
                            .trim();
                    if (endMs > startMs && text.length() > 0) {
                        CueEntry e = new CueEntry();
                        e.startMs = startMs;
                        e.endMs = endMs;
                        e.text = text;
                        result.add(e);
                    }
                }
            }
        }

        Collections.sort(result, new Comparator<CueEntry>() {
            @Override
            public int compare(CueEntry a, CueEntry b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return result;
    }

    private long toMs(String h, String m, String s, String ms) {
        long hours = (h != null && h.length() > 0) ? Long.parseLong(h) : 0L;
        long mins = Long.parseLong(m);
        long secs = Long.parseLong(s);
        long millis = Long.parseLong(ms);
        if (ms.length() == 1) millis *= 100L;
        else if (ms.length() == 2) millis *= 10L;
        return ((hours * 3600L) + (mins * 60L) + secs) * 1000L + millis;
    }

    private String httpGetText(String urlStr) {
        return httpGetText(urlStr, 10000, 12000);
    }

    private String httpGetText(String urlStr, int connectTimeoutMs, int readTimeoutMs) {
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection conn = null;
            try {
                if (attempt == 1) {
                    conn = DohResolver.openConnectionWithDoh(NativePlayerActivity.this, urlStr, DESKTOP_UA);
                    conn.setConnectTimeout(Math.min(connectTimeoutMs, 7000));
                    conn.setReadTimeout(Math.min(readTimeoutMs, 10000));
                } else {
                    URL u = new URL(urlStr);
                    conn = (HttpURLConnection) u.openConnection();
                    conn.setConnectTimeout(connectTimeoutMs);
                    conn.setReadTimeout(readTimeoutMs);
                    conn.setRequestProperty("User-Agent", DESKTOP_UA);
                }
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("Referer", refererUrl);
                conn.setRequestProperty("Accept-Encoding", "identity");
                int code = conn.getResponseCode();
                if (code == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                    br.close();
                    return sb.toString();
                }
                if (code == 404 || code == 410) {
                    return null;
                }
            } catch (Exception e) {
                Log.w(TAG, "httpGetText attempt " + (attempt + 1) + " failed: " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private void adjustSurfaceAspectRatio() {
        rootLayout.post(new Runnable() {
            @Override
            public void run() {
                int rw = rootLayout.getWidth();
                int rh = rootLayout.getHeight();
                if (rw <= 0 || rh <= 0 || videoWidth <= 0 || videoHeight <= 0) return;
                float videoAspect = (float) videoWidth / (float) videoHeight;
                float viewAspect = (float) rw / (float) rh;
                int targetW = rw;
                int targetH = rh;
                if (zoomFillMode) {
                    if (videoAspect > viewAspect) {
                        targetW = (int) (rh * videoAspect);
                    } else {
                        targetH = (int) (rw / videoAspect);
                    }
                } else {
                    if (videoAspect > viewAspect) {
                        targetH = (int) (rw / videoAspect);
                    } else {
                        targetW = (int) (rh * videoAspect);
                    }
                }
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
                lp.width = targetW;
                lp.height = targetH;
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }
        });
    }

    private String computeProgressKey() {
        if (pageUrl != null) {
            Matcher mMovie = Pattern.compile("/watch/movie/(\\d+)").matcher(pageUrl);
            if (mMovie.find()) {
                return "pos_movie_" + mMovie.group(1);
            }
            Matcher mTv = Pattern.compile("/watch/(?:tv|series)/(\\d+)[^/]*/(\\d+)/(\\d+)").matcher(pageUrl);
            if (mTv.find()) {
                return "pos_tv_" + mTv.group(1) + "_s" + mTv.group(2) + "_e" + mTv.group(3);
            }
        }
        return "pos_title_" + Math.abs(videoTitle.hashCode());
    }

    private long loadWatchProgress() {
        if (mediaProgressKey == null || mediaProgressKey.length() == 0) return 0L;
        SharedPreferences prefs = getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE);
        return prefs.getLong(mediaProgressKey, 0L);
    }

    private void saveWatchProgress() {
        if (player == null || mediaProgressKey == null || mediaProgressKey.length() == 0) return;
        long pos = player.getCurrentPosition();
        long dur = player.getDuration();
        if (dur <= 60000L) return;
        SharedPreferences prefs = getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE);
        if (pos >= (long) (dur * 0.95)) {
            prefs.edit().remove(mediaProgressKey).apply();
        } else if (pos > 10000L) {
            prefs.edit().putLong(mediaProgressKey, pos).apply();
        }
    }

    private void clearWatchProgress() {
        if (mediaProgressKey == null || mediaProgressKey.length() == 0) return;
        getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE).edit().remove(mediaProgressKey).apply();
    }

    private void togglePlayPause() {
        if (player == null) return;
        handler.removeCallbacks(autoNextEpRunnable);
        if (player.isPlaying()) {
            player.pause();
            saveWatchProgress();
            setHudVisible(true);
        } else {
            player.play();
            scheduleHideHud();
        }
    }

    private void seekBy(long deltaMs) {
        if (player == null) return;
        handler.removeCallbacks(autoNextEpRunnable);
        long dur = player.getDuration();
        long target = Math.max(0L, player.getCurrentPosition() + deltaMs);
        if (dur > 0) target = Math.min(dur, target);
        player.seekTo(target);
        lastCueIndex = 0;
        showSeekHud((deltaMs > 0 ? "+" : "") + (deltaMs / 1000) + "s  (" + formatTime(target) + ")");
        updateProgressUi();
    }

    private void showSeekHud(String text) {
        seekHudView.setText(text);
        seekHudView.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideSeekHudRunnable);
        handler.postDelayed(hideSeekHudRunnable, 1300);
    }

    private void setHudVisible(boolean visible) {
        hudVisible = visible;
        hudContainer.setVisibility(visible ? View.VISIBLE : View.GONE);
        float d = getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams sp = (FrameLayout.LayoutParams) subtitleView.getLayoutParams();
        sp.bottomMargin = (int) ((visible ? 108 : 38) * d);
        subtitleView.setLayoutParams(sp);

        if (visible) {
            btnPlayPause.requestFocus();
            scheduleHideHud();
        } else {
            handler.removeCallbacks(hideHudRunnable);
        }
    }

    private void scheduleHideHud() {
        handler.removeCallbacks(hideHudRunnable);
        handler.postDelayed(hideHudRunnable, 4000);
    }

    private void updateProgressUi() {
        if (player == null || userSeeking) return;
        long pos = Math.max(0L, player.getCurrentPosition());
        long dur = Math.max(0L, player.getDuration());
        elapsedTimeView.setText(formatTime(pos));
        totalTimeView.setText(formatTime(dur));
        if (dur > 0) {
            seekBar.setProgress((int) ((pos * 1000L) / dur));
            long buf = Math.max(pos, player.getBufferedPosition());
            seekBar.setSecondaryProgress((int) (Math.min(dur, buf) * 1000L / dur));
        }
    }

    private String formatTime(long ms) {
        if (ms <= 0) return "0:00";
        long totalSec = ms / 1000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private String computeNextEpisodeUrl(String watchUrl) {
        if (watchUrl == null) return null;
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("^(https?://[^/]+/watch/(?:tv|series)/\\d+[^/]*/\\d+/)(\\d+)(.*)$")
                    .matcher(watchUrl);
            if (m.find()) {
                int ep = Integer.parseInt(m.group(2));
                return m.group(1) + (ep + 1) + m.group(3);
            }
        } catch (Exception ignored) {}
        return null;
    }

    private final Runnable hideUnlockOverlayRunnable = new Runnable() {
        @Override
        public void run() {
            if (btnUnlockOverlay != null) btnUnlockOverlay.setVisibility(View.GONE);
        }
    };

    private void showUnlockOverlayBriefly() {
        if (btnUnlockOverlay == null) return;
        btnUnlockOverlay.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideUnlockOverlayRunnable);
        handler.postDelayed(hideUnlockOverlayRunnable, 3000L);
    }

    private void setScreenLocked(boolean locked) {
        screenLocked = locked;
        if (locked) {
            setHudVisible(false);
            showUnlockOverlayBriefly();
            showSeekHud(t("Layar dikunci", "Screen locked"));
        } else {
            handler.removeCallbacks(hideUnlockOverlayRunnable);
            if (btnUnlockOverlay != null) btnUnlockOverlay.setVisibility(View.GONE);
            setHudVisible(true);
            showSeekHud(t("Layar dibuka", "Screen unlocked"));
        }
    }

    private void attachPhoneGestureListener(final View target, final float density) {
        final android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        final float dragThreshold = 22f * density;
        target.setOnTouchListener(new View.OnTouchListener() {
            private float downX = 0f, downY = 0f;
            private long lastTapTime = 0L;
            private float lastTapX = 0f;
            private boolean dragging = false;
            private boolean dragLeft = false;
            private float startBrightness = 0.5f;
            private int startVol = 0;
            private int maxVol = 15;
            private final Runnable singleTapRunnable = new Runnable() {
                @Override
                public void run() {
                    if (screenLocked) {
                        showUnlockOverlayBriefly();
                    } else {
                        setHudVisible(!hudVisible);
                    }
                }
            };

            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (modalOverlay != null && modalOverlay.getVisibility() == View.VISIBLE) return false;
                int w = Math.max(1, v.getWidth());
                int h = Math.max(1, v.getHeight());
                int act = e.getActionMasked();
                if (act == android.view.MotionEvent.ACTION_DOWN) {
                    downX = e.getX();
                    downY = e.getY();
                    dragging = false;
                    dragLeft = downX < (w * 0.5f);
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    if (lp.screenBrightness >= 0f) {
                        startBrightness = lp.screenBrightness;
                    } else {
                        try {
                            int sysB = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
                            startBrightness = Math.max(0.05f, Math.min(1.0f, sysB / 255f));
                        } catch (Exception ex) {
                            startBrightness = 0.5f;
                        }
                    }
                    if (am != null) {
                        maxVol = Math.max(1, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
                        startVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                    }
                    return true;
                } else if (act == android.view.MotionEvent.ACTION_MOVE) {
                    if (screenLocked) return true;
                    float dx = e.getX() - downX;
                    float dy = downY - e.getY();
                    if (!dragging && Math.abs(dy) > dragThreshold && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                        dragging = true;
                        handler.removeCallbacks(singleTapRunnable);
                    }
                    if (dragging) {
                        float ratio = dy / (h * 0.65f);
                        if (dragLeft) {
                            float nb = Math.max(0.05f, Math.min(1.0f, startBrightness + ratio));
                            WindowManager.LayoutParams lp = getWindow().getAttributes();
                            lp.screenBrightness = nb;
                            getWindow().setAttributes(lp);
                            showSeekHud(t("Kecerahan: ", "Brightness: ") + Math.round(nb * 100f) + "%");
                        } else if (am != null) {
                            int nv = Math.max(0, Math.min(maxVol, startVol + Math.round(ratio * maxVol)));
                            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, nv, 0);
                            showSeekHud(t("Volume: ", "Volume: ") + Math.round((nv * 100f) / maxVol) + "%");
                        }
                    }
                    return true;
                } else if (act == android.view.MotionEvent.ACTION_CANCEL) {
                    dragging = false;
                    handler.removeCallbacks(singleTapRunnable);
                    return true;
                } else if (act == android.view.MotionEvent.ACTION_UP) {
                    if (dragging) {
                        dragging = false;
                        return true;
                    }
                    long now = System.currentTimeMillis();
                    if (!screenLocked && (now - lastTapTime) < 280L && Math.abs(e.getX() - lastTapX) < (w * 0.35f)) {
                        handler.removeCallbacks(singleTapRunnable);
                        lastTapTime = 0L;
                        if (e.getX() < w * 0.42f) {
                            seekBy(-10000L);
                        } else if (e.getX() > w * 0.58f) {
                            seekBy(10000L);
                        } else {
                            togglePlayPause();
                        }
                    } else {
                        lastTapTime = now;
                        lastTapX = e.getX();
                        handler.removeCallbacks(singleTapRunnable);
                        handler.postDelayed(singleTapRunnable, screenLocked ? 0L : 260L);
                    }
                    return true;
                }
                return false;
            }
        });
    }

    private void finishWithNextEpisode() {
        handler.removeCallbacks(autoNextEpRunnable);
        saveWatchProgress();
        Intent res = new Intent();
        if (player != null) {
            long posSec = Math.max(0L, player.getCurrentPosition() / 1000L);
            long durSec = Math.max(0L, player.getDuration() / 1000L);
            res.putExtra(EXTRA_WATCHED_POS_SEC, posSec);
            res.putExtra(EXTRA_WATCHED_DUR_SEC, durSec);
        }
        if (nextEpisodeUrl != null) {
            res.putExtra("next_episode_url", nextEpisodeUrl);
        }
        setResult(RESULT_OK, res);
        finish();
    }

    private void finishWithWatchResult() {
        handler.removeCallbacks(autoNextEpRunnable);
        saveWatchProgress();
        Intent res = new Intent();
        if (player != null) {
            long posSec = Math.max(0L, player.getCurrentPosition() / 1000L);
            long durSec = Math.max(0L, player.getDuration() / 1000L);
            res.putExtra(EXTRA_WATCHED_POS_SEC, posSec);
            res.putExtra(EXTRA_WATCHED_DUR_SEC, durSec);
        }
        setResult(RESULT_OK, res);
        finish();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        int action = event.getAction();

        if (action == KeyEvent.ACTION_DOWN) {
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY
                    || keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                togglePlayPause();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
                seekBy(-10000L);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                seekBy(10000L);
                return true;
            }

            // Back button behavior:
            // 1. If any CineJoy modal overlay is open -> close it
            // 2. If player HUD is visible -> ONLY close HUD (do not exit movie!)
            // 3. If movie is playing (HUD hidden) -> require 2x Back within 2s to exit!
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                handler.removeCallbacks(autoNextEpRunnable);
                if (screenLocked) {
                    showUnlockOverlayBriefly();
                    return true;
                }
                if (modalOverlay != null && modalOverlay.getVisibility() == View.VISIBLE) {
                    closeModalOverlay();
                    return true;
                }
                if (hudVisible) {
                    setHudVisible(false);
                    return true;
                }
                long now = System.currentTimeMillis();
                if (now - lastBackPressTime < 2000L) {
                    finishWithWatchResult();
                } else {
                    lastBackPressTime = now;
                    Toast.makeText(this, t("Tekan Back sekali lagi untuk keluar", "Press Back again to exit"), Toast.LENGTH_SHORT).show();
                }
                return true;
            }

            if (modalOverlay != null && modalOverlay.getVisibility() == View.VISIBLE) {
                return super.dispatchKeyEvent(event);
            }

            if (!hudVisible) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    seekBy(-10000L);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    seekBy(10000L);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    togglePlayPause();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_MENU) {
                    setHudVisible(true);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    setHudVisible(true);
                    btnSubtitle.requestFocus();
                    return true;
                }
            } else {
                scheduleHideHud();
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyFullscreenUi();
        adjustSurfaceAspectRatio();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyFullscreenUi();
    }

    @Override
    protected void onPause() {
        saveWatchProgress();
        super.onPause();
        if (player != null) player.pause();
    }

    @Override
    protected void onDestroy() {
        saveWatchProgress();
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}
