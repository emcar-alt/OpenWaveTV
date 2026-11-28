package org.openwave.tv;

import android.app.Activity;
import android.content.Context;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Player with a hidden-by-default bottom overlay, remote-friendly scrubbing, side-panel menus,
 * skip markers, next-episode card, resume prompt, media session and picture-in-picture.
 */
public final class PlayerActivity extends Activity {
    private static final long HIDE_AFTER_MS = 4500;
    private static final long NEXT_CARD_MS = 20000;
    private static final long SKIP_VISIBLE_MS = 8000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private ExoPlayer player;
    private PlayerView playerView;
    private FrameLayout root;
    private Integrations settings;
    private Library history;
    private Channel channel;
    private List<Channel> channels = java.util.Collections.emptyList();
    private int channelIndex = -1;
    private List<Channel> episodes = new ArrayList<>();
    private int retries = 0;
    private boolean userStopped = false;
    private boolean triedHls;

    // overlay
    private LinearLayout bottom;
    private TextView ovTitle, ovSub, timeLeft, timeRight;
    private LinearLayout badges;
    private PlayerWidgets.ScrubBar scrub;
    private FrameLayout btnPlay, btnPrev, btnNext, btnCc, btnAudio, btnSpeed, btnQuality, btnMore;
    private TextView scrubBubble, seekToast;
    private View pauseFlash;
    private LinearLayout infoCard;
    private TextView infoTitle, infoSub, infoTime;
    private View infoProgress;
    private boolean overlayVisible;
    private long pausedSince = -1;

    // scrubbing
    private boolean scrubbing, wasPlaying;
    private long pendingPos, lastStepAt;
    private String speedBadge = "";
    private final Runnable autoCommit = this::commitScrub;
    private final Runnable hideRun = () -> { if (!stayVisible()) hideOverlay(); };

    // panels
    private FrameLayout panel;
    private LinearLayout panelList;
    private TextView panelTitle;
    private View panelDim;
    private boolean panelOpen;
    private final ArrayDeque<Runnable> panelBack = new ArrayDeque<>();
    private float captionScale = 1f;

    // captions we render ourselves (downloaded SRT): instant delay changes and auto-sync
    private final SpeechTap tap = new SpeechTap();
    private SrtSubtitles ownSubs;
    private boolean ownSubsOn;
    private long subDelayMs;
    private TextView captionView;
    private int panelFocusIndex = -1;
    private final Runnable subTick = new Runnable() {
        @Override public void run() { updateCaption(); handler.postDelayed(this, ownSubsOn ? 120 : 1000); }
    };

    // buffering/error
    private View bufferingScreen, bufferingSpinner;
    private TextView bufferingTitle, bufferingSub;

    // skip, next, resume
    private IntroDb.Segments segments;
    private Button skipButton;
    private String skipKind = "";
    private String skipDismissed = "";
    private long skipShownAt;
    private LinearLayout nextCard;
    private PlayerWidgets.CountdownRing ring;
    private TextView nextText;
    private boolean nextDismissed;
    private LinearLayout resumePrompt;
    private Button resumeBtn;

    private MediaSession session;

    private final Runnable tick = new Runnable() {
        @Override public void run() { onTick(); handler.postDelayed(this, 250); }
    };
    private final Runnable slowStart = () -> {
        if (bufferingScreen != null && bufferingScreen.getVisibility() == View.VISIBLE && bufferingSpinner.getVisibility() == View.VISIBLE)
            bufferingSub.setText(isLive() ? "Starting stream · event channels can take up to a minute" : "Still loading · slow connection to the provider");
    };

    private int d(int v) { return Ui.dp(this, v); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        settings = new Integrations(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(0xff000000);
        playerView = new PlayerView(this);
        playerView.setUseController(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER);
        playerView.setFocusable(false);
        root.addView(playerView, new FrameLayout.LayoutParams(-1, -1));
        buildOverlay();
        buildPanel();
        buildExtras();
        buildBufferingScreen();
        setContentView(root);
        try { channel = Channel.fromJson(new JSONObject(getIntent().getStringExtra("channel"))); }
        catch (Exception e) { finish(); return; }
        try {
            String list = getIntent().getStringExtra("episodes");
            if (list != null) {
                JSONArray a = new JSONArray(list);
                for (int i = 0; i < a.length(); i++) episodes.add(Channel.fromJson(a.getJSONObject(i)));
            }
        } catch (Exception ignored) { }
        history = new Library(this, false);
        if (channel.kind.equals("live")) {
            Channel opened = channel;
            io.execute(() -> {
                List<Channel> live = history.readLive();
                int index = -1;
                for (int i = 0; i < live.size(); i++) if (live.get(i).key().equals(opened.key())) { index = i; break; }
                int found = index;
                runOnUiThread(() -> { if (!isFinishing()) { channels = live; channelIndex = found; } });
            });
        }
        buildPlayer();
        buildSession();
        play(channel, true);
    }

    // ------------------------------------------------------------------ UI construction

    private void buildOverlay() {
        bottom = Ui.column(this);
        bottom.setPadding(d(48), d(64), d(48), d(34));
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xB0000000, 0xE6000000}));
        ovTitle = Ui.text(this, "", 24, Ui.TEXT); Ui.bold(ovTitle);
        ovTitle.setSingleLine(true); ovTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bottom.addView(ovTitle, new LinearLayout.LayoutParams(-1, -2));
        ovSub = Ui.text(this, "", 14, Ui.MUTED);
        ovSub.setSingleLine(true); ovSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bottom.addView(ovSub, Ui.lp(this, -1, 22, 2));
        badges = Ui.row(this);
        bottom.addView(badges, Ui.lp(this, -1, 26, 8));

        LinearLayout scrubRow = Ui.row(this);
        timeLeft = Ui.text(this, "0:00", 14, Ui.TEXT);
        timeLeft.setMinWidth(d(64));
        scrub = new PlayerWidgets.ScrubBar(this);
        scrub.setPadding(d(8), 0, d(8), 0);
        timeRight = Ui.text(this, "", 14, Ui.TEXT);
        timeRight.setMinWidth(d(64)); timeRight.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        scrubRow.addView(timeLeft);
        scrubRow.addView(scrub, new LinearLayout.LayoutParams(0, d(30), 1));
        scrubRow.addView(timeRight);
        bottom.addView(scrubRow, Ui.lp(this, -1, 34, 12));

        LinearLayout controls = Ui.row(this);
        controls.setGravity(Gravity.CENTER);
        btnPlay = control(R.drawable.ic_pause, "Play or pause", this::togglePlay);
        btnPrev = control(R.drawable.ic_prev, "Previous", () -> stepItem(-1));
        btnNext = control(R.drawable.ic_next, "Next", () -> stepItem(1));
        btnCc = control(R.drawable.ic_cc, "Captions", () -> openTracks(C.TRACK_TYPE_TEXT, null));
        btnAudio = control(R.drawable.ic_audio, "Audio and language", () -> openTracks(C.TRACK_TYPE_AUDIO, null));
        btnSpeed = control(R.drawable.ic_speed, "Speed", () -> openSpeed(null));
        btnQuality = control(R.drawable.ic_quality, "Quality", () -> openTracks(C.TRACK_TYPE_VIDEO, null));
        btnMore = control(R.drawable.ic_more, "More", this::openMore);
        for (FrameLayout b : new FrameLayout[]{btnPrev, btnPlay, btnNext, btnCc, btnAudio, btnSpeed, btnQuality, btnMore}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(d(54), d(54));
            lp.leftMargin = d(8); lp.rightMargin = d(8);
            controls.addView(b, lp);
        }
        bottom.addView(controls, Ui.lp(this, -1, 60, 6));
        bottom.setVisibility(View.GONE);
        bottom.setAlpha(0f);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(bottom, bp);

        scrubBubble = Ui.text(this, "", 15, Ui.TEXT);
        Ui.bold(scrubBubble);
        scrubBubble.setGravity(Gravity.CENTER);
        scrubBubble.setPadding(d(14), d(8), d(14), d(8));
        scrubBubble.setBackground(Ui.background(0xEE1C1C1E, d(12)));
        scrubBubble.setVisibility(View.GONE);
        root.addView(scrubBubble, new FrameLayout.LayoutParams(-2, -2));

        seekToast = Ui.text(this, "", 22, Ui.TEXT);
        Ui.bold(seekToast);
        seekToast.setPadding(d(20), d(10), d(20), d(10));
        seekToast.setBackground(Ui.background(0xAA000000, d(30)));
        seekToast.setVisibility(View.GONE);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        root.addView(seekToast, tp);

        pauseFlash = Ui.icon(this, R.drawable.ic_pause, 56, Ui.TEXT);
        pauseFlash.setVisibility(View.GONE);
        root.addView(pauseFlash, new FrameLayout.LayoutParams(d(56), d(56), Gravity.CENTER));
    }

    private FrameLayout control(int icon, String description, Runnable action) {
        FrameLayout f = new FrameLayout(this);
        f.setFocusable(true); f.setClickable(true);
        f.setContentDescription(description);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        i.setPadding(d(14), d(14), d(14), d(14));
        f.addView(i, new FrameLayout.LayoutParams(-1, -1));
        f.setTag(R.id.rail_icon, i);
        controlState(f, false);
        f.setOnFocusChangeListener((v, focused) -> {
            controlState(f, focused);
            v.animate().scaleX(focused ? 1.12f : 1f).scaleY(focused ? 1.12f : 1f).setDuration(90).start();
        });
        f.setOnClickListener(v -> { action.run(); scheduleHide(); });
        return f;
    }

    private void controlState(FrameLayout f, boolean focused) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(focused ? Ui.TEXT : 0x33FFFFFF);
        f.setBackground(g);
        ((ImageView) f.getTag(R.id.rail_icon)).setColorFilter(focused ? Ui.BG : Ui.TEXT);
    }

    private void buildPanel() {
        panelDim = new View(this);
        panelDim.setBackgroundColor(0x66000000);
        panelDim.setVisibility(View.GONE);
        root.addView(panelDim, new FrameLayout.LayoutParams(-1, -1));
        panel = new FrameLayout(this);
        panel.setBackgroundColor(0xF2141416);
        panel.setVisibility(View.GONE);
        LinearLayout col = Ui.column(this);
        col.setPadding(d(28), d(40), d(28), d(24));
        panelTitle = Ui.text(this, "", 22, Ui.TEXT); Ui.bold(panelTitle);
        col.addView(panelTitle, new LinearLayout.LayoutParams(-1, d(40)));
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        panelList = Ui.column(this);
        scroll.addView(panelList);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        panel.addView(col, new FrameLayout.LayoutParams(-1, -1));
        int width = Math.max(d(340), Math.round(getResources().getDisplayMetrics().widthPixels * 0.3f));
        root.addView(panel, new FrameLayout.LayoutParams(width, -1, Gravity.END));
    }

    private void buildExtras() {
        settings = new Integrations(this);
        // skip pill
        skipButton = Ui.pill(this, "Skip intro", true);
        skipButton.setVisibility(View.GONE);
        skipButton.setOnClickListener(v -> doSkip());
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, d(46), Gravity.BOTTOM | Gravity.END);
        sp.setMargins(0, 0, d(64), d(40));
        root.addView(skipButton, sp);
        captionView = Ui.text(this, "", 26, Color.WHITE);
        captionView.setGravity(Gravity.CENTER);
        captionView.setMaxWidth(Math.round(getResources().getDisplayMetrics().widthPixels * 0.72f));
        captionView.setPadding(d(18), d(8), d(18), d(8));
        captionView.setBackground(Ui.background(0x99000000, d(10)));
        captionView.setShadowLayer(4, 0, 2, Color.BLACK);
        captionView.setVisibility(View.GONE);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cp.bottomMargin = d(64);
        root.addView(captionView, cp);
        // next episode card
        nextCard = Ui.row(this);
        nextCard.setPadding(d(16), d(14), d(18), d(14));
        nextCard.setBackground(Ui.background(0xF01C1C1E, d(18)));
        ring = new PlayerWidgets.CountdownRing(this);
        nextCard.addView(ring, new LinearLayout.LayoutParams(d(64), d(64)));
        LinearLayout words = Ui.column(this);
        words.setPadding(d(14), 0, d(16), 0);
        TextView up = Ui.text(this, "Up next", 12, Ui.MUTED);
        words.addView(up, new LinearLayout.LayoutParams(-2, d(18)));
        nextText = Ui.text(this, "", 16, Ui.TEXT); Ui.bold(nextText);
        nextText.setSingleLine(true); nextText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nextText.setMaxWidth(d(300));
        words.addView(nextText, new LinearLayout.LayoutParams(-2, d(24)));
        nextCard.addView(words);
        Button playNow = Ui.pill(this, "Play now", true);
        playNow.setOnClickListener(v -> stepItem(1));
        Button cancel = Ui.button(this, "Cancel");
        cancel.setOnClickListener(v -> { nextDismissed = true; nextCard.setVisibility(View.GONE); });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, d(42)); bl.rightMargin = d(8);
        nextCard.addView(playNow, bl);
        nextCard.addView(cancel, new LinearLayout.LayoutParams(-2, d(42)));
        nextCard.setVisibility(View.GONE);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        np.setMargins(0, 0, d(64), d(120));
        root.addView(nextCard, np);
        // resume prompt
        resumePrompt = Ui.column(this);
        resumePrompt.setGravity(Gravity.CENTER);
        resumePrompt.setBackgroundColor(0xE60C0C0E);
        TextView q = Ui.text(this, "Resume watching?", 26, Ui.TEXT); Ui.bold(q);
        q.setGravity(Gravity.CENTER);
        resumePrompt.addView(q, Ui.lp(this, -2, 40, 0));
        resumeBtn = Ui.pill(this, "Resume", true);
        Button start = Ui.button(this, "Start over");
        resumePrompt.addView(resumeBtn, Ui.lp(this, 260, 50, 24));
        resumePrompt.addView(start, Ui.lp(this, 260, 50, 12));
        start.setOnClickListener(v -> chooseResume(false));
        resumeBtn.setOnClickListener(v -> chooseResume(true));
        resumePrompt.setVisibility(View.GONE);
        root.addView(resumePrompt, new FrameLayout.LayoutParams(-1, -1));
        // pause info card
        infoCard = Ui.column(this);
        infoCard.setPadding(d(28), d(22), d(28), d(22));
        infoCard.setBackground(Ui.background(0xE61C1C1E, d(20)));
        infoTitle = Ui.text(this, "", 26, Ui.TEXT); Ui.bold(infoTitle);
        infoTitle.setSingleLine(true); infoTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        infoSub = Ui.text(this, "", 15, Ui.MUTED);
        infoTime = Ui.text(this, "", 14, Ui.TEXT);
        infoCard.addView(infoTitle, new LinearLayout.LayoutParams(d(560), -2));
        infoCard.addView(infoSub, Ui.lp(this, -1, 22, 4));
        infoCard.addView(infoTime, Ui.lp(this, -1, 22, 12));
        infoProgress = new View(this);
        infoProgress.setBackground(Ui.background(0x33FFFFFF, d(3)));
        infoCard.addView(infoProgress, Ui.lp(this, 560, 4, 8));
        infoCard.setVisibility(View.GONE);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
        ip.leftMargin = d(48);
        root.addView(infoCard, ip);
    }

    private void buildBufferingScreen() {
        LinearLayout buffer = Ui.column(this);
        buffer.setGravity(Gravity.CENTER);
        buffer.setBackgroundColor(0xFF0C0C0E);
        buffer.setClickable(false);
        android.widget.ProgressBar spin = new android.widget.ProgressBar(this);
        spin.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.TEXT));
        buffer.addView(spin, new LinearLayout.LayoutParams(d(52), d(52)));
        bufferingSpinner = spin;
        bufferingTitle = Ui.text(this, "", 22, Ui.TEXT); Ui.bold(bufferingTitle);
        bufferingTitle.setGravity(Gravity.CENTER);
        buffer.addView(bufferingTitle, Ui.lp(this, -2, 34, 18));
        bufferingSub = Ui.text(this, "Buffering…", 14, Ui.MUTED);
        bufferingSub.setGravity(Gravity.CENTER);
        buffer.addView(bufferingSub, Ui.lp(this, -2, 22, 2));
        bufferingScreen = buffer;
        root.addView(buffer, new FrameLayout.LayoutParams(-1, -1));
    }

    // ------------------------------------------------------------------ player

    private void buildPlayer() {
        okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
                .connectTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true).followSslRedirects(true).retryOnConnectionFailure(true).build();
        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory http =
                new androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(client).setUserAgent("OpenWaveTV/0.1");
        DefaultDataSource.Factory data = new DefaultDataSource.Factory(this, http);
        DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(30000, 90000, 6000, 10000)
                .setBackBuffer(30000, true)
                .build();
        SpeechTap speech = tap;
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput, boolean enableAudioTrackPlaybackParams) {
                return new DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(new AudioProcessor[]{speech})
                        .build();
            }
        }.setEnableDecoderFallback(true);
        player = new ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(data))
                .setLoadControl(load)
                .build();
        playerView.setPlayer(player);
        player.addAnalyticsListener(new androidx.media3.exoplayer.analytics.AnalyticsListener() {
            @Override public void onDroppedVideoFrames(androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime e, int dropped, long elapsedMs) { droppedFrames += dropped; }
            @Override public void onBandwidthEstimate(androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime e, int totalLoadTimeMs, long totalBytesLoaded, long bitrateEstimate) { bandwidthBps = bitrateEstimate; }
        });
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_BUFFERING) { if (wasReady) { rebuffers++; wasReady = false; } showBuffering("Buffering…"); }
                else if (state == Player.STATE_READY) { handler.removeCallbacks(slowStart); bufferingScreen.setVisibility(View.GONE); retries = 0; }
                else if (state == Player.STATE_ENDED && hasNext()) stepItem(1);
                if (state == Player.STATE_READY) wasReady = true; else if (state != Player.STATE_BUFFERING) wasReady = false;
                updateSession();
            }
            @Override public void onIsPlayingChanged(boolean isPlaying) { onPlayStateChanged(); updateSession(); }
            @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) { onPlayStateChanged(); updateSession(); }
            @Override public void onTracksChanged(Tracks tracks) { updateBadges(tracks); }
            @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
                tap.discontinuityMs = newPosition.positionMs;
            }
            @Override public void onPlayerError(PlaybackException error) {
                if (userStopped) return;
                int code = httpStatus(error);
                android.util.Log.e("OpenWave", "Playback error (http " + code + ") for " + (channel == null ? "?" : channel.name), error);
                if (code >= 400 && code < 500) {
                    if (channel != null && channel.kind.equals("live") && useHls() && channel.url.endsWith(".ts")) {
                        getSharedPreferences("player", MODE_PRIVATE).edit().putBoolean("live_hls", false).apply();
                        Toast.makeText(PlayerActivity.this, "This provider doesn't offer HLS. Back to standard TS.", Toast.LENGTH_LONG).show();
                        play(channel, false);
                        return;
                    }
                    if (tryHls()) return;
                    showFailure("This channel isn't available right now. Event channels only work while an event is on. Press OK to retry.");
                    return;
                }
                if (retries < 5) {
                    int delay = Math.min(12000, 1000 << retries);
                    retries++;
                    showBuffering("Reconnecting " + retries + " of 5…");
                    handler.postDelayed(() -> { if (!isFinishing() && player != null) { player.prepare(); player.play(); } }, delay);
                } else showFailure("Can't play this stream right now. Press OK to retry.");
            }
        });
    }

    private static int httpStatus(Throwable t) {
        for (; t != null; t = t.getCause())
            if (t instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
                return ((androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) t).responseCode;
            else if (t instanceof java.net.ProtocolException && t.getMessage() != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\((\\d{3})\\) code").matcher(t.getMessage());
                if (m.find()) return Integer.parseInt(m.group(1));
            }
        return 0;
    }

    private boolean tryHls() {
        if (triedHls || channel == null || !channel.kind.equals("live") || !channel.url.endsWith(".ts")) return false;
        triedHls = true;
        showBuffering("Trying another stream format…");
        player.setMediaItem(MediaItem.fromUri(channel.url.substring(0, channel.url.length() - 3) + ".m3u8"));
        player.prepare(); player.play();
        return true;
    }

    private boolean useHls() { return getSharedPreferences("player", MODE_PRIVATE).getBoolean("live_hls", false); }

    /** Live channels normally play as raw MPEG-TS; some providers stream HLS (.m3u8) more smoothly. */
    private String liveUrl(Channel c) {
        java.io.File saved = Downloads.saved(this, c.key());
        if (saved != null) return Uri.fromFile(saved).toString();
        if (c.kind.equals("live") && useHls() && c.url.endsWith(".ts")) return c.url.substring(0, c.url.length() - 3) + ".m3u8";
        return c.url;
    }

    private boolean isLive() { return channel != null && channel.kind.equals("live"); }

    private void play(Channel c, boolean promptResume) {
        if (channel != null && channel != c && !channel.kind.equals("live") && player != null && history != null) {
            WatchLog.record(this, channel, player.getCurrentPosition(), player.getDuration());
            history.updateProgress(channel, 0);
        }
        channel = c;
        triedHls = false; nextDismissed = false; skipDismissed = ""; skipKind = ""; segments = null;
        nextCard.setVisibility(View.GONE); skipButton.setVisibility(View.GONE); infoCard.setVisibility(View.GONE);
        boolean live = isLive();
        showBuffering("Connecting…");
        retries = 0;
        updateTitleBlock();
        updateControlsForKind();
        // Saved copies need no connection; anything streamed takes it back from the downloader.
        boolean local = Downloads.saved(this, c.key()) != null;
        Downloads.setStreaming(this, !local);
        if (local) Toast.makeText(this, "Playing the downloaded copy", Toast.LENGTH_SHORT).show();
        player.setMediaItem(new MediaItem.Builder().setUri(liveUrl(c)).build());
        tap.discontinuityMs = 0;
        droppedFrames = 0; rebuffers = 0; wasReady = false;
        loadOwnSubs(c);
        if (!live && settings.introDbEnabled()) {
            io.execute(() -> {
                IntroDb.Segments found = IntroDb.lookup(this, c);
                runOnUiThread(() -> { if (channel == c) { segments = found; updateChapters(); } });
            });
        }
        WatchLog.Entry seen = live ? null : WatchLog.get(this, c.key());
        long resume = live ? 0 : seen != null ? seen.position : history.resumePosition(c);
        player.prepare();
        if (promptResume && resume >= 30000) {
            player.setPlayWhenReady(false);
            pendingResume = resume;
            resumeBtn.setText("Resume from " + fmt(resume));
            resumePrompt.setVisibility(View.VISIBLE);
            resumeBtn.requestFocus();
        } else {
            pendingResume = 0;
            player.setPlayWhenReady(true);
        }
        history.recordRecent(c);
        updateSession();
    }

    private long pendingResume;
    private int droppedFrames, rebuffers;
    private long bandwidthBps;
    private boolean wasReady;

    private void chooseResume(boolean resume) {
        resumePrompt.setVisibility(View.GONE);
        if (resume && pendingResume > 0) player.seekTo(pendingResume);
        pendingResume = 0;
        player.play();
    }

    private void updateTitleBlock() {
        if (channel == null) return;
        if (channel.kind.equals("episode")) { ovTitle.setText(channel.group); ovSub.setText(channel.name); }
        else if (channel.kind.equals("movie")) { ovTitle.setText(channel.name); ovSub.setText(channel.group.replace("Movies · ", "")); }
        else { ovTitle.setText(channel.name); ovSub.setText(channel.group); }
        infoTitle.setText(ovTitle.getText());
        infoSub.setText(ovSub.getText());
    }

    private void updateControlsForKind() {
        boolean live = isLive();
        boolean episodic = channel.kind.equals("episode") && episodes.size() > 1;
        int navVisible = (live || episodic) ? View.VISIBLE : View.GONE;
        btnPrev.setVisibility(navVisible); btnNext.setVisibility(navVisible);
        btnSpeed.setVisibility(live ? View.GONE : View.VISIBLE);
        scrub.live = live;
        timeRight.setText(live ? "LIVE" : "");
    }

    private int episodeIndex() {
        for (int i = 0; i < episodes.size(); i++) if (episodes.get(i).key().equals(channel.key())) return i;
        return -1;
    }
    private boolean hasNext() { int i = episodeIndex(); return channel != null && channel.kind.equals("episode") && i >= 0 && i + 1 < episodes.size(); }

    /** Next or previous episode (series) or channel (live TV). */
    private void stepItem(int dir) {
        if (isLive()) { switchChannel(dir); return; }
        int i = episodeIndex();
        if (i < 0) return;
        int target = i + dir;
        if (target < 0 || target >= episodes.size()) return;
        play(episodes.get(target), false);
    }

    private void switchChannel(int step) {
        if (channels.isEmpty() || channelIndex < 0) return;
        int n = channels.size();
        for (int i = 0; i < n; i++) {
            channelIndex = (channelIndex + step + n) % n;
            Channel next = channels.get(channelIndex);
            if (next.kind.equals("live")) { play(next, false); return; }
        }
    }

    private void showBuffering(String message) {
        if (bufferingScreen == null) return;
        bufferingTitle.setText(channel == null ? "" : channel.name);
        bufferingSub.setText(message);
        bufferingSpinner.setVisibility(View.VISIBLE);
        bufferingScreen.setVisibility(View.VISIBLE);
        handler.removeCallbacks(slowStart);
        if (message.equals("Buffering…") || message.equals("Connecting…")) handler.postDelayed(slowStart, 10000);
    }

    private void showFailure(String message) {
        showBuffering(message);
        bufferingSpinner.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------ overlay control

    private boolean stayVisible() {
        return panelOpen || scrubbing || (player != null && !player.getPlayWhenReady());
    }

    private void showOverlay(boolean focusScrub) {
        overlayVisible = true;
        bottom.setVisibility(View.VISIBLE);
        bottom.animate().cancel();
        if (bottom.getAlpha() < 0.05f) bottom.setTranslationY(d(80));
        bottom.animate().translationY(0).alpha(1f).setDuration(200).start();
        infoCard.setVisibility(View.GONE); pausedSince = -1;
        updateOverlay();
        View target = (focusScrub && !isLive()) ? scrub : btnPlay;
        target.requestFocus();
        scheduleHide();
    }

    private void hideOverlay() {
        if (!overlayVisible) return;
        overlayVisible = false;
        bottom.animate().cancel();
        bottom.animate().translationY(d(80)).alpha(0f).setDuration(200).withEndAction(() -> { if (!overlayVisible) bottom.setVisibility(View.GONE); }).start();
        scrubBubble.setVisibility(View.GONE);
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideRun);
        if (overlayVisible && !stayVisible()) handler.postDelayed(hideRun, HIDE_AFTER_MS);
    }

    private void togglePlay() {
        if (player == null) return;
        if (scrubbing) { commitScrub(); return; }
        if (player.getPlayWhenReady()) player.pause(); else player.play();
    }

    private void onPlayStateChanged() {
        if (player == null) return;
        boolean playing = player.getPlayWhenReady();
        ((ImageView) btnPlay.getTag(R.id.rail_icon)).setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        if (!playing) {
            pausedSince = System.currentTimeMillis();
            if (!overlayVisible && !scrubbing) {
                pauseFlash.setVisibility(View.VISIBLE);
                handler.postDelayed(() -> pauseFlash.setVisibility(View.GONE), 900);
                showOverlay(false);
            }
        } else {
            pausedSince = -1;
            infoCard.setVisibility(View.GONE);
            scheduleHide();
        }
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }

    private void updateOverlay() {
        if (player == null) return;
        long dur = player.getDuration();
        if (dur == C.TIME_UNSET || dur < 0) dur = 0;
        long pos = scrubbing ? pendingPos : player.getCurrentPosition();
        boolean live = isLive();
        scrub.set(player.getCurrentPosition(), player.getBufferedPosition(), dur, live);
        if (live) { timeLeft.setText(""); timeRight.setText("LIVE"); return; }
        timeLeft.setText(fmt(pos));
        timeRight.setText(dur > 0 ? "-" + fmt(dur - pos) : "");
        if (scrubbing) positionBubble(pos, dur);
    }

    private void positionBubble(long pos, long dur) {
        String chapter = chapterAt(pos);
        scrubBubble.setText(fmt(pos) + (speedBadge.isEmpty() ? "" : "   " + speedBadge) + (chapter.isEmpty() ? "" : "\n" + chapter));
        scrubBubble.setVisibility(View.VISIBLE);
        int[] loc = new int[2];
        scrub.getLocationInWindow(loc);
        scrubBubble.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        float x = loc[0] + scrub.headX() - scrubBubble.getMeasuredWidth() / 2f;
        x = Math.max(d(24), Math.min(root.getWidth() - scrubBubble.getMeasuredWidth() - d(24), x));
        scrubBubble.setX(x);
        scrubBubble.setY(loc[1] - scrubBubble.getMeasuredHeight() - d(10));
    }

    // ---- chapters (from IntroDB markers)

    private List<long[]> chapterList() {
        List<long[]> list = new ArrayList<>();
        list.add(new long[]{0, 0});
        if (segments != null) {
            if (segments.hasRecap()) list.add(new long[]{segments.recapStartMs, 1});
            if (segments.hasIntro()) { list.add(new long[]{segments.introStartMs, 2}); list.add(new long[]{segments.introEndMs, 3}); }
            if (segments.hasCredits()) list.add(new long[]{segments.creditsStartMs, 4});
        }
        list.sort((a, b) -> Long.compare(a[0], b[0]));
        return list;
    }
    private static final String[] CHAPTER_NAMES = {"Start", "Recap", "Intro", "Episode", "Credits"};
    private String chapterAt(long pos) {
        if (segments == null) return "";
        String name = "";
        for (long[] c : chapterList()) if (pos >= c[0]) name = CHAPTER_NAMES[(int) c[1]];
        return name;
    }
    private void updateChapters() {
        scrub.chapters.clear();
        for (long[] c : chapterList()) scrub.chapters.add(c[0]);
        scrub.invalidate();
    }

    // ---- scrubbing

    private long stepFor(int repeat) {
        if (repeat < 4) { speedBadge = ""; return 10_000; }
        if (repeat < 10) { speedBadge = "x2"; return 30_000; }
        if (repeat < 18) { speedBadge = "x4"; return 60_000; }
        speedBadge = "x8"; return 300_000;
    }

    private void scrubStep(int dir, int repeat) {
        if (isLive() || player == null || player.getDuration() <= 0) return;
        long now = System.currentTimeMillis();
        if (repeat > 0 && now - lastStepAt < 110) return;
        lastStepAt = now;
        if (!overlayVisible) showOverlay(true);
        if (!scrubbing) beginScrub();
        pendingPos = Math.max(0, Math.min(player.getDuration(), pendingPos + dir * stepFor(repeat)));
        scrub.setScrub(pendingPos);
        updateOverlay();
        handler.removeCallbacks(autoCommit);
        handler.postDelayed(autoCommit, 1300);
    }

    private void beginScrub() {
        scrubbing = true;
        badges.setVisibility(View.INVISIBLE);
        wasPlaying = player.getPlayWhenReady();
        player.pause();
        pendingPos = player.getCurrentPosition();
        scrub.requestFocus();
    }

    private void commitScrub() {
        if (!scrubbing) return;
        handler.removeCallbacks(autoCommit);
        scrubbing = false;
        badges.setVisibility(View.VISIBLE);
        scrub.setScrub(-1);
        scrubBubble.setVisibility(View.GONE); speedBadge = "";
        player.seekTo(pendingPos);
        if (wasPlaying) player.play();
        scheduleHide();
    }

    private void cancelScrub() {
        if (!scrubbing) return;
        handler.removeCallbacks(autoCommit);
        scrubbing = false;
        badges.setVisibility(View.VISIBLE);
        scrub.setScrub(-1);
        scrubBubble.setVisibility(View.GONE); speedBadge = "";
        if (wasPlaying) player.play();
        scheduleHide();
    }

    private void snapChapter(int dir) {
        List<long[]> chapters = chapterList();
        long target = pendingPos;
        if (dir > 0) { for (long[] c : chapters) if (c[0] > pendingPos + 500) { target = c[0]; break; } }
        else { for (int i = chapters.size() - 1; i >= 0; i--) if (chapters.get(i)[0] < pendingPos - 1500) { target = chapters.get(i)[0]; break; } }
        if (target == pendingPos) target = Math.max(0, Math.min(player.getDuration(), pendingPos + dir * 300_000L));
        pendingPos = target;
        scrub.setScrub(pendingPos);
        updateOverlay();
        handler.removeCallbacks(autoCommit);
        handler.postDelayed(autoCommit, 2500);
    }

    private void quickSeek(int dir) {
        if (isLive() || player == null) return;
        long dur = player.getDuration();
        long target = Math.max(0, player.getCurrentPosition() + dir * 10_000L);
        if (dur > 0) target = Math.min(dur, target);
        player.seekTo(target);
        seekToast.setText(dir > 0 ? "+10s" : "-10s");
        seekToast.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideToast);
        handler.postDelayed(hideToast, 900);
    }
    private final Runnable hideToast = () -> seekToast.setVisibility(View.GONE);

    // ------------------------------------------------------------------ keys

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        int repeat = event.getRepeatCount();

        if (bufferingScreen != null && bufferingScreen.getVisibility() == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_BACK) { if (!down) finish(); return true; }
            if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && player != null && player.getPlayerError() != null) {
                if (down) { retries = 0; triedHls = false; showBuffering("Retrying…"); player.setMediaItem(MediaItem.fromUri(channel.url)); player.prepare(); player.play(); }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (resumePrompt.getVisibility() == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_BACK) { if (!down) finish(); return true; }
            return super.dispatchKeyEvent(event);
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (down && repeat == 0) {
                if (code == KeyEvent.KEYCODE_MEDIA_PLAY) player.play();
                else if (code == KeyEvent.KEYCODE_MEDIA_PAUSE) player.pause();
                else togglePlay();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND
                || code == KeyEvent.KEYCODE_MEDIA_STEP_FORWARD || code == KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD) {
            if (down) scrubStep(code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_STEP_FORWARD ? 1 : -1, repeat);
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU) { if (down && repeat == 0) openMore(); return true; }
        if (panelOpen) {
            if (code == KeyEvent.KEYCODE_BACK) { if (!down) panelBackOne(); return true; }
            // Keep focus inside the panel: never let a D-pad press land on the controls behind it.
            int dir = code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                    : code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : code == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT : 0;
            if (dir != 0) {
                View f = getCurrentFocus();
                View next = f == null ? null : f.focusSearch(dir);
                boolean inside = false;
                for (android.view.ViewParent v = next == null ? null : next.getParent(); v != null; v = v.getParent()) if (v == panel) { inside = true; break; }
                if (!inside) return true;
            }
            return super.dispatchKeyEvent(event);
        }
        boolean center = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER;
        if (center && skipButton.getVisibility() == View.VISIBLE && (!overlayVisible || getCurrentFocus() == skipButton || getCurrentFocus() == null)) {
            if (down && repeat == 0) doSkip();
            return true;
        }
        if (!overlayVisible) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) quickSeek(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP: if (down) showOverlay(true); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: if (down) showOverlay(false); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (down && repeat == 0) { if (nextCard.getVisibility() == View.VISIBLE) stepItem(1); else showOverlay(false); }
                    return true;
                case KeyEvent.KEYCODE_BACK:
                    if (!down) {
                        if (nextCard.getVisibility() == View.VISIBLE) { nextDismissed = true; nextCard.setVisibility(View.GONE); }
                        else finish();
                    }
                    return true;
                default: break;
            }
            return super.dispatchKeyEvent(event);
        }
        // overlay visible
        if (down) scheduleHide();
        if (code == KeyEvent.KEYCODE_BACK) {
            if (!down) { if (scrubbing) cancelScrub(); else hideOverlay(); }
            return true;
        }
        View focused = getCurrentFocus();
        if (focused == scrub && !isLive()) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) scrubStep(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1, repeat);
                return true;
            }
            if (scrubbing && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) {
                if (down) snapChapter(code == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1);
                return true;
            }
            if (center) { if (down && repeat == 0) { if (scrubbing) commitScrub(); else togglePlay(); } return true; }
            if (code == KeyEvent.KEYCODE_DPAD_UP) return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_PAGE_UP) { stepItem(-1); return true; }
        if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_PAGE_DOWN) { stepItem(1); return true; }
        return super.onKeyDown(keyCode, event);
    }

    // ------------------------------------------------------------------ periodic work

    private void onTick() {
        if (player == null) return;
        if (isInPictureInPictureMode()) { bottom.setVisibility(View.GONE); nextCard.setVisibility(View.GONE); skipButton.setVisibility(View.GONE); return; }
        if (overlayVisible) updateOverlay();
        updateSkip();
        updateNextCard();
        long now = System.currentTimeMillis();
        if (pausedSince > 0 && now - pausedSince > 5000 && !isLive() && !scrubbing && !panelOpen
                && infoCard.getVisibility() != View.VISIBLE && bufferingScreen.getVisibility() != View.VISIBLE) showInfoCard();
        if (panelOpen && infoCard.getVisibility() == View.VISIBLE) infoCard.setVisibility(View.GONE);
        if (infoCard.getVisibility() == View.VISIBLE) updateInfoCard();
        if (now - lastLogged > 10000 && player != null && player.isPlaying()) { lastLogged = now; WatchLog.record(this, channel, player.getCurrentPosition(), player.getDuration()); }
        if (now - lastSession > 2000) { lastSession = now; updateSession(); }
    }
    private long lastSession, lastLogged;

    private void showInfoCard() { infoCard.setVisibility(View.VISIBLE); updateInfoCard(); }
    private void updateInfoCard() {
        long dur = Math.max(0, player.getDuration()), pos = player.getCurrentPosition();
        infoTime.setText(dur > 0 ? fmt(pos) + " of " + fmt(dur) + " · " + fmt(dur - pos) + " left" : fmt(pos));
        android.graphics.drawable.LayerDrawable bar = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                Ui.background(0x33FFFFFF, d(3)),
                new android.graphics.drawable.ClipDrawable(Ui.background(Ui.TEXT, d(3)), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)});
        bar.getDrawable(1).setLevel(dur > 0 ? (int) (10000L * pos / dur) : 0);
        infoProgress.setBackground(bar);
    }

    // ---- skip markers

    private void updateSkip() {
        if (segments == null || isLive() || overlayVisible && panelOpen) { skipButton.setVisibility(View.GONE); return; }
        long pos = player.getCurrentPosition();
        String kind = "";
        if (segments.hasRecap() && pos >= segments.recapStartMs && pos < segments.recapEndMs - 1000) kind = "recap";
        else if (segments.hasIntro() && pos >= segments.introStartMs && pos < segments.introEndMs - 1000) kind = "intro";
        else if (segments.hasCredits() && pos >= segments.creditsStartMs && player.getDuration() > 0 && !hasNext()) kind = "credits";
        if (kind.isEmpty()) { skipKind = ""; skipButton.setVisibility(View.GONE); return; }
        if (!kind.equals(skipKind)) { skipKind = kind; skipShownAt = System.currentTimeMillis(); }
        if (kind.equals(skipDismissed)) { skipButton.setVisibility(View.GONE); return; }
        if (System.currentTimeMillis() - skipShownAt > SKIP_VISIBLE_MS) { skipDismissed = kind; skipButton.setVisibility(View.GONE); return; }
        if (skipButton.getVisibility() != View.VISIBLE) {
            skipButton.setText(kind.equals("recap") ? "Skip Recap" : kind.equals("intro") ? "Skip Intro"
                    : channel.kind.equals("movie") ? "Finish film" : "Skip credits");
            skipButton.setVisibility(View.VISIBLE);
            skipButton.requestFocus();
        }
    }

    private void doSkip() {
        if (player == null || segments == null) return;
        if (skipKind.equals("credits")) { long dur = player.getDuration(); player.seekTo(dur > 0 ? dur : 0); finish(); }
        else if (skipKind.equals("recap")) player.seekTo(segments.recapEndMs);
        else player.seekTo(segments.introEndMs);
        skipDismissed = skipKind;
        skipButton.setVisibility(View.GONE);
    }

    // ---- next episode card

    private void updateNextCard() {
        if (!hasNext() || nextDismissed || player.getDuration() <= 0) { nextCard.setVisibility(View.GONE); return; }
        long remaining = player.getDuration() - player.getCurrentPosition();
        if (remaining > NEXT_CARD_MS || remaining < 0) { nextCard.setVisibility(View.GONE); return; }
        if (nextCard.getVisibility() != View.VISIBLE) {
            nextText.setText(episodes.get(episodeIndex() + 1).name);
            nextCard.setVisibility(View.VISIBLE);
        }
        ring.set(remaining / (float) NEXT_CARD_MS, String.valueOf((remaining + 999) / 1000));
        if (remaining < 600) stepItem(1);
    }

    // ------------------------------------------------------------------ panels

    private static final class Row {
        final String label; final boolean checked; final boolean chevron; final Runnable action;
        Row(String label, boolean checked, boolean chevron, Runnable action) { this.label = label; this.checked = checked; this.chevron = chevron; this.action = action; }
    }

    private void openPanel(String title, List<Row> rows, Runnable parent) {
        if (!panelOpen) { panelOpen = true; handler.removeCallbacks(hideRun); }
        panelBack.clear();
        if (parent != null) panelBack.push(parent);
        panelTitle.setText(title);
        panelList.removeAllViews();
        View focusTarget = null;
        for (Row r : rows) {
            LinearLayout row = Ui.row(this);
            row.setPadding(d(16), 0, d(12), 0);
            row.setMinimumHeight(d(52));
            row.setFocusable(true); row.setClickable(true);
            rowState(row, false);
            TextView label = Ui.text(this, r.label, 16, Ui.TEXT);
            label.setSingleLine(true); label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(label, new LinearLayout.LayoutParams(0, d(52), 1));
            if (r.checked) row.addView(Ui.icon(this, R.drawable.ic_check, 22, Ui.TEXT));
            else if (r.chevron) row.addView(Ui.icon(this, R.drawable.ic_chevron, 22, Ui.MUTED));
            row.setOnFocusChangeListener((v, f) -> rowState(row, f));
            row.setOnClickListener(v -> r.action.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, d(52));
            lp.topMargin = d(4);
            panelList.addView(row, lp);
            if (focusTarget == null || r.checked) focusTarget = r.checked ? row : focusTarget == null ? row : focusTarget;
        }
        panelDim.setVisibility(View.VISIBLE);
        if (panel.getVisibility() != View.VISIBLE) {
            panel.setVisibility(View.VISIBLE);
            panel.setTranslationX(panel.getWidth() > 0 ? panel.getWidth() : d(400));
            panel.animate().translationX(0).setDuration(200).start();
        }
        if (panelFocusIndex >= 0 && panelFocusIndex < panelList.getChildCount()) panelList.getChildAt(panelFocusIndex).requestFocus();
        else if (focusTarget != null) focusTarget.requestFocus();
        panelFocusIndex = -1;
    }

    private void rowState(LinearLayout row, boolean focused) {
        row.setBackground(Ui.background(focused ? Ui.TEXT : Color.TRANSPARENT, d(12)));
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (v instanceof TextView) ((TextView) v).setTextColor(focused ? Ui.BG : Ui.TEXT);
            else if (v instanceof ImageView) ((ImageView) v).setColorFilter(focused ? Ui.BG : Ui.TEXT);
        }
    }

    private void panelBackOne() {
        if (!panelBack.isEmpty()) { panelBack.pop().run(); return; }
        closePanel();
    }

    private void closePanel() {
        panelOpen = false;
        panelBack.clear();
        panelDim.setVisibility(View.GONE);
        panel.animate().translationX(panel.getWidth()).setDuration(160).withEndAction(() -> { if (!panelOpen) panel.setVisibility(View.GONE); }).start();
        if (overlayVisible) { btnPlay.requestFocus(); scheduleHide(); }
    }

    private void openMore() {
        if (!overlayVisible) showOverlay(false);
        List<Row> rows = new ArrayList<>();
        rows.add(new Row("Captions", false, true, () -> openTracks(C.TRACK_TYPE_TEXT, this::openMore)));
        rows.add(new Row("Audio and language", false, true, () -> openTracks(C.TRACK_TYPE_AUDIO, this::openMore)));
        if (!isLive()) rows.add(new Row("Speed", false, true, () -> openSpeed(this::openMore)));
        rows.add(new Row("Quality", false, true, () -> openTracks(C.TRACK_TYPE_VIDEO, this::openMore)));
        rows.add(new Row("Caption size", false, true, () -> openCaptionSize(this::openMore)));
        rows.add(new Row("Stream info", false, true, () -> openStreamInfo(this::openMore)));
        if (isLive()) rows.add(new Row("Live format: " + (useHls() ? "HLS" : "Standard (TS)") + " · change", false, false, () -> {
            getSharedPreferences("player", MODE_PRIVATE).edit().putBoolean("live_hls", !useHls()).apply();
            closePanel();
            Toast.makeText(this, useHls() ? "Using HLS for live channels" : "Using standard TS for live channels", Toast.LENGTH_SHORT).show();
            play(channel, false);
        }));
        if (!isLive()) {
            Channel current = channel;
            Downloads.Item item = Downloads.find(this, current.key());
            String label = item == null ? "Download for later" : item.state == Downloads.DONE ? "Downloaded ✓" : "In Downloads";
            rows.add(new Row(label, false, false, () -> {
                closePanel();
                List<Playlist> playlists = history == null ? new Library(this, false).playlists : history.playlists;
                Toast.makeText(this, Downloads.add(this, current, playlists), Toast.LENGTH_LONG).show();
            }));
        }
        if (!isLive()) rows.add(new Row("Start over", false, false, () -> { player.seekTo(0); closePanel(); }));
        openPanel("More", rows, null);
    }

    private void openStreamInfo(Runnable parent) {
        List<Row> rows = new ArrayList<>();
        Format v = player.getVideoFormat(), a = player.getAudioFormat();
        if (v != null) {
            String rate = v.bitrate > 0 ? String.format(Locale.US, " · %.1f Mbps", v.bitrate / 1e6) : "";
            rows.add(new Row("Video  " + v.width + "x" + v.height + (v.frameRate > 0 ? " " + Math.round(v.frameRate) + "fps" : "") + " · " + String.valueOf(v.sampleMimeType).replace("video/", "") + rate, false, false, () -> { }));
        }
        if (a != null) rows.add(new Row("Audio  " + String.valueOf(a.sampleMimeType).replace("audio/", "") + (a.channelCount > 0 ? " · " + a.channelCount + " ch" : ""), false, false, () -> { }));
        rows.add(new Row("Network speed  " + (bandwidthBps > 0 ? String.format(Locale.US, "%.1f Mbps", bandwidthBps / 1e6) : "measuring…"), false, false, () -> { }));
        rows.add(new Row("Buffered ahead  " + String.format(Locale.US, "%.1f s", player.getTotalBufferedDuration() / 1000.0), false, false, () -> { }));
        rows.add(new Row("Stalls this session  " + rebuffers, false, false, () -> { }));
        rows.add(new Row("Dropped frames  " + droppedFrames, false, false, () -> { }));
        rows.add(new Row("Refresh", false, false, () -> { panelFocusIndex = 6; openStreamInfo(parent); }));
        openPanel("Stream info", rows, parent);
    }

    private void openSpeed(Runnable parent) {
        float[] speeds = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
        List<Row> rows = new ArrayList<>();
        for (float s : speeds) {
            String label = (s == 1f ? "Normal" : s + "x");
            rows.add(new Row(label, Math.abs(player.getPlaybackParameters().speed - s) < 0.01f, false, () -> { player.setPlaybackSpeed(s); openSpeed(parent); }));
        }
        openPanel("Speed", rows, parent);
    }

    private void openCaptionSize(Runnable parent) {
        String[] names = {"Small", "Medium", "Large", "Extra large"};
        float[] scales = {0.8f, 1f, 1.3f, 1.7f};
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            float sc = scales[i];
            rows.add(new Row(names[i], Math.abs(captionScale - sc) < 0.01f, false, () -> {
                captionScale = sc;
                if (playerView.getSubtitleView() != null) playerView.getSubtitleView().setFractionalTextSize(0.0533f * sc);
                captionView.setTextSize(26 * sc);
                openCaptionSize(parent);
            }));
        }
        openPanel("Caption size", rows, parent);
    }

    private void openTracks(int type, Runnable parent) {
        if (!overlayVisible) showOverlay(false);
        Tracks tracks = player.getCurrentTracks();
        boolean overridden = false;
        for (TrackSelectionOverride o : player.getTrackSelectionParameters().overrides.values())
            if (o.getType() == type) overridden = true;
        boolean textOff = type == C.TRACK_TYPE_TEXT && player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
        List<Row> rows = new ArrayList<>();
        String title = type == C.TRACK_TYPE_TEXT ? "Captions" : type == C.TRACK_TYPE_AUDIO ? "Audio and language" : "Quality";
        if (type == C.TRACK_TYPE_TEXT) {
            boolean anySelected = false;
            for (Tracks.Group g : tracks.getGroups()) if (g.getType() == type && g.isSelected()) anySelected = true;
            if (ownSubs != null) rows.add(new Row("Downloaded subtitles", ownSubsOn, false, () -> {
                ownSubsOn = true;
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
                openTracks(type, parent);
            }));
            rows.add(new Row("Off", !ownSubsOn && (textOff || !anySelected), false, () -> {
                ownSubsOn = false; captionView.setVisibility(View.GONE);
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
                openTracks(type, parent);
            }));
        } else if (type == C.TRACK_TYPE_VIDEO) {
            rows.add(new Row("Auto", !overridden, false, () -> {
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build());
                openTracks(type, parent);
            }));
        }
        java.util.Map<String, Integer> seen = new java.util.HashMap<>(), totals = new java.util.HashMap<>();
        for (Tracks.Group g0 : tracks.getGroups()) if (g0.getType() == type)
            for (int i0 = 0; i0 < g0.length; i0++) if (g0.isTrackSupported(i0)) totals.merge(trackLabel(g0.getTrackFormat(i0), type), 1, Integer::sum);
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != type) continue;
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                int index = i;
                Format f = g.getTrackFormat(i);
                boolean selected = g.isTrackSelected(i) && !(type == C.TRACK_TYPE_VIDEO && !overridden) && !textOff && !(type == C.TRACK_TYPE_TEXT && ownSubsOn);
                String base = trackLabel(f, type);
                int n = seen.merge(base, 1, Integer::sum);
                String label = totals.get(base) != null && totals.get(base) > 1 ? base + " " + n : base;
                rows.add(new Row(label, selected, false, () -> {
                    androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon()
                            .setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), index));
                    if (type == C.TRACK_TYPE_TEXT) { b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false); ownSubsOn = false; captionView.setVisibility(View.GONE); }
                    player.setTrackSelectionParameters(b.build());
                    openTracks(type, parent);
                }));
            }
        }
        if (type == C.TRACK_TYPE_TEXT) {
            if (!isLive()) rows.add(new Row("Caption delay  " + fmtDelay(subDelayMs), false, true, () -> {
                if (ownSubs == null) { Toast.makeText(this, "Delay and auto-sync work with downloaded subtitles. Use Find subtitles.", Toast.LENGTH_LONG).show(); return; }
                openDelay(() -> openTracks(type, parent));
            }));
            if (!isLive()) rows.add(new Row("Auto-sync captions", false, false, () -> runAutoSync(null)));
            rows.add(new Row("Caption size", false, true, () -> openCaptionSize(() -> openTracks(type, parent))));
            rows.add(new Row("Find subtitles…", false, false, () -> { closePanel(); searchSubtitles(isLive()); }));
            if (savedSubtitle(channel).exists())
                rows.add(new Row("Remove downloaded subtitles", false, false, () -> {
                    File f = savedSubtitle(channel); if (f.exists()) f.delete();
                    ownSubs = null; ownSubsOn = false; captionView.setVisibility(View.GONE);
                    subPrefs().edit().remove("delay." + channel.key()).apply();
                    closePanel();
                }));
        }
        if (rows.size() == (type == C.TRACK_TYPE_VIDEO || type == C.TRACK_TYPE_TEXT ? 1 : 0))
            rows.add(new Row("Nothing else available for this stream", false, false, () -> { }));
        openPanel(title, rows, parent);
    }

    private String trackLabel(Format f, int type) {
        StringBuilder sb = new StringBuilder();
        if (type == C.TRACK_TYPE_VIDEO) {
            sb.append(f.height > 0 ? f.height + "p" : "Video");
            if (f.frameRate > 30) sb.append(Math.round(f.frameRate));
            if (isHdr(f)) sb.append(" · HDR");
            return sb.toString();
        }
        String lang = f.language == null || f.language.equals("und") ? "" : new Locale(f.language).getDisplayLanguage();
        if (!lang.isEmpty()) sb.append(lang);
        if (f.label != null && !f.label.isEmpty() && !f.label.equalsIgnoreCase(lang)) sb.append(sb.length() > 0 ? " · " : "").append(f.label);
        if (type == C.TRACK_TYPE_AUDIO) {
            if (f.channelCount == 6) sb.append(" · 5.1"); else if (f.channelCount == 8) sb.append(" · 7.1"); else if (f.channelCount == 2) sb.append(" · Stereo");
            String fmt = audioFormatName(f);
            if (!fmt.isEmpty()) sb.append(" · ").append(fmt);
        }
        return sb.length() == 0 ? "Track" : sb.toString();
    }

    private static boolean isHdr(Format f) {
        return f.colorInfo != null && (f.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084 || f.colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG);
    }
    private static String audioFormatName(Format f) {
        String m = f.sampleMimeType == null ? "" : f.sampleMimeType;
        if (m.equals(MimeTypes.AUDIO_E_AC3_JOC)) return "Dolby Atmos";
        if (m.equals(MimeTypes.AUDIO_E_AC3) || m.equals(MimeTypes.AUDIO_AC3)) return "Dolby Digital";
        if (m.equals(MimeTypes.AUDIO_DTS) || m.equals(MimeTypes.AUDIO_DTS_HD)) return "DTS";
        return "";
    }

    private void updateBadges(Tracks tracks) {
        badges.removeAllViews();
        List<String> names = new ArrayList<>();
        boolean cc = false;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() == C.TRACK_TYPE_TEXT && g.length > 0) cc = true;
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSelected(i)) continue;
                Format f = g.getTrackFormat(i);
                if (g.getType() == C.TRACK_TYPE_VIDEO) {
                    if (f.height >= 2160) names.add("4K"); else if (f.height >= 1080) names.add("FHD"); else if (f.height >= 720) names.add("HD");
                    if (MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType)) names.add("Dolby Vision"); else if (isHdr(f)) names.add("HDR");
                } else if (g.getType() == C.TRACK_TYPE_AUDIO) {
                    String a = audioFormatName(f);
                    if (!a.isEmpty() && !names.contains(a)) names.add(a);
                }
            }
        }
        if (cc) names.add("CC");
        for (String n : names) {
            TextView b = Ui.badge(this, n, Ui.TEXT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = d(8);
            badges.addView(b, lp);
        }
    }

    // ------------------------------------------------------------------ subtitles (OpenSubtitles)

    private File savedSubtitle(Channel c) {
        return new File(new File(getFilesDir(), "subs"), c.key().replaceAll("[^A-Za-z0-9]", "_") + ".srt");
    }
    private MediaItem.SubtitleConfiguration subtitleConfig(File f) {
        return new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(f)).setMimeType(MimeTypes.APPLICATION_SUBRIP)
                .setLanguage(settings.subtitleLanguage()).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build();
    }
    private void applySubtitle(File f) {
        if (player == null) return;
        loadOwnSubs(channel);
    }

    private android.content.SharedPreferences subPrefs() { return getSharedPreferences("subtitles", MODE_PRIVATE); }

    /** Loads the downloaded subtitles for this title (if any) and turns our own caption rendering on. */
    private void loadOwnSubs(Channel c) {
        ownSubs = null; ownSubsOn = false; subDelayMs = 0;
        if (captionView != null) captionView.setVisibility(View.GONE);
        File saved = savedSubtitle(c);
        if (!saved.exists()) return;
        try {
            SrtSubtitles parsed = SrtSubtitles.parse(saved);
            if (parsed.cues.isEmpty()) return;
            ownSubs = parsed; ownSubsOn = true;
            subDelayMs = subPrefs().getLong("delay." + c.key(), 0);
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
        } catch (Exception e) { android.util.Log.i("OpenWave", "Could not read subtitles: " + e.getClass().getSimpleName()); }
    }

    private void updateCaption() {
        if (captionView == null || player == null) return;
        if (!ownSubsOn || ownSubs == null || isLive() || bufferingScreen.getVisibility() == View.VISIBLE || resumePrompt.getVisibility() == View.VISIBLE) {
            captionView.setVisibility(View.GONE); return;
        }
        SrtSubtitles.Cue cue = ownSubs.at(player.getCurrentPosition(), subDelayMs);
        if (cue == null) { captionView.setVisibility(View.GONE); return; }
        if (!cue.text.contentEquals(captionView.getText())) captionView.setText(cue.text);
        captionView.setTranslationY(overlayVisible ? -d(230) : 0);
        captionView.setVisibility(View.VISIBLE);
    }

    private static String fmtDelay(long ms) {
        return String.format(Locale.US, "%s%.1fs", ms >= 0 ? "+" : "-", Math.abs(ms) / 1000.0);
    }

    private void setSubDelay(long ms) {
        subDelayMs = Math.max(-60000, Math.min(60000, ms));
        subPrefs().edit().putLong("delay." + channel.key(), subDelayMs).apply();
    }

    private void openDelay(Runnable parent) {
        long[][] steps = {{-100, 0}, {100, 0}, {-500, 0}, {500, 0}, {-1000, 0}, {1000, 0}};
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < steps.length; i++) {
            long step = steps[i][0]; int idx = i;
            String label = (step < 0 ? "Captions earlier  " : "Captions later  ") + String.format(Locale.US, "%.1fs", Math.abs(step) / 1000.0);
            rows.add(new Row(label, false, false, () -> { setSubDelay(subDelayMs + step); panelFocusIndex = idx; openDelay(parent); }));
        }
        rows.add(new Row("Reset to 0", false, false, () -> { setSubDelay(0); panelFocusIndex = steps.length; openDelay(parent); }));
        openPanel("Caption delay  " + fmtDelay(subDelayMs), rows, parent);
    }

    /** Listens to the audio played so far and picks the delay at which captions best match the speech. */
    private void runAutoSync(Runnable parent) {
        if (ownSubs == null) { Toast.makeText(this, "Auto-sync works with downloaded subtitles. Find them on OpenSubtitles first.", Toast.LENGTH_LONG).show(); return; }
        closePanel();
        Toast.makeText(this, "Listening to the dialogue…", Toast.LENGTH_SHORT).show();
        SrtSubtitles subs = ownSubs; Channel target = channel;
        io.execute(() -> {
            SubtitleAligner.Result res = SubtitleAligner.align(tap, subs);
            runOnUiThread(() -> {
                if (channel != target) return;
                if (res.confident) {
                    setSubDelay(res.delayMs);
                    Toast.makeText(this, "Captions moved " + fmtDelay(res.delayMs) + " (matched " + res.seconds + " s of dialogue)", Toast.LENGTH_LONG).show();
                } else Toast.makeText(this, res.problem, Toast.LENGTH_LONG).show();
            });
        });
    }

    private static final class SubChoice {
        String label; String source;
        FreeSubtitles.Result free; OpenSubtitles.Result account;
    }

    private void searchSubtitles(boolean live) {
        if (live) { Toast.makeText(this, "Subtitle search is for films and episodes", Toast.LENGTH_LONG).show(); return; }
        Channel target = channel;
        Toast.makeText(this, "Searching for subtitles…", Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            List<SubChoice> choices = new ArrayList<>();
            String problem = "";
            TitleInfo info = TitleInfo.of(target);
            String imdb = Cinemeta.imdbId(this, info);
            try {
                for (FreeSubtitles.Result r : FreeSubtitles.search(info, imdb, settings.subtitleLanguage())) {
                    SubChoice c = new SubChoice(); c.free = r; c.source = "Free";
                    c.label = r.release + "  ·  Free"; choices.add(c);
                }
            } catch (Exception e) { problem = String.valueOf(e.getMessage()); }
            OpenSubtitles api = null;
            if (settings.openSubtitlesConfigured()) {
                try {
                    api = new OpenSubtitles(settings);
                    for (OpenSubtitles.Result r : api.search(info, imdb)) {
                        SubChoice c = new SubChoice(); c.account = r; c.source = "OpenSubtitles";
                        c.label = r.release + "  ·  OpenSubtitles  ·  " + r.downloads + " downloads" + (r.hearingImpaired ? "  ·  HI" : "");
                        choices.add(c);
                    }
                } catch (Exception e) { if (problem.isEmpty()) problem = String.valueOf(e.getMessage()); }
            }
            OpenSubtitles account = api; String err = problem;
            runOnUiThread(() -> pickSubtitle(account, target, choices, err));
        });
    }

    private void pickSubtitle(OpenSubtitles api, Channel target, List<SubChoice> choices, String problem) {
        if (choices.isEmpty()) {
            Toast.makeText(this, problem.isEmpty() ? "No subtitles found for this title" : problem, Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = choices.get(i).label;
        new AlertDialog.Builder(this).setTitle("Subtitles").setItems(labels, (dlg, which) -> {
            Toast.makeText(this, "Downloading subtitle…", Toast.LENGTH_SHORT).show();
            SubChoice pick = choices.get(which);
            io.execute(() -> {
                try {
                    String name = target.key().replaceAll("[^A-Za-z0-9]", "_");
                    File f = pick.free != null ? FreeSubtitles.download(this, pick.free, name) : api.download(this, pick.account, name);
                    runOnUiThread(() -> {
                        if (channel != target) return;
                        applySubtitle(f);
                        Toast.makeText(this, pick.account != null && api.remaining >= 0 ? "Subtitle loaded · " + api.remaining + " downloads left today" : "Subtitle loaded", Toast.LENGTH_LONG).show();
                    });
                } catch (Exception e) { runOnUiThread(() -> Toast.makeText(this, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show()); }
            });
        }).setNegativeButton("Cancel", null).show();
    }

    // ------------------------------------------------------------------ media session, watch next, PiP

    private void buildSession() {
        session = new MediaSession(this, "OpenWaveTV");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (player != null) player.play(); }
            @Override public void onPause() { if (player != null) player.pause(); }
            @Override public void onStop() { finish(); }
            @Override public void onSeekTo(long pos) { if (player != null && !isLive()) player.seekTo(pos); }
            @Override public void onFastForward() { if (player != null && !isLive()) player.seekTo(player.getCurrentPosition() + 30000); }
            @Override public void onRewind() { if (player != null && !isLive()) player.seekTo(Math.max(0, player.getCurrentPosition() - 30000)); }
            @Override public void onSkipToNext() { stepItem(1); }
            @Override public void onSkipToPrevious() { stepItem(-1); }
        });
        session.setActive(true);
    }

    private void updateSession() {
        if (session == null || player == null || channel == null) return;
        int st = player.getPlaybackState();
        int state = st == Player.STATE_BUFFERING ? PlaybackState.STATE_BUFFERING
                : st == Player.STATE_ENDED ? PlaybackState.STATE_STOPPED
                : player.getPlayWhenReady() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if (!isLive()) actions |= PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND;
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions)
                .setState(state, isLive() ? PlaybackState.PLAYBACK_POSITION_UNKNOWN : player.getCurrentPosition(), player.getPlaybackParameters().speed).build());
        long dur = player.getDuration();
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, channel.name)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, channel.group)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, dur > 0 ? dur : -1).build());
    }

    @Override public void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (player != null && player.getPlayWhenReady() && Build.VERSION.SDK_INT >= 26 && !isFinishing()) {
            try {
                enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(16, 9)).build());
            } catch (Exception ignored) { }
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean inPip, Configuration config) {
        super.onPictureInPictureModeChanged(inPip, config);
        if (inPip) { bottom.setVisibility(View.GONE); overlayVisible = false; closePanelQuiet(); }
    }

    private void closePanelQuiet() { panelOpen = false; panel.setVisibility(View.GONE); panelDim.setVisibility(View.GONE); }

    @Override protected void onStop() {
        super.onStop();
        if (isInPictureInPictureMode()) return;
        userStopped = true;
        saveProgress();
        if (player != null) player.pause();
    }

    private void saveProgress() {
        if (player == null || history == null || channel == null) return;
        // While "Resume or start over" is still on screen nothing has been watched: keep the saved place.
        if (resumePrompt.getVisibility() == View.VISIBLE) return;
        WatchLog.record(this, channel, player.getCurrentPosition(), player.getDuration());
        long position = player.getCurrentPosition();
        long duration = player.getDuration();
        boolean finished = duration > 0 && position >= duration - 10000;
        history.updateProgress(channel, finished ? 0 : position);
        if (!isLive() && duration > 0) WatchNext.update(this, channel, finished ? -1 : position, duration);
    }

    @Override protected void onStart() {
        super.onStart();
        userStopped = false;
        if (player != null && resumePrompt.getVisibility() != View.VISIBLE) player.play();
        handler.removeCallbacks(tick); handler.post(tick);
        handler.removeCallbacks(subTick); handler.post(subTick);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        io.shutdownNow();
        if (session != null) { session.setActive(false); session.release(); }
        if (player != null) { player.release(); player = null; }
        Downloads.setStreaming(this, false); // the provider connection is free again
    }
}
