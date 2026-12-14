package com.local.bilimusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 在线/离线播放服务：前台 Service + MediaPlayer。
 *
 * 在线播放直接把 B 站 dash 音频地址（m4s）交给 MediaPlayer，
 * 原生就支持，不用先转码落盘，所以点了就有声。
 */
public class PlayerService extends Service {

    public static final String ACTION_PLAY = "com.local.bilimusic.PLAY";
    public static final String ACTION_TOGGLE = "com.local.bilimusic.TOGGLE";
    public static final String ACTION_STOP = "com.local.bilimusic.STOP";
    public static final String ACTION_SEEK = "com.local.bilimusic.SEEK";
    public static final String ACTION_NEXT = "com.local.bilimusic.NEXT";
    public static final String ACTION_PREV = "com.local.bilimusic.PREV";

    public static final String EXTRA_BVID = "bvid";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_ARTIST = "artist";
    public static final String EXTRA_ONLINE = "online";
    public static final String EXTRA_PATH = "path";
    public static final String EXTRA_SEEK = "seek";

    private static final String CH_ID = "shiyin_play";
    private static final int NOTI_ID = 1;

    // ---- 全局状态（界面直接读，避免绑定 Service）----
    private static final Object LOCK = new Object();
    private static String sBvid = "";
    private static String sTitle = "";
    private static String sArtist = "";
    private static boolean sPlaying = false;
    private static boolean sLoading = false;
    private static boolean sOnline = false;
    private static int sPos = 0;
    private static int sDur = 0;
    private static String sError = "";
    /** 非错误性的临时说明，例如"缓存 42%"。 */
    private static String sNote = "";

    public static class State {
        public String bvid = "";
        public String title = "";
        public String artist = "";
        public boolean playing = false;
        public boolean loading = false;
        public boolean online = false;
        public int positionMs = 0;
        public int durationMs = 0;
        public String error = "";
        public String note = "";
    }

    public static State snapshot() {
        State s = new State();
        synchronized (LOCK) {
            s.bvid = sBvid;
            s.title = sTitle;
            s.artist = sArtist;
            s.playing = sPlaying;
            s.loading = sLoading;
            s.online = sOnline;
            s.positionMs = sPos;
            s.durationMs = sDur;
            s.error = sError;
            s.note = sNote;
        }
        return s;
    }

    private static void set(boolean playing, boolean loading, int pos, int dur) {
        synchronized (LOCK) {
            sPlaying = playing;
            sLoading = loading;
            sPos = pos;
            sDur = dur;
        }
    }

    public static void pushProgress(int pos, int dur) {
        synchronized (LOCK) {
            sPos = pos;
            sDur = dur;
        }
    }

    public static void clearError() {
        synchronized (LOCK) {
            sError = "";
        }
    }

    // ---- 实例 ----
    private MediaPlayer mp;
    private String curBvid = "";
    private String curTitle = "";
    private String curArtist = "";
    private boolean online = false;
    private boolean prepared = false;
    private int pendingSeek = -1;

    // ---- 防中断 ----
    /** 正在播放的源，卡住/报错后按它重连。 */
    private String lastSrc = "";
    private boolean lastSrcCached = false;
    /** 上一次进度，用来判断是否真的卡住了。 */
    private int lastPos = -1;
    private long lastPosAt = 0;
    private long lastSave = 0;
    private int stalled = 0;
    private int retryCount = 0;
    private boolean recovering = false;
    private boolean focusPaused = false;
    /** 焦点丢了想自动抢回来时用：等到这个时刻再试，避免和被别的 App 反复来回拉锯。 */
    private long focusRetryAt = 0;
    private int ducked = -1;
    /** 用户的"意图"：他是不是想让音乐响着。看门狗靠它判断该不该救。 */
    private volatile boolean wantPlaying = false;
    private long lastWatch = 0;
    /** 最近一次开始 prepare 的时刻；0 表示当前没有在准备。 */
    private volatile long prepAt = 0;
    /** 准备阶段的宽限期。下载 + 转码 + 解缓冲都要时间，这段时间内别插手。 */
    private static final long PREP_GRACE_MS = 25000;

    private AudioManager am;
    private MediaSession session;
    /** 上次把进度同步给系统会话的时刻（每 2 秒一次就够了）。 */
    private long lastSessionSync = 0;
    private Object focusListener;
    private AudioFocusRequest focusReq;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        public void run() {
            if (mp != null && prepared) {
                try {
                    int pos = mp.getCurrentPosition();
                    pushProgress(pos, mp.getDuration());
                    long now = SystemClock.elapsedRealtime();
                    // 系统会话的进度也要跟着走，否则锁屏/车机上进度条是死的
                    if (now - lastSessionSync > 2000) {
                        lastSessionSync = now;
                        syncSession();
                    }
                    if (pos != lastPos) {
                        lastPos = pos;
                        lastPosAt = now;
                        stalled = 0;
                        if (now - lastSave > 5000) {
                            lastSave = now;
                            saveState();
                        }
                    } else if (mp.isPlaying() && !focusPaused) {
                        // 进度不动 = 在解缓冲。
                        //
                        // 老代码 6 秒就把整条流拆了重连，网络稍慢一点（地铁、
                        // 电梯、Wi-Fi 打盹）就每 6 秒"从上一秒重新开始"一次，
                        // 用户听到的就是"它自己停了又从头来"。缓冲不是故障，
                        // 让它自己缓过来就行，只有真的长期不动才动手术。
                        long stuck = now - lastPosAt;
                        if (stuck > 20000) {
                            lastPosAt = now;
                            android.util.Log.w("Player", "卡了 " + (stuck / 1000)
                                    + " 秒，位置 " + pos + "，重连");
                            // 这里会 release mp，重连成功后由 onPrepared 重新挂 ticker，
                            // 所以本次直接返回，避免挂出两条轮询。
                            recover("卡住了");
                            return;
                        } else if (stuck > 8000 && stalled == 0) {
                            // 兜一下：有些流卡住时 MediaPlayer 内部状态是"在放"但
                            // 已经不再拉了，重新 start 一次能把它踹醒，且不丢进度。
                            stalled = 1;
                            try {
                                mp.start();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            ui.postDelayed(this, 400);
        }
    };

    /**
     * 看门狗：跟 ticker 完全独立，只看"用户的意图是不是在放"。
     *
     * ticker 只能发现"还在放但进度不动"，一旦 mp 被系统弄成 null、
     * 或者 prepared 掉成 false，ticker 就整段跳过、什么都不做——
     * 这正是"后台听一会儿自己停了，之后怎么点都不响"的现场。
     * 这里每 3 秒核对一次：想要响却没响，就自己救。
     */
    private final Runnable watchdog = new Runnable() {
        public void run() {
            try {
                long now = SystemClock.elapsedRealtime();
                // 正在准备（解缓冲/下载/转码）不算故障。以前这里不看这个标志，
                // playNew 之后 prepared 还是 false，看门狗立刻判"播放器丢失"，
                // 于是把刚起来的 prepare 又拆一遍——日志里连打两次
                // "看门狗：播放器丢失，重建"，白白拖长起播时间。
                boolean preparing = prepAt > 0 && now - prepAt < PREP_GRACE_MS;
                if (wantPlaying) {
                    // 锁会过期，也可能被系统收走。每 3 秒续一次（幂等，代价极低），
                    // 保证"想听"这段时间里 CPU 和 Wi-Fi 一直是醒着的。
                    holdLocks();
                }
                if (wantPlaying && !recovering && !preparing) {
                    boolean alive = mp != null && prepared;
                    boolean sounding = false;
                    if (alive) {
                        try {
                            sounding = mp.isPlaying();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (focusPaused) {
                        // 焦点被别的 App 拿走了。这不是"该歇了"，是"该抢回来了"：
                        // 一个视频、一条语音、一通电话结束之后，音乐要自己接着说下去。
                        reclaimFocus();
                    } else if (!alive) {
                        // 播放器对象没了（被回收/release 后没重建）
                        android.util.Log.w("Player", "看门狗：播放器丢失，重建");
                        lastWatch = now;
                        recover("看门狗");
                    } else if (!sounding && ducked < 0 && now - lastWatch > 3000) {
                        // 有 player、没被打断，却不出声：先抢回焦点再 start，
                        // 否则 start 了也是哑的（别的 App 占着焦点）。
                        requestFocus();
                        try {
                            mp.start();
                            set(true, false, mp.getCurrentPosition(), mp.getDuration());
                            notifyUpdate();
                            android.util.Log.w("Player", "看门狗：静默停摆，已重新 start");
                        } catch (Throwable t) {
                            lastWatch = now;
                            recover("看门狗 start 失败");
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            ui.postDelayed(this, 3000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        mApp = getApplicationContext();
        createChannel();
        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        setupSession();
        ui.removeCallbacks(watchdog);
        ui.postDelayed(watchdog, 3000);
    }

    /**
     * 挂一个真正的 MediaSession。
     *
     * 这不是"锦上添花"：一个前台服务如果没有 MediaSession，
     * 在系统眼里就只是"某个在跑的后台服务"，而正在放音乐的 App 会拥有
     * 一个活动的媒体会话。有了它：
     *   1. 系统把它归到"媒体播放"这一类，Doze/应用待机不会把它当闲人冻结；
     *   2. 耳机线控、蓝牙、锁屏、通知栏的播放/暂停/上一首/下一首才真的能进来
     *      （以前没有会话，这些按键全是死的）；
     *   3. 和别的播放器之间走标准焦点协商，不会互相把对方掐死。
     */
    private void setupSession() {
        try {
            if (session != null) {
                return;
            }
            session = new MediaSession(this, "shiyin");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    ui.post(new Runnable() {
                        public void run() {
                            if (mp != null && prepared) {
                                requestFocus();
                                try {
                                    mp.start();
                                } catch (Throwable ignored) {
                                }
                                wantPlaying = true;
                                focusPaused = false;
                                focusRetryAt = 0;
                                lastWatch = SystemClock.elapsedRealtime();
                                set(true, false, mp.getCurrentPosition(), mp.getDuration());
                                notifyUpdate();
                            } else {
                                resumeSaved();
                            }
                        }
                    });
                }

                @Override
                public void onPause() {
                    ui.post(new Runnable() {
                        public void run() {
                            try {
                                if (mp != null && prepared) {
                                    mp.pause();
                                    wantPlaying = false;
                                    set(false, false, mp.getCurrentPosition(), mp.getDuration());
                                    notifyUpdate();
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }

                @Override
                public void onSkipToNext() {
                    ui.post(new Runnable() {
                        public void run() {
                            PlayQueue.restore(PlayerService.this);
                            VideoItem nv = PlayQueue.next(PlayerService.this);
                            if (nv != null && nv.bvid.length() > 0) {
                                playQueueItem(nv);
                            }
                        }
                    });
                }

                @Override
                public void onSkipToPrevious() {
                    ui.post(new Runnable() {
                        public void run() {
                            PlayQueue.restore(PlayerService.this);
                            VideoItem pv = PlayQueue.prev(PlayerService.this);
                            if (pv != null && pv.bvid.length() > 0) {
                                playQueueItem(pv);
                            }
                        }
                    });
                }

                @Override
                public void onSeekTo(final long pos) {
                    ui.post(new Runnable() {
                        public void run() {
                            seek((int) pos);
                        }
                    });
                }

                @Override
                public void onStop() {
                    ui.post(new Runnable() {
                        public void run() {
                            stopPlayback();
                        }
                    });
                }
            });
            session.setActive(true);
        } catch (Throwable ignored) {
        }
    }

    /** 把当前曲目和播放状态同步给系统会话，锁屏/车机/通知栏才显示得对。 */
    private void syncSession() {
        if (session == null) {
            return;
        }
        try {
            String t;
            String a;
            int pos;
            int dur;
            boolean playing;
            synchronized (LOCK) {
                t = sTitle;
                a = sArtist;
                pos = sPos;
                dur = sDur;
                playing = sPlaying;
            }
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t == null ? "" : t)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, a == null ? "" : a)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(0, dur))
                    .build());
            int st = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY
                            | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_SKIP_TO_NEXT
                            | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                            | PlaybackState.ACTION_SEEK_TO
                            | PlaybackState.ACTION_STOP)
                    .setState(st, Math.max(0, pos), playing ? 1f : 0f)
                    .build());
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 焦点/锁

    /**
     * 抢音频焦点。别的应用（来电、微信语音、视频）拿走焦点以后
     * 系统会把我们静音甚至掐掉，听感上就是"放着放着自己停了"。
     */
    private boolean requestFocus() {
        if (am == null) {
            return false;
        }
        // 重连时会再进来一次，先把上一次的请求放掉，否则旧监听器一直挂着
        dropFocus();
        final AudioManager.OnAudioFocusChangeListener l =
                new AudioManager.OnAudioFocusChangeListener() {
                    public void onAudioFocusChange(int f) {
                        ui.post(new Runnable() {
                            public void run() {
                                onFocus(f);
                            }
                        });
                    }
                };
        focusListener = l;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build();
                focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener((AudioManager.OnAudioFocusChangeListener) l)
                        .build();
                return am.requestAudioFocus(focusReq)
                        == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            }
            //noinspection deprecation
            return am.requestAudioFocus(l, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private void dropFocus() {
        try {
            if (am == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                if (focusReq != null) {
                    am.abandonAudioFocusRequest(focusReq);
                }
            } else if (focusListener != null) {
                //noinspection deprecation
                am.abandonAudioFocus((AudioManager.OnAudioFocusChangeListener) focusListener);
            }
        } catch (Throwable ignored) {
        }
        focusReq = null;
        focusListener = null;
        // 注意：这里必须保留 focusPaused。
        // 它记的是"我因为被抢了焦点而暂时让位"这个事实，不是请求书本身。
        // 以前在这里清成 false，而 requestFocus() 又会先调 dropFocus()，
        // 于是 reclaimFocus() 抢一次没抢到，标记就被抹掉，之后再也不会重试，
        // 音乐就永久停在被抢走的那一刻——正是"放着放着自己停了"。
    }

    private void onFocus(int f) {
        if (f == AudioManager.AUDIOFOCUS_LOSS) {
            // 永久性丢焦点（别的 App 接管了声音）。
            // 老代码在这里把 wantPlaying 置 false，等于自己认输：
            // 用户放个视频、接个微信语音回来，音乐就永久停在那儿了。
            // 现在只暂时让位，并记住"我本来就该在放"，焦点回来立刻续上。
            focusPaused = true;
            try {
                if (mp != null && prepared) {
                    mp.pause();
                    set(false, false, mp.getCurrentPosition(), mp.getDuration());
                }
            } catch (Throwable ignored) {
            }
            notifyUpdate();
            return;
        }
        if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            try {
                if (mp != null && prepared && mp.isPlaying()) {
                    focusPaused = true;
                    mp.pause();
                    set(false, false, mp.getCurrentPosition(), mp.getDuration());
                    notifyUpdate();
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            try {
                // MediaPlayer 没有读接口，自己记一个标记就够
                if (mp != null && prepared && ducked < 0) {
                    ducked = 1;
                    mp.setVolume(0.25f, 0.25f);
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if (f == AudioManager.AUDIOFOCUS_GAIN) {
            try {
                if (mp != null && prepared && ducked >= 0) {
                    mp.setVolume(1f, 1f);
                    ducked = -1;
                }
                if (focusPaused) {
                    focusPaused = false;
                    focusRetryAt = 0;
                    if (mp != null && prepared && wantPlaying) {
                        mp.start();
                        lastWatch = SystemClock.elapsedRealtime();
                        set(true, false, mp.getCurrentPosition(), mp.getDuration());
                        notifyUpdate();
                    } else if (wantPlaying) {
                        // 让位期间播放器可能已经被回收了，不只是 start 一下的事
                        resumeSaved();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 焦点被别人拿走以后，自己找机会拿回来。
     *
     * 只让位、不争取的话，用户放个视频、听条语音、接个电话回来，
     * 音乐就永久停在那一刻了——这就是"放着放着自己停了"。
     * 但也不能一直硬抢，否则两个 App 会来回打架：
     * 所以每次退让后等 4 秒再试，并且只在用户确实想听的时候试。
     */
    private void reclaimFocus() {
        if (!wantPlaying || !focusPaused || recovering) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now < focusRetryAt) {
            return;
        }
        focusRetryAt = now + 4000;
        if (!requestFocus()) {
            // 还没抢到（对方的视频/语音还在放），下一轮再看
            return;
        }
        focusPaused = false;
        focusRetryAt = 0;
        try {
            if (mp != null && prepared) {
                mp.start();
                lastWatch = now;
                set(true, false, mp.getCurrentPosition(), mp.getDuration());
                notifyUpdate();
            } else {
                resumeSaved();
            }
        } catch (Throwable ignored) {
        }
    }

    /** CPU 和 Wi-Fi 都不许睡，否则息屏一两分钟后流就断了。 */
    private void holdLocks() {
        try {
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "shiyin:play");
                wake.setReferenceCounted(false);
            }
            if (!wake.isHeld()) {
                // 原来是 3 小时到期。连着听一下午歌，第 181 分钟锁自动失效，
                // 屏幕一黑 CPU 就被挂起，音频喂不上数据——"听着听着自己停了"。
                // ticker 每 400ms 会走到这里续锁，给足 12 小时足够覆盖任何一场连续播放。
                wake.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (wifi == null) {
                WifiManager wm = (WifiManager) getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    //noinspection deprecation
                    wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "shiyin:wifi");
                    wifi.setReferenceCounted(false);
                }
            }
            if (wifi != null && !wifi.isHeld()) {
                wifi.acquire();
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseLocks() {
        try {
            if (wake != null && wake.isHeld()) {
                wake.release();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (wifi != null && wifi.isHeld()) {
                wifi.release();
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 断点续播

    /** 每隔几秒把"哪首、放到哪"写盘，进程被杀也能接着放。 */
    private void saveState() {
        try {
            getSharedPreferences("play_state", MODE_PRIVATE).edit()
                    .putString("bvid", curBvid)
                    .putString("title", curTitle)
                    .putString("artist", curArtist)
                    .putInt("pos", lastPos > 0 ? lastPos : sPos)
                    .putBoolean("online", online)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** 服务被系统回收后重新拉起：接着上一首的上一秒放。 */
    private void resumeSaved() {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences("play_state", MODE_PRIVATE);
            String bvid = sp.getString("bvid", "");
            int pos = sp.getInt("pos", 0);
            if (bvid == null || bvid.length() == 0) {
                // 记忆里没有曲目（例如刚被 ✕ 停过）→ 退回播放列表当前那一行，
                // 总比点了完全没反应强。
                PlayQueue.restore(this);
                VideoItem v = PlayQueue.current();
                if (v == null || v.bvid.length() == 0) {
                    List<VideoItem> all = PlayQueue.items(this);
                    if (all != null && all.size() > 0) {
                        v = all.get(0);
                    }
                }
                if (v != null && v.bvid.length() > 0) {
                    android.util.Log.w("Player", "无记忆，从队列起播 " + v.title);
                    pendingSeek = 0;
                    playQueueItem(v);
                }
                return;
            }
            android.util.Log.w("Player", "服务被回收，续播 " + bvid + " @" + pos);
            pendingSeek = pos > 1500 ? pos - 1000 : 0;
            String local = localPathOf(bvid, sp.getString("title", ""),
                    sp.getString("artist", ""));
            boolean hasLocal = local != null && local.length() > 0 && new File(local).exists();
            if (hasLocal) {
                playNew(bvid, sp.getString("title", ""), sp.getString("artist", ""), local, false);
            } else {
                playNew(bvid, sp.getString("title", ""), sp.getString("artist", ""), "", true);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent it, int flags, int startId) {
        // Android 12+ 硬性要求：startForegroundService() 之后 5 秒内必须
        // startForeground()，否则系统直接抛 RemoteServiceException 把进程处死。
        // 以前只有 playNew 里才调，于是"服务被回收后点播放键"这条路径永远不满足，
        // 用户看到的就是"点不动，然后彻底没声"。这里先无条件提权，兜住这个契约。
        try {
            startForeground(NOTI_ID, buildNotification());
        } catch (Throwable ignored) {
        }
        if (it == null) {
            // 系统把服务回收后又拉起来（START_STICKY 带 null Intent）。
            // 以前这里直接 return，用户听感就是"放着放着自己没了"。
            // 现在按上次记住的曲目和位置接着放。
            resumeSaved();
            return START_STICKY;
        }
        String act = it.getAction();
        if (ACTION_STOP.equals(act)) {
            stopPlayback();
            try {
                getSharedPreferences("play_state", MODE_PRIVATE).edit().clear().apply();
            } catch (Throwable ignored) {
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(act)) {
            toggle();
            return START_STICKY;
        }
        if (ACTION_SEEK.equals(act)) {
            seek(it.getIntExtra(EXTRA_SEEK, 0));
            return START_STICKY;
        }
        if (ACTION_NEXT.equals(act)) {
            PlayQueue.restore(this);
            VideoItem nv = PlayQueue.next(this);
            if (nv == null || nv.bvid.length() == 0) {
                // 队列丢了就按记忆里的继续，别放着不管
                resumeSaved();
            } else {
                playQueueItem(nv);
            }
            return START_STICKY;
        }
        if (ACTION_PREV.equals(act)) {
            PlayQueue.restore(this);
            VideoItem pv = PlayQueue.prev(this);
            if (pv == null || pv.bvid.length() == 0) {
                resumeSaved();
            } else {
                playQueueItem(pv);
            }
            return START_STICKY;
        }
        if (ACTION_PLAY.equals(act)) {
            String bvid = it.getStringExtra(EXTRA_BVID);
            if (bvid == null) {
                // 没带曲目信息：多半是外部重新拉起，接着上次的放
                resumeSaved();
                return START_STICKY;
            }
            if (bvid.equals(curBvid) && prepared) {
                if (!isPlaying()) {
                    resume();
                }
                return START_STICKY;
            }
            playNew(bvid,
                    it.getStringExtra(EXTRA_TITLE),
                    it.getStringExtra(EXTRA_ARTIST),
                    it.getStringExtra(EXTRA_PATH),
                    it.getBooleanExtra(EXTRA_ONLINE, false));
            return START_STICKY;
        }
        return START_STICKY;
    }

    /**
     * 用户从最近任务里划掉 App：播放不该跟着停。
     * 显式忽略，让前台服务继续跑（真正停止只能点通知的 ✕）。
     */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        try {
            android.util.Log.w("Player", "任务被划掉，保留播放服务");
            saveState();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 控制

    private boolean isPlaying() {
        try {
            return mp != null && prepared && mp.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    private void resume() {
        try {
            requestFocus();
            mp.start();
            wantPlaying = true;
            set(true, false, mp.getCurrentPosition(), mp.getDuration());
            notifyUpdate();
        } catch (Throwable ignored) {
        }
    }

    private void toggle() {
        if (!prepared || mp == null) {
            // 服务刚被系统回收、还没准备好：以前这里直接 return，
            // 用户点了半天没反应（"想要继续还点不动"）。
            // 现在改成把上次那首续上。
            android.util.Log.w("Player", "未就绪，toggle 转续播");
            // 用户手动点了，就把自动重连的失败计数清掉。
            // 否则 retryCount 顶到 4 之后 recover() 直接 return，
            // 表现为"按钮彻底死了，怎么点都不响"。
            retryCount = 0;
            recovering = false;
            synchronized (LOCK) {
                sPlaying = false;
                sLoading = true;
                sNote = "正在恢复";
            }
            notifyUpdate();
            resumeSaved();
            return;
        }
        try {
            if (mp.isPlaying()) {
                mp.pause();
                wantPlaying = false;
                set(false, false, mp.getCurrentPosition(), mp.getDuration());
            } else {
                // 重新开声前先把音频焦点抢回来，否则别的 App 拿着焦点时
                // 我们 start() 了也是哑的，用户以为"点了没反应"。
                requestFocus();
                retryCount = 0;
                recovering = false;
                prepAt = 0;
                mp.start();
                wantPlaying = true;
                lastWatch = SystemClock.elapsedRealtime();
                set(true, false, mp.getCurrentPosition(), mp.getDuration());
            }
            notifyUpdate();
        } catch (Throwable ignored) {
            // mp 已经坏掉了：丢掉重新来一遍，而不是让按钮像坏了一样
            android.util.Log.w("Player", "toggle 失败，重连");
            retryCount = 0;
            recovering = false;
            recover("toggle 异常");
        }
    }

    private void seek(int ms) {
        if (mp == null) {
            return;
        }
        if (!prepared) {
            pendingSeek = ms;
            return;
        }
        try {
            mp.seekTo(ms);
            pushProgress(ms, mp.getDuration());
        } catch (Throwable ignored) {
        }
    }

    private void stopPlayback() {
        stopPlayback(false);
    }

    /**
     * @param keepForeground 换曲时要传 true。
     *
     * 这是"后台放着放着自己停"的真正病根：
     * playNew() 会先 stopPlayback()，而老代码无条件 stopForeground(true)，
     * 把服务从"前台"降级成普通后台服务。Android 12+ 之后，从后台再调
     * startForeground() 会被直接拒绝（日志里就是
     * "Service.startForeground() not allowed due to mAllowStartForeground false"），
     * 于是服务只能以普通后台身份待着，系统一进入 idle 就把它停掉：
     * "Stopping service due to app idle"。
     * 所以换曲时绝不能丢前台身份，只有用户真的按停止才丢。
     */
    private void stopPlayback(boolean keepForeground) {
        ui.removeCallbacks(ticker);
        try {
            if (mp != null) {
                mp.reset();
                mp.release();
            }
        } catch (Throwable ignored) {
        }
        mp = null;
        prepared = false;
        curBvid = "";
        stalled = 0;
        lastPos = -1;
        lastPosAt = 0;
        ducked = -1;
        AudioCache.unpin();
        if (!keepForeground) {
            // 只有用户真的按了停止才回收这三样。
            //
            // 换曲（keepForeground=true）以前也走这里，等于每换一首歌就把
            // 音频焦点和 CPU/Wi-Fi 锁丢掉一次，再在新歌 prepare 期间慢慢抢回来。
            // 那几秒正是最脆的时候：别的 App 随便一声提示音都能把焦点拿走，
            // 新歌起来就是静音的，听感就是"换了一首就不响了"。
            wantPlaying = false;
            recovering = false;
            retryCount = 0;
            focusPaused = false;
            focusRetryAt = 0;
            lastSrc = "";
            dropFocus();
            releaseLocks();
            synchronized (LOCK) {
                sBvid = "";
                sTitle = "";
                sArtist = "";
                sPlaying = false;
                sLoading = false;
                sPos = 0;
                sDur = 0;
            }
            try {
                stopForeground(true);
            } catch (Throwable ignored) {
            }
        }
    }

    private void playQueueItem(VideoItem v) {
        if (v == null || v.bvid.length() == 0) {
            return;
        }
        String local = localPathOf(v);
        boolean hasLocal = local != null && local.length() > 0 && new File(local).exists();
        if (hasLocal) {
            playNew(v.bvid, v.title, v.author, local, false);
        } else {
            playNew(v.bvid, v.title, v.author, "", true);
        }
    }

    /** 歌单条目在磁盘上的 mp3：先查下载记录，再查媒体库。 */
    static String localPathOf(VideoItem v) {
        return localPathOf(mApp, v);
    }

    /**
     * 同上，但显式给 Context。
     * 服务还没起来的时候 mApp 是 null，用静态字段会 NPE，
     * 从播放列表点行切歌正好走这条路。
     */
    static String localPathOf(Context c, VideoItem v) {
        if (v == null) {
            return null;
        }
        Context ctx = c != null ? c.getApplicationContext() : mApp;
        if (ctx == null) {
            return null;
        }
        String p = Downloaded.pathOf(ctx, v.bvid);
        if (p != null && p.length() > 0 && new File(p).exists()) {
            return p;
        }
        Library.Entry e = Library.find(ctx, v.bvid);
        if (e != null && e.path.length() > 0) {
            String abs = Store.absoluteOf(e.path);
            if (abs.length() > 0 && new File(abs).exists()) {
                return abs;
            }
            if (new File(e.path).exists()) {
                return e.path;
            }
        }
        return null;
    }

    /**
     * 按 bvid / 标题找本地 mp3。播放页跟着切歌时需要，扫不到就用标题拼。
     */
    public static String localPathOf(String bvid, String title, String artist) {
        if (bvid == null) {
            bvid = "";
        }
        if (mApp != null && bvid.length() > 0) {
            String p = Downloaded.pathOf(mApp, bvid);
            if (p != null && p.length() > 0 && new File(p).exists()) {
                return p;
            }
            if (mApp != null) {
                Library.Entry e = Library.find(mApp, bvid);
                if (e != null && e.path.length() > 0) {
                    String abs = Store.absoluteOf(e.path);
                    if (abs.length() > 0 && new File(abs).exists()) {
                        return abs;
                    }
                }
            }
        }
        if (title != null && title.length() > 0) {
            String safe = title.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
            if (safe.length() > 80) {
                safe = safe.substring(0, 80);
            }
            for (String folder : new String[]{Store.FOLDER, Prefs.DEFAULT_FOLDER}) {
                File f = new File(Store.absoluteOf(folder), safe + ".mp3");
                if (f.exists()) {
                    return f.getAbsolutePath();
                }
            }
        }
        return null;
    }

    private static Context mApp = null;

    private void playNew(final String bvid, final String title, final String artist,
                         final String path, final boolean isOnline) {
        // 换曲不能丢前台身份，否则后台再 startForeground 会被系统拒绝，
        // 服务降级成普通后台，进 idle 就被停（"放着放着自己停"）。
        stopPlayback(true);
        curBvid = bvid;
        curTitle = title == null ? "未知曲目" : title;
        curArtist = artist == null ? "" : artist;
        online = isOnline;
        wantPlaying = true;
        lastWatch = SystemClock.elapsedRealtime();
        prepAt = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            sBvid = curBvid;
            sTitle = curTitle;
            sArtist = curArtist;
            sOnline = isOnline;
            sLoading = true;
            sPlaying = false;
            sPos = 0;
            sDur = 0;
            sError = "";
        }
        try {
            startForeground(NOTI_ID, buildNotification());
        } catch (Throwable ignored) {
        }
        notifyUpdate();

        new Thread(new Runnable() {
            public void run() {
                try {
                    String src;
                    if (isOnline) {
                        VideoItem v = BiliApi.detail(bvid);
                        if (v == null) {
                            throw new Exception("取不到曲目信息");
                        }
                        if (v.title.length() == 0) {
                            v.title = curTitle;
                        }
                        if (v.author.length() == 0) {
                            v.author = curArtist;
                        }
                        BiliApi.AudioStream a = BiliApi.audio(v);
                        String url = a.url;
                        if (url == null || url.length() == 0) {
                            throw new Exception("没有可用音频流");
                        }
                        // 先缓存再播：命中缓存是 0 延迟，否则等文件镜像完再开播。
                        // 这样之后拖动进度条、重复播放都不用再走网络。
                        File hit = AudioCache.hit(PlayerService.this, bvid, url);
                        if (hit != null) {
                            src = hit.getAbsolutePath();
                            android.util.Log.i("Cache", "命中 " + hit.getName()
                                    + " " + hit.length() + " B");
                        } else {
                            android.util.Log.i("Cache", "未命中，开始缓存 " + bvid);
                            synchronized (LOCK) {
                                sNote = "缓存中";
                            }
                            notifyUpdate();
                            File got = AudioCache.fetch(PlayerService.this, bvid, url,
                                    "https://www.bilibili.com/", "https://www.bilibili.com",
                                    new AudioCache.Progress() {
                                        public void onProgress(long done, long total) {
                                            if (total <= 0) {
                                                return;
                                            }
                                            String t = "缓存 " + (done * 100 / total) + "%";
                                            synchronized (LOCK) {
                                                sNote = t;
                                            }
                                            notifyUpdate();
                                        }
                                    });
                            if (got != null) {
                                src = got.getAbsolutePath();
                            } else {
                                // 缓存失败就直接在线播，不能让用户听不了
                                src = url;
                            }
                            synchronized (LOCK) {
                                sNote = "";
                            }
                        }
                        // 记录到"听过的音乐"
                        try {
                            Library.markPlayed(PlayerService.this, bvid, v.title, v.author,
                                    v.durationSec, v.pic, "");
                        } catch (Throwable ignored) {
                        }
                    } else {
                        src = path;
                    }
                    final String s2 = src;
                    final boolean cached = isOnline && src.startsWith(
                            AudioCache.dir(PlayerService.this).getAbsolutePath());
                    ui.post(new Runnable() {
                        public void run() {
                            begin(s2, cached);
                        }
                    });
                } catch (final Throwable t) {
                    synchronized (LOCK) {
                        sLoading = false;
                        sError = t.getMessage() == null ? "无法在线播放" : t.getMessage();
                    }
                    notifyUpdate();
                }
            }
        }, "player-prepare").start();
    }

    private void begin(final String src) {
        begin(src, false);
    }

    /**
     * 断流自救：还从同一个源、跳到刚才的位置重新开一次。
     * 缓存文件断了通常会直接成功；在线流 URL 过期就重新解析一次播放地址。
     */
    private void recover(final String why) {
        // 以前这里是 retryCount >= 4 就直接 return：第 5 次断流就永久放弃，
        // 听感就是"放着放着自己停了，而且再也起不来"。
        // 现在只要用户还想听，就一直救，只把间隔逐次拉长，
        // 免得网络真断时每秒重建一次播放器把电量耗光。
        if (recovering) {
            return;
        }
        final int at = Math.max(0, (lastPos > 0 ? lastPos : sPos) - 1200);
        final String src = lastSrc;
        final boolean cached = lastSrcCached;
        if (src.length() == 0) {
            return;
        }
        recovering = true;
        retryCount++;
        android.util.Log.w("Player", "重连 #" + retryCount + " (" + why + ") @" + at);
        ui.removeCallbacks(ticker);
        try {
            if (mp != null) {
                mp.reset();
                mp.release();
            }
        } catch (Throwable ignored) {
        }
        mp = null;
        prepared = false;
        pendingSeek = at;
        // 重建等同于一次新的准备：重新计宽限期，
        // 免得看门狗在 prepareAsync 还没回调时又判一次"播放器丢失"，形成死循环重连。
        prepAt = SystemClock.elapsedRealtime();
        holdLocks();
        if (!cached && online && curBvid.length() > 0 && retryCount >= 2) {
            // 在线地址有签名时效，第二次重连就换一条新的
            new Thread(new Runnable() {
                public void run() {
                    String s = src;
                    try {
                        VideoItem v = BiliApi.detail(curBvid);
                        if (v != null) {
                            BiliApi.AudioStream a = BiliApi.audio(v);
                            if (a.url != null && a.url.length() > 0) {
                                s = a.url;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    final String s2 = s;
                    ui.post(new Runnable() {
                        public void run() {
                            recovering = false;
                            begin(s2, cached);
                        }
                    });
                }
            }, "player-retry").start();
            return;
        }
        ui.post(new Runnable() {
            public void run() {
                recovering = false;
                begin(src, cached);
            }
        });
    }

    private void begin(final String src, final boolean isLocalCached) {
        try {
            lastSrc = src;
            lastSrcCached = isLocalCached;
            lastPos = -1;
            lastPosAt = SystemClock.elapsedRealtime();
            stalled = 0;
            holdLocks();
            requestFocus();
            // 钉住正在播的缓存文件，清缓存不许把它删掉
            try {
                if (src.startsWith(AudioCache.dir(this).getAbsolutePath())) {
                    AudioCache.pin(new File(src));
                } else {
                    AudioCache.unpin();
                }
            } catch (Throwable ignored) {
            }
            mp = new MediaPlayer();
            // 息屏后 CPU 不被挂起，MediaPlayer 才不会因为喂不上数据而停
            try {
                mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            } catch (Throwable ignored) {
            }
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            if (online && !isLocalCached) {
                Map<String, String> h = new HashMap<String, String>();
                h.put("User-Agent", Net.UA);
                h.put("Referer", "https://www.bilibili.com/");
                h.put("Origin", "https://www.bilibili.com");
                mp.setDataSource(this, android.net.Uri.parse(src), h);
            } else {
                mp.setDataSource(src);
            }
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer p) {
                    prepared = true;
                    lastPos = -1;
                    lastPosAt = SystemClock.elapsedRealtime();
                    stalled = 0;
                    // 能正常开播就说明重连成功了，把失败计数清掉，
                    // 否则几次以后 retryCount 顶到 4，就再也不自救了。
                    retryCount = 0;
                    recovering = false;
                    lastWatch = SystemClock.elapsedRealtime();
                    prepAt = 0;   // 准备阶段结束，看门狗恢复正常监管
                    synchronized (LOCK) {
                        sLoading = false;
                        sError = "";
                        sNote = "";
                    }
                    if (pendingSeek >= 0) {
                        try {
                            p.seekTo(pendingSeek);
                        } catch (Throwable ignored) {
                        }
                        pendingSeek = -1;
                    }
                    try {
                        p.start();
                        set(true, false, p.getCurrentPosition(), p.getDuration());
                    } catch (Throwable ignored) {
                    }
                    ui.removeCallbacks(ticker);
                    ui.post(ticker);
                    notifyUpdate();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer p) {
                    retryCount = 0;
                    stalled = 0;
                    lastPos = -1;
                    // 先撤掉"想放"的意图，否则看门狗会在换曲的空档里
                    // 把已经放完的这一首又 start 一遍（听感就是"自己重头再来"）。
                    // playQueueItem 里会重新置回 true。
                    wantPlaying = false;
                    synchronized (LOCK) {
                        sPlaying = false;
                        sPos = p.getDuration();
                    }
                    notifyUpdate();
                    // 一首放完 → 按当前模式接着放。单曲循环原地重来，
                    // 随机跳别的，列表循环顺延。
                    // 注意：不能在这个回调里直接 release 自己，切到主线程再换曲。
                    ui.post(new Runnable() {
                        public void run() {
                            try {
                                PlayQueue.restore(PlayerService.this);
                                VideoItem nv = PlayQueue.advanceOnComplete(PlayerService.this);
                                if (nv != null && nv.bvid.length() > 0) {
                                    android.util.Log.i("Queue", "completion -> next " + nv.title
                                            + " (" + (PlayQueue.index() + 1) + "/"
                                            + PlayQueue.size() + ")");
                                    playQueueItem(nv);
                                } else {
                                    // 队列空了/取不到下一首：明确停下，别让看门狗
                                    // 每隔 3 秒去戳一个已经结束的播放器。
                                    wantPlaying = false;
                                }
                            } catch (Throwable ignored) {
                                wantPlaying = false;
                            }
                        }
                    });
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer p, int w, int e) {
                    prepared = false;
                    // 报错即准备阶段结束：清掉宽限期，让看门狗立刻接手指挥重连，
                    // 否则它会以为还在准备，白等 25 秒。
                    prepAt = 0;
                    // 报错就自己救，不设上限——上限一到就是"自己停了再也起不来"。
                    if (lastSrc.length() > 0) {
                        synchronized (LOCK) {
                            sLoading = true;
                            sNote = "重新连接";
                        }
                        notifyUpdate();
                        ui.post(new Runnable() {
                            public void run() {
                                recover("onError");
                            }
                        });
                        return true;
                    }
                    synchronized (LOCK) {
                        sLoading = false;
                        sPlaying = false;
                        sError = "播放失败 (code " + e + ")";
                    }
                    notifyUpdate();
                    return true;
                }
            });
            mp.prepareAsync();
        } catch (Throwable t) {
            prepared = false;
            if (lastSrc.length() > 0) {
                ui.post(new Runnable() {
                    public void run() {
                        recover("prepare 异常");
                    }
                });
                return;
            }
            synchronized (LOCK) {
                sLoading = false;
                sError = t.getMessage() == null ? "播放失败" : t.getMessage();
            }
            notifyUpdate();
        }
    }

    @Override
    public void onDestroy() {
        if (mp != null && prepared) {
            saveState();
        }
        // 服务已经要没了，前台身份没有意义，正常回收即可
        stopPlayback(false);
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
                session = null;
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------ 通知

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CH_ID, "播放",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
    }

    /**
     * 通知按钮必须用 getForegroundService。
     * PendingIntent.getService() 触发的启动在 Android 12+ 属于"后台启动"，
     * 系统会以 "Background started FGS: Disallowed" 直接把前台提升拒掉
     * （就是用户点的那个"继续"点不动）。getForegroundService 由系统代办，
     * 天然带 BFSL 豁免，允许在后台把服务升上前台。
     */
    private PendingIntent servicePi(int req, Intent i, int flags) {
        if (Build.VERSION.SDK_INT >= 26) {
            return PendingIntent.getForegroundService(this, req, i, flags);
        }
        return PendingIntent.getService(this, req, i, flags);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pf = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            pf |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent content = PendingIntent.getActivity(this, 1, open, pf);

        Intent ti = new Intent(this, PlayerService.class);
        ti.setAction(ACTION_TOGGLE);
        PendingIntent togglePi = servicePi(2, ti, pf);
        Intent si = new Intent(this, PlayerService.class);
        si.setAction(ACTION_STOP);
        PendingIntent stopPi = servicePi(3, si, pf);
        Intent ni = new Intent(this, PlayerService.class);
        ni.setAction(ACTION_NEXT);
        PendingIntent nextPi = servicePi(4, ni, pf);
        Intent vi = new Intent(this, PlayerService.class);
        vi.setAction(ACTION_PREV);
        PendingIntent prevPi = servicePi(5, vi, pf);

        boolean playing;
        String title, artist;
        synchronized (LOCK) {
            playing = sPlaying;
            title = sTitle;
            artist = sArtist;
        }

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        b.setContentTitle(title.length() == 0 ? "拾音" : title)
                .setContentText(artist.length() == 0 ? "在线播放" : artist)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(content)
                // 一直保持常驻：暂停时如果允许划掉，很多 ROM 会顺手把
                // Service 一起干掉，于是"听着听着自己停了、点也点不动"。
                // 真停止只走通知里的 ✕（或界面上的停止）。
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_previous,
                        "上一首", prevPi).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_pause,
                        playing ? "暂停" : "播放", togglePi).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_next,
                        "下一首", nextPi).build());
        if (Build.VERSION.SDK_INT >= 21) {
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
        }
        return b.build();
    }

    private void notifyUpdate() {
        syncSession();
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTI_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 静态入口

    public static void play(Context c, String bvid, String title, String artist,
                            boolean online, String path) {
        Intent i = new Intent(c, PlayerService.class);
        i.setAction(ACTION_PLAY);
        i.putExtra(EXTRA_BVID, bvid);
        i.putExtra(EXTRA_TITLE, title);
        i.putExtra(EXTRA_ARTIST, artist);
        i.putExtra(EXTRA_ONLINE, online);
        i.putExtra(EXTRA_PATH, path);
        start(c, i);
    }

    public static void toggle(Context c) {
        Intent i = new Intent(c, PlayerService.class);
        i.setAction(ACTION_TOGGLE);
        start(c, i);
    }

    public static void next(Context c) {
        Intent i = new Intent(c, PlayerService.class);
        i.setAction(ACTION_NEXT);
        start(c, i);
    }

    public static void prev(Context c) {
        Intent i = new Intent(c, PlayerService.class);
        i.setAction(ACTION_PREV);
        start(c, i);
    }

    public static void stop(Context c) {
        Intent i = new Intent(c, PlayerService.class);
        i.setAction(ACTION_STOP);
        start(c, i);
    }

    public static void seekTo(Context c, int ms) {
        android.util.Log.i("Seek", "seek -> " + ms + " ms");
        Intent i = new Intent(c, PlayerService.class);
        i.setAction(ACTION_SEEK);
        i.putExtra(EXTRA_SEEK, ms);
        start(c, i);
    }

    /**
     * 从「播放列表」面板点某一行：队列已经切到那一首，这里只负责让它真的响。
     * 走 ACTION_PLAY 而不是加新 action，进程被回收重建后也能正常工作。
     */
    public static void playQueueAt(Context c, int i) {
        PlayQueue.restore(c);
        VideoItem v = PlayQueue.select(c, i);
        if (v == null || v.bvid.length() == 0) {
            return;
        }
        String local = localPathOf(c, v);
        boolean hasLocal = local != null && local.length() > 0 && new File(local).exists();
        play(c, v.bvid, v.title, v.author, !hasLocal, hasLocal ? local : "");
    }

    private static void start(Context c, Intent i) {
        try {
            // 服务已经在跑（本轮修复后它基本不会死）→ 直接 startService。
            // 只有进程真被回收了才用 startForegroundService，因为后者要求
            // 5 秒内必须 startForeground()，而我们只在 onStartCommand 里做，
            // 从后台拉起的情形系统会拒绝（mAllowStartForeground false）。
            boolean alive = false;
            try {
                android.app.ActivityManager am = (android.app.ActivityManager)
                        c.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    for (android.app.ActivityManager.RunningServiceInfo r
                            : am.getRunningServices(Integer.MAX_VALUE)) {
                        if (r.service != null
                                && PlayerService.class.getName().equals(r.service.getClassName())) {
                            alive = true;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (alive) {
                c.startService(i);
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                c.startForegroundService(i);
            } else {
                c.startService(i);
            }
        } catch (Throwable t) {
            // 兜底：startForegroundService 被拒时退成普通 startService，
            // 服务自身在 onStartCommand 里会再尝试提权。
            try {
                c.startService(i);
            } catch (Throwable ignored) {
            }
        }
    }
}
