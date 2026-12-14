package com.local.bilimusic;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 播放页：圆形旋转唱片，点一下切到滚动歌词。
 *
 * 封面与歌词都来自 QQ 音乐（官方那份），音源仍是 B 站。
 */
public class NowPlayingActivity extends Activity {

    private static final int BG = 0xFF0F1115;
    private static final int TEXT = 0xFFEDEFF3;
    private static final int SUB = 0xFF9AA3B2;
    private static final int ACCENT = 0xFFFB7299;

    public static final String EXTRA_BVID = "bvid";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_ARTIST = "artist";
    public static final String EXTRA_ONLINE = "online";
    public static final String EXTRA_PATH = "path";
    public static final String EXTRA_DURATION = "duration";
    public static final String EXTRA_PIC = "pic";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    private String bvid = "";
    private String title = "";
    private String artist = "";
    private boolean online = true;
    private String path = "";
    private String album = "";
    private int durationSec = 0;
    private String pic = "";

    private VinylView vinyl;
    private LyricsView lyrics;
    private FrameLayout stage;
    private TextView titleView, artistView, elapsedView, totalView, badgeView;
    private TextView modeBtn;
    private TextView favBtn;
    private TextView playBtn;
    private TextView modeChip;
    private TextView hoverPill;
    private TextView queueBtn;
    private View queueOverlay;
    private LinearLayout queueList;
    private TextView queueTitle;
    private int builtQueueIndex = -1;
    private int builtQueueSize = -1;
    private int queueMaxH;
    private SeekBar seek;
    private boolean lyricsMode = false;
    private boolean userSeeking = false;
    private boolean lyricLoaded = false;
    private volatile boolean qqCoverDone = false;
    private boolean switching = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        bvid = getIntent().getStringExtra(EXTRA_BVID);
        if (bvid == null) {
            bvid = "";
        }
        title = orEmpty(getIntent().getStringExtra(EXTRA_TITLE));
        artist = orEmpty(getIntent().getStringExtra(EXTRA_ARTIST));
        online = getIntent().getBooleanExtra(EXTRA_ONLINE, true);
        path = orEmpty(getIntent().getStringExtra(EXTRA_PATH));
        durationSec = getIntent().getIntExtra(EXTRA_DURATION, 0);
        pic = orEmpty(getIntent().getStringExtra(EXTRA_PIC));

        // 本地文件优先用 MP3 里的 ID3：下载时已经把 QQ 官方元数据写进去了
        // （晴天 / 周杰伦 / 叶惠美），比 B 站标题「【Hi-Res无损】｜《晴天》- 周杰伦
        // -'故事的小黄花'」干净得多。播放页拿这个干净标题再去匹配歌词，
        // 命中率也高得多。
        if (path.length() > 0) {
            try {
                android.media.MediaMetadataRetriever mm =
                        new android.media.MediaMetadataRetriever();
                mm.setDataSource(path);
                String t = mm.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_TITLE);
                String a = mm.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST);
                String al = mm.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM);
                mm.release();
                if (t != null && t.trim().length() > 0) {
                    title = t.trim();
                }
                if (a != null && a.trim().length() > 0) {
                    artist = a.trim();
                }
                if (al != null && al.trim().length() > 0) {
                    album = al.trim();
                }
            } catch (Throwable ignored) {
            }
        }

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        buildUi();
        startTicker();
        loadCoverAndLyrics();
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    /** 歌手 · 专辑。专辑来自 MP3 ID3，没有就只显示歌手。 */
    private String subtitle() {
        if (artist.length() == 0) {
            return album.length() == 0 ? "" : album;
        }
        return album.length() == 0 ? artist : artist + " · " + album;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(20), dp(14), dp(20), dp(18));

        // ---- 顶部：返回 + 来源标记 ----
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView back = new TextView(this);
        back.setText("⌄");
        back.setTextSize(26);
        back.setTextColor(TEXT);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(4), 0, dp(14), 0);
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                finish();
            }
        });
        top.addView(back);

        badgeView = new TextView(this);
        badgeView.setText("正在播放");
        badgeView.setTextSize(12);
        badgeView.setTextColor(SUB);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        badgeView.setGravity(Gravity.CENTER);
        top.addView(badgeView, blp);

        // 顶栏右侧：唱片 / 歌词 切换。只靠点唱片切换没人发现得了。
        modeBtn = new TextView(this);
        modeBtn.setText("歌词");
        modeBtn.setTextSize(12);
        modeBtn.setTextColor(TEXT);
        modeBtn.setGravity(Gravity.CENTER);
        modeBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        android.graphics.drawable.GradientDrawable mbg =
                new android.graphics.drawable.GradientDrawable();
        mbg.setCornerRadius(dp(14));
        mbg.setColor(0xFF23262E);
        mbg.setStroke(dp(1), 0xFF3A3F4B);
        modeBtn.setBackground(mbg);
        modeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                setLyricsMode(!lyricsMode);
            }
        });
        top.addView(modeBtn);

        // 顶栏右侧：播放列表。列表循环时最想知道"这一串到底是什么、我排到第几首"。
        queueBtn = new TextView(this);
        queueBtn.setText("列表");
        queueBtn.setTextSize(14);
        queueBtn.setTextColor(TEXT);
        queueBtn.setGravity(Gravity.CENTER);
        queueBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        android.graphics.drawable.GradientDrawable qbg =
                new android.graphics.drawable.GradientDrawable();
        qbg.setCornerRadius(dp(14));
        qbg.setColor(0xFF23262E);
        qbg.setStroke(dp(1), 0xFF3A3F4B);
        queueBtn.setBackground(qbg);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.leftMargin = dp(8);
        queueBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openQueue();
            }
        });
        top.addView(queueBtn, qlp);
        root.addView(top);

        // ---- 舞台：唱片 / 歌词 ----
        stage = new FrameLayout(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(6);
        root.addView(stage, slp);

        vinyl = new VinylView(this);
        stage.addView(vinyl, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        vinyl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                setLyricsMode(true);
            }
        });

        lyrics = new LyricsView(this);
        lyrics.setVisibility(View.GONE);
        // 点歌词行 = 跳到那一句（QQ 音乐 / 网易云 的做法）。
        // 切回唱片走顶栏按钮或返回键——不能再占用点击手势。
        lyrics.setOnLineTap(new LyricsView.OnLineTap() {
            public void onLineTap(long timeMs, int i) {
                PlayerService.seekTo(NowPlayingActivity.this, (int) timeMs);
                seek.setProgress(durationSec > 0
                        ? (int) (timeMs * 1000 / (durationSec * 1000L)) : 0);
                elapsedView.setText(fmt((int) timeMs));
            }
        });
        stage.addView(lyrics, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 悬停歌词时浮出来的「回到当前」，网易云同款。
        // 一开始拖歌词就出现，想回去了点它；不点就停在原地，不会自己弹回去。
        hoverPill = new TextView(this);
        hoverPill.setText("回到当前");
        hoverPill.setTextSize(11);
        hoverPill.setTextColor(TEXT);
        hoverPill.setGravity(Gravity.CENTER);
        hoverPill.setPadding(dp(14), dp(7), dp(14), dp(7));
        android.graphics.drawable.GradientDrawable hpg =
                new android.graphics.drawable.GradientDrawable();
        hpg.setCornerRadius(dp(99));
        hpg.setColor(0xCC23262E);
        hpg.setStroke(dp(1), ACCENT);
        hoverPill.setBackground(hpg);
        hoverPill.setVisibility(View.GONE);
        hoverPill.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                lyrics.backToCurrent();
                refreshHoverPill();
            }
        });
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(8);
        stage.addView(hoverPill, hlp);

        lyrics.setOnHoverChange(new LyricsView.OnHoverChange() {
            public void onHoverChange(boolean hovering) {
                refreshHoverPill();
            }
        });

        // ---- 曲名 / 歌手 ----
        titleView = new TextView(this);
        titleView.setText(title.length() == 0 ? "未知曲目" : title);
        titleView.setTextSize(17);
        titleView.setTextColor(TEXT);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setGravity(Gravity.CENTER);
        titleView.setMaxLines(2);
        titleView.setPadding(0, dp(10), 0, dp(2));
        root.addView(titleView);

        artistView = new TextView(this);
        artistView.setText(subtitle());
        artistView.setTextSize(13);
        artistView.setTextColor(SUB);
        artistView.setGravity(Gravity.CENTER);
        artistView.setMaxLines(1);
        root.addView(artistView);

        // ---- 进度 ----
        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        timeRow.setPadding(0, dp(10), 0, 0);

        elapsedView = new TextView(this);
        elapsedView.setText("0:00");
        elapsedView.setTextSize(11);
        elapsedView.setTextColor(SUB);
        timeRow.addView(elapsedView);

        seek = new SeekBar(this);
        seek.setMax(1000);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        klp.leftMargin = dp(10);
        klp.rightMargin = dp(10);
        timeRow.addView(seek, klp);

        totalView = new TextView(this);
        totalView.setText(fmt(durationSec * 1000));
        totalView.setTextSize(11);
        totalView.setTextColor(SUB);
        timeRow.addView(totalView);
        root.addView(timeRow);

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    PlayerService.State st = PlayerService.snapshot();
                    int dur = st.durationMs > 0 ? st.durationMs : durationSec * 1000;
                    elapsedView.setText(fmt(dur * p / 1000));
                }
            }

            public void onStartTrackingTouch(SeekBar s) {
                userSeeking = true;
            }

            public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                PlayerService.State st = PlayerService.snapshot();
                int dur = st.durationMs > 0 ? st.durationMs : durationSec * 1000;
                if (dur > 0) {
                    PlayerService.seekTo(NowPlayingActivity.this, dur * s.getProgress() / 1000);
                }
            }
        });

        // ---- 控制条 ----
        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER);
        ctl.setPadding(0, dp(16), 0, 0);

        TextView prevBtn = ctlButton("⏮", 17);
        prevBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                PlayerService.prev(NowPlayingActivity.this);
            }
        });
        ctl.addView(prevBtn);

        TextView rewind = ctlButton("−15", 15);
        rewind.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                PlayerService.State st = PlayerService.snapshot();
                int t = Math.max(0, st.positionMs - 15000);
                PlayerService.seekTo(NowPlayingActivity.this, t);
            }
        });
        ctl.addView(rewind);

        playBtn = ctlButton("❚❚", 24);
        playBtn.setBackground(round(ACCENT, 999));
        playBtn.setTextColor(Color.WHITE);
        playBtn.setPadding(dp(22), dp(12), dp(22), dp(12));
        playBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                PlayerService.toggle(NowPlayingActivity.this);
            }
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(10);
        plp.rightMargin = dp(10);
        ctl.addView(playBtn, plp);

        TextView fwd = ctlButton("+15", 15);
        fwd.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                PlayerService.State st = PlayerService.snapshot();
                int dur = st.durationMs > 0 ? st.durationMs : durationSec * 1000;
                int t = st.positionMs + 15000;
                if (dur > 0) {
                    t = Math.min(dur, t);
                }
                PlayerService.seekTo(NowPlayingActivity.this, t);
            }
        });
        ctl.addView(fwd);

        TextView nextBtn = ctlButton("⏭", 17);
        nextBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                PlayerService.next(NowPlayingActivity.this);
            }
        });
        ctl.addView(nextBtn);
        root.addView(ctl);

        // ---- 播放模式 ----
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER);
        modeRow.setPadding(0, dp(10), 0, 0);
        modeChip = new TextView(this);
        modeChip.setTextSize(12);
        modeChip.setGravity(Gravity.CENTER);
        modeChip.setPadding(dp(16), dp(8), dp(16), dp(8));
        refreshModeChip();
        modeChip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int m = Prefs.playMode(NowPlayingActivity.this);
                Prefs.setPlayMode(NowPlayingActivity.this, m + 1);
                refreshModeChip();
            }
        });
        modeRow.addView(modeChip);
        root.addView(modeRow);

        // ---- 收藏 ----
        LinearLayout favRow = new LinearLayout(this);
        favRow.setOrientation(LinearLayout.HORIZONTAL);
        favRow.setGravity(Gravity.CENTER);
        favRow.setPadding(0, dp(14), 0, 0);

        favBtn = new TextView(this);
        favBtn.setTextSize(13);
        favBtn.setGravity(Gravity.CENTER);
        favBtn.setPadding(dp(18), dp(9), dp(18), dp(9));
        refreshFavButton();
        favBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (bvid.length() == 0) {
                    return;
                }
                if (Favorites.contains(NowPlayingActivity.this, bvid)) {
                    Favorites.remove(NowPlayingActivity.this, bvid);
                    Toast.makeText(NowPlayingActivity.this, "已取消收藏",
                            Toast.LENGTH_SHORT).show();
                } else {
                    VideoItem fav = new VideoItem();
                    fav.bvid = bvid;
                    fav.title = title.length() == 0 ? "未知曲目" : title;
                    fav.author = artist;
                    fav.pic = pic;
                    fav.durationSec = durationSec;
                    Favorites.toggle(NowPlayingActivity.this, fav);
                    Toast.makeText(NowPlayingActivity.this, "已加入收藏",
                            Toast.LENGTH_SHORT).show();
                }
                refreshFavButton();
            }
        });
        favRow.addView(favBtn);
        root.addView(favRow);

        TextView tip = new TextView(this);
        tip.setText("点唱片看歌词  ·  点歌词跳到那一句  ·  长按歌词可悬停");
        tip.setTextSize(10);
        tip.setTextColor(0x66FFFFFF);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, dp(12), 0, 0);
        root.addView(tip);

        setContentView(root);
        buildQueuePanel();
        applyInsets(root);
    }

    /**
     * 「播放列表」面板：从底部升起的一层，点某一行就跳过去。
     *
     * 做成浮层而不是新页面，是因为网易云 / QQ 音乐都是这个手感——队列是播放页的
     * 附属面板，关掉就回到唱片，不该打断正在听的东西。
     */
    private void buildQueuePanel() {
        FrameLayout content = (FrameLayout) findViewById(android.R.id.content);
        if (content == null) {
            return;
        }

        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xB3000000);
        overlay.setVisibility(View.GONE);
        // 点空白处关掉（面板本身会吃掉自己的点击）
        overlay.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeQueue();
            }
        });

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(0xFF16181D);
        sheetBg.setCornerRadii(new float[]{dp(18), dp(18), dp(18), dp(18), 0, 0, 0, 0});
        sheet.setBackground(sheetBg);
        sheet.setClickable(true);
        sheet.setPadding(dp(16), dp(14), dp(16), dp(10));

        FrameLayout.LayoutParams shlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        overlay.addView(sheet, shlp);

        // ---- 标题行 ----
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        queueTitle = new TextView(this);
        queueTitle.setTextSize(14);
        queueTitle.setTextColor(TEXT);
        queueTitle.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(queueTitle, tlp);

        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextSize(15);
        close.setTextColor(SUB);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(10), dp(4), dp(2), dp(4));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeQueue();
            }
        });
        head.addView(close);
        sheet.addView(head);

        // ---- 列表 ----
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        svlp.topMargin = dp(8);
        sheet.addView(sv, svlp);

        queueList = new LinearLayout(this);
        queueList.setOrientation(LinearLayout.VERTICAL);
        sv.addView(queueList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 面板最高占屏幕 62%，剩下的露出来一点唱片，视觉上知道自己在哪一层
        queueMaxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.62f) - dp(72);
        // 高度必须先给死：sheet 是 WRAP_CONTENT，ScrollView 带着 weight=1、height=0
        // 时父布局没有多余空间可分，量出来永远是 0，整个面板就塌成只剩标题条。
        LinearLayout.LayoutParams svlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        sv.setLayoutParams(svlp2);

        content.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        queueOverlay = overlay;

        overlay.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public android.view.WindowInsets onApplyWindowInsets(View v,
                                                                 android.view.WindowInsets in) {
                v.setPadding(dp(8), in.getSystemWindowInsetTop(),
                        dp(8), in.getSystemWindowInsetBottom());
                return in;
            }
        });
        overlay.requestApplyInsets();
    }

    /** 打开面板：每次打开都重建列表，队列可能已经变了。 */
    private void openQueue() {
        PlayQueue.restore(this);
        rebuildQueueRows(true);
        if (queueOverlay != null) {
            queueOverlay.setVisibility(View.VISIBLE);
            queueOverlay.bringToFront();
        }
    }

    private void closeQueue() {
        if (queueOverlay != null) {
            queueOverlay.setVisibility(View.GONE);
        }
    }

    private boolean queueOpen() {
        return queueOverlay != null && queueOverlay.getVisibility() == View.VISIBLE;
    }

    /**
     * 列表行。force=false 时只在「当前曲目或总首数变了」才重建，
     * 免得用户正滚着看队列，每 200ms 的 ticker 把它冲掉。
     */
    private void rebuildQueueRows(boolean force) {
        if (queueList == null) {
            return;
        }
        PlayQueue.restore(this);
        List<VideoItem> list = PlayQueue.items(this);
        int at = PlayQueue.index();
        if (!force && at == builtQueueIndex && list.size() == builtQueueSize) {
            return;
        }
        builtQueueIndex = at;
        builtQueueSize = list.size();

        if (queueTitle != null) {
            queueTitle.setText(list.isEmpty()
                    ? "播放列表"
                    : "播放列表  " + (at + 1) + " / " + list.size());
        }

        queueList.removeAllViews();
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("播放队列是空的");
            empty.setTextSize(12);
            empty.setTextColor(SUB);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(28), 0, dp(28));
            queueList.addView(empty);
            fitQueueHeight(0);
            return;
        }

        final List<VideoItem> snapshot = list;
        for (int i = 0; i < snapshot.size(); i++) {
            final int pos = i;
            VideoItem v = snapshot.get(i);
            boolean cur = i == at;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(9), dp(8), dp(9));
            // 高度写死，fitQueueHeight 才能按行数算出准确的面板高度
            row.setMinimumHeight(dp(52));
            GradientDrawable rbg = new GradientDrawable();
            rbg.setCornerRadius(dp(10));
            rbg.setColor(cur ? 0xFF2A1A21 : 0x00000000);
            if (cur) {
                rbg.setStroke(dp(1), 0xFF7A3A4E);
            }
            row.setBackground(rbg);

            TextView num = new TextView(this);
            num.setText(cur ? "▶" : String.valueOf(i + 1));
            num.setTextSize(cur ? 11 : 12);
            num.setTextColor(cur ? ACCENT : SUB);
            num.setGravity(Gravity.CENTER);
            num.setPadding(0, 0, dp(10), 0);
            num.setMinWidth(dp(24));
            row.addView(num);

            LinearLayout mid = new LinearLayout(this);
            mid.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(mid, mlp);

            TextView name = new TextView(this);
            name.setText(v.title == null || v.title.length() == 0 ? "未知曲目" : v.title);
            name.setTextSize(13);
            name.setTextColor(cur ? ACCENT : TEXT);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mid.addView(name);

            String by = v.author == null ? "" : v.author;
            if (by.length() > 0) {
                TextView sub = new TextView(this);
                sub.setText(by);
                sub.setTextSize(10);
                sub.setTextColor(SUB);
                sub.setSingleLine(true);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                sub.setPadding(0, dp(2), 0, 0);
                mid.addView(sub);
            }

            if (v.durationSec > 0) {
                TextView dur = new TextView(this);
                dur.setText(fmt(v.durationSec * 1000));
                dur.setTextSize(10);
                dur.setTextColor(SUB);
                dur.setPadding(dp(8), 0, 0, 0);
                row.addView(dur);
            }

            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View view) {
                    jumpToQueueItem(pos);
                }
            });
            queueList.addView(row);
        }
        fitQueueHeight(snapshot.size());
    }

    /**
     * 列表短的时候面板跟着缩，别让两首歌撑出半屏的空白；
     * 超过上限就交给 ScrollView 滚。
     */
    private void fitQueueHeight(int rows) {
        if (queueList == null || queueMaxH <= 0) {
            return;
        }
        Object sv = queueList.getParent();
        if (!(sv instanceof android.widget.ScrollView)) {
            return;
        }
        android.widget.ScrollView sc = (android.widget.ScrollView) sv;
        // 用行数算高度，不靠 measure：面板第一次打开时子视图还没被布局，
        // getHeight() / getMeasuredHeight() 都是 0，会把整个面板压成只剩标题条。
        int want = rows <= 0 ? dp(96) : rows * dp(52) + dp(6);
        int h = Math.min(want, queueMaxH);
        ViewGroup.LayoutParams lp = sc.getLayoutParams();
        if (lp != null && lp.height != h) {
            lp.height = h;
            sc.setLayoutParams(lp);
            sc.requestLayout();
        }
    }

    /** 点播放列表某一行：队列定位 + 通知播放器，然后面板留在原地等它换过去。 */
    private void jumpToQueueItem(int pos) {
        PlayerService.playQueueAt(this, pos);
        closeQueue();
        if (pos != PlayQueue.index()) {
            Toast.makeText(this, "已切换", Toast.LENGTH_SHORT).show();
        }
    }

    private void applyInsets(LinearLayout root) {
        final View r = root;
        r.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public android.view.WindowInsets onApplyWindowInsets(View v,
                                                                 android.view.WindowInsets in) {
                int top = in.getSystemWindowInsetTop();
                int bottom = in.getSystemWindowInsetBottom();
                v.setPadding(dp(20), dp(14) + top, dp(20), dp(18) + bottom);
                return in;
            }
        });
        r.requestApplyInsets();
    }

    private TextView ctlButton(String label, int size) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(size);
        t.setTextColor(TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        return t;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusDp >= 999 ? dp(99) : dp(radiusDp));
        return g;
    }

    /** 顶栏小字：在列表里就显示「3 / 12」，单曲播放就显示来源。 */
    private String queueLabel() {
        PlayQueue.restore(this);
        int n = PlayQueue.size();
        if (n > 1) {
            return (PlayQueue.index() + 1) + " / " + n + "  ·  " + Prefs.modeLabel(Prefs.playMode(this));
        }
        return "正在播放";
    }

    /** 悬停提示按钮的显示状态跟着歌词控件走。 */
    private void refreshHoverPill() {
        if (hoverPill == null || lyrics == null) {
            return;
        }
        hoverPill.setVisibility(lyrics.isHovering() && lyricsMode ? View.VISIBLE : View.GONE);
    }

    /** 模式按钮文案 + 高亮。 */
    private void refreshModeChip() {
        if (modeChip == null) {
            return;
        }
        int m = Prefs.playMode(this);
        modeChip.setText("模式：" + Prefs.modeLabel(m));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(99));
        if (m == Prefs.MODE_SINGLE) {
            g.setColor(0xFF3A1F2A);
            g.setStroke(dp(1), ACCENT);
            modeChip.setTextColor(ACCENT);
        } else if (m == Prefs.MODE_SHUFFLE) {
            g.setColor(0xFF1E2A38);
            g.setStroke(dp(1), 0xFF4C8DFF);
            modeChip.setTextColor(0xFF8AB4FF);
        } else {
            g.setColor(0xFF1B1E25);
            g.setStroke(dp(1), 0xFF3A3F4B);
            modeChip.setTextColor(TEXT);
        }
        modeChip.setBackground(g);
    }

    /**
     * 播放器已经换到别的歌了（自动下一首 / ⏭），这一页跟着换。
     * 网易云、QQ 音乐的播放页都是"跟着当前曲目走"的，不是钉死在进入时那首。
     */
    private void follow(PlayerService.State st) {
        if (st.bvid.length() == 0 || st.bvid.equals(bvid)) {
            return;
        }
        if (switching) {
            return;
        }
        switching = true;
        bvid = st.bvid;
        title = st.title.length() == 0 ? "未知曲目" : st.title;
        artist = st.artist;
        album = "";
        path = "";
        durationSec = st.durationMs > 0 ? st.durationMs / 1000 : 0;
        titleView.setText(title);
        artistView.setText(subtitle());
        elapsedView.setText("0:00");
        totalView.setText(durationSec > 0 ? fmt(durationSec * 1000) : "--:--");
        seek.setProgress(0);
        lyricLoaded = false;
        qqCoverDone = false;
        lyrics.setLines(new java.util.ArrayList<LrcParser.Line>());
        if (lyricsMode) {
            lyrics.setHint("歌词加载中…");
        }
        refreshFavButton();
        // 本地文件路径从下载记录补，封面和歌词都靠它
        pool.execute(new Runnable() {
            public void run() {
                String local = PlayerService.localPathOf(bvid, title, artist);
                if (local != null && local.length() > 0) {
                    path = local;
                }
                ui.post(new Runnable() {
                    public void run() {
                        switching = false;
                        loadCoverAndLyrics();
                    }
                });
            }
        });
    }

    /** 收藏按钮的两种状态：已收藏显示实心，未收藏显示描边。 */
    private void refreshFavButton() {
        if (favBtn == null) {
            return;
        }
        boolean on = bvid.length() > 0 && Favorites.contains(this, bvid);
        favBtn.setText(on ? "♥  已收藏" : "♡  收藏");
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(999));
        if (on) {
            g.setColor(0xFF3A1F2A);
            g.setStroke(dp(1), ACCENT);
            favBtn.setTextColor(ACCENT);
        } else {
            g.setColor(0xFF1B1E25);
            g.setStroke(dp(1), 0xFF3A3F4B);
            favBtn.setTextColor(TEXT);
        }
        favBtn.setBackground(g);
    }

    private void setLyricsMode(boolean on) {
        if (lyricsMode == on) {
            return;
        }
        lyricsMode = on;
        lyrics.setVisibility(on ? View.VISIBLE : View.GONE);
        vinyl.setVisibility(on ? View.GONE : View.VISIBLE);
        if (modeBtn != null) {
            modeBtn.setText(on ? "唱片" : "歌词");
        }
        if (on) {
            vinyl.setSpinning(false);
            if (!lyricLoaded) {
                lyrics.setHint("歌词加载中…");
            }
        } else {
            PlayerService.State st = PlayerService.snapshot();
            vinyl.setSpinning(st.playing);
        }
        refreshHoverPill();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshFavButton();
    }

    @Override
    public void onBackPressed() {
        if (queueOpen()) {
            closeQueue();
        } else if (lyricsMode) {
            setLyricsMode(false);
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------ 数据加载

    private void loadCoverAndLyrics() {
        // 1) 本地 MP3 内嵌封面：最快，先顶上去
        if (path.length() > 0) {
            final String p = path;
            pool.execute(new Runnable() {
                public void run() {
                    try {
                        android.media.MediaMetadataRetriever mm =
                                new android.media.MediaMetadataRetriever();
                        mm.setDataSource(p);
                        byte[] art = mm.getEmbeddedPicture();
                        mm.release();
                        if (art != null && art.length > 0) {
                            final Bitmap bm = BitmapFactory.decodeByteArray(art, 0, art.length);
                            if (bm != null) {
                                ui.post(new Runnable() {
                                    public void run() {
                                        vinyl.setCover(bm);
                                    }
                                });
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
        // 2) 没本地文件时先用 B 站封面顶着，避免空唱片
        if (path.length() == 0 && pic.length() > 0) {
            pool.execute(new Runnable() {
                public void run() {
                    byte[] b = Downloader.fetchImage(pic, 2000000);
                    if (b == null) {
                        return;
                    }
                    final Bitmap bm = BitmapFactory.decodeByteArray(b, 0, b.length);
                    if (bm != null) {
                        ui.post(new Runnable() {
                            public void run() {
                                if (!qqCoverDone) {
                                    vinyl.setCover(bm);
                                }
                            }
                        });
                    }
                }
            });
        }
        // 3) 在线曲库封面 + 歌词（QQ 优先，网易云兜底）
        pool.execute(new Runnable() {
            public void run() {
                // 先把脏标题拆干净再匹配，否则「Nightcore - 宿蝶【...】」这种
                // 整串丢进搜索只会捞回同名翻唱，封面和歌词全是错的。
                final SongMatch.Song song = SongMatch.resolve(title, artist, durationSec);
                if (song != null && song.albumMid.length() > 0) {
                    byte[] cov = SongMatch.coverBytes(song.albumMid);
                    if (cov != null) {
                        final Bitmap bm = BitmapFactory.decodeByteArray(cov, 0, cov.length);
                        if (bm != null) {
                            ui.post(new Runnable() {
                                public void run() {
                                    qqCoverDone = true;
                                    vinyl.setCover(bm);
                                }
                            });
                        }
                    }
                }
                // 歌词：先用已匹配到的 mid，再退回按歌名重搜 + 网易云
                String lrcText = "";
                if (song != null && song.songMid.length() > 0) {
                    lrcText = SongMatch.lyricQQ(song.songMid);
                }
                if (lrcText == null || lrcText.length() < 20) {
                    lrcText = SongMatch.lyric(title, artist, durationSec, song);
                }
                final List<LrcParser.Line> parsed = LrcParser.parse(lrcText);
                android.util.Log.i("Lyrics", "matched=" + (song == null ? "null"
                        : song.name + "/" + song.singers + "/" + song.songMid)
                        + " raw=" + (lrcText == null ? -1 : lrcText.length())
                        + " lines=" + parsed.size());
                final String why = parsed.isEmpty()
                        ? (song == null ? "没能匹配到这首歌" : "这首歌没有找到歌词") : "";
                ui.post(new Runnable() {
                    public void run() {
                        lyricLoaded = true;
                        if (parsed.isEmpty()) {
                            lyrics.setHint(why);
                        } else {
                            lyrics.setLines(parsed);
                        }
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------ 进度刷新

    private void startTicker() {
        ui.post(new Runnable() {
            public void run() {
                PlayerService.State st = PlayerService.snapshot();
                int dur = st.durationMs > 0 ? st.durationMs : durationSec * 1000;
                if (!userSeeking && dur > 0) {
                    int p = Math.max(0, Math.min(1000, st.positionMs * 1000 / dur));
                    seek.setProgress(p);
                    elapsedView.setText(fmt(st.positionMs));
                }
                if (dur > 0) {
                    totalView.setText(fmt(dur));
                }
                playBtn.setText(st.playing ? "❚❚" : "▶");
                vinyl.setSpinning(st.playing && !lyricsMode);
                // 只在歌词页刷新；唱片页不用算行号，省掉每秒几次二分查找
                if (lyricsMode) {
                    lyrics.setProgressMs(st.positionMs);
                }
                if (st.loading) {
                    artistView.setText("正在加载音频…");
                } else if (st.error.length() > 0) {
                    artistView.setText(st.error);
                } else if (st.note != null && st.note.length() > 0) {
                    // 在线播放先落缓存，这里显示"缓存中 42%"，让等待有预期
                    artistView.setText(st.note);
                } else {
                    artistView.setText(subtitle());
                }
                if (!st.bvid.equals(bvid) && st.bvid.length() > 0) {
                    // 播完自动下一首或手动切歌后，这个页面要跟着换人，
                    // 否则封面歌词全停在上一首，看着像连续播放坏了。
                    follow(st);
                }
                badgeView.setText(queueLabel());
                // 面板开着时跟着换歌刷新高亮，但不打断正在滚动的列表
                if (queueOpen()) {
                    rebuildQueueRows(false);
                }
                ui.postDelayed(this, 200);
            }
        });
    }

    private static String fmt(int ms) {
        if (ms < 0) {
            ms = 0;
        }
        int s = ms / 1000;
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        pool.shutdownNow();
        super.onDestroy();
    }

    /** 从列表页打开播放页。 */
    public static void open(Context c, VideoItem v, String filePath, int durationSec) {
        android.content.Intent i = new android.content.Intent(c, NowPlayingActivity.class);
        i.putExtra(EXTRA_BVID, v.bvid);
        i.putExtra(EXTRA_TITLE, v.title);
        i.putExtra(EXTRA_ARTIST, v.author);
        i.putExtra(EXTRA_ONLINE, v.cid == 0 || filePath == null);
        i.putExtra(EXTRA_PATH, filePath == null ? "" : filePath);
        i.putExtra(EXTRA_DURATION, durationSec > 0 ? durationSec : v.durationSec);
        i.putExtra(EXTRA_PIC, v.pic == null ? "" : v.pic);
        c.startActivity(i);
    }
}
