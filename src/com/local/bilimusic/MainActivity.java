package com.local.bilimusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 主界面：搜索 / 链接下载 / 收藏。 */
public class MainActivity extends Activity {

    private static final int BG = 0xFF0F1115;
    private static final int CARD = 0xFF1A1D24;
    private static final int CARD2 = 0xFF22262F;
    private static final int TEXT = 0xFFEDEFF3;
    private static final int SUB = 0xFF9AA3B2;
    private static final int ACCENT = 0xFFFB7299;
    private static final int OKC = 0xFF3DDC84;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    private EditText input;
    private ListView list;
    private TextView emptyView;
    private TextView statusBar;
    private ProgressBar topProgress;
    private TextView tabSearch, tabFav, tabLib, tabHist;

    private final List<VideoItem> data = new ArrayList<VideoItem>();
    private final Map<String, String> downloadState = new HashMap<String, String>();
    /** bvid -> 0..100 的下载/转码总进度，行内进度条直接读。 */
    private final Map<String, Integer> downloadPct = new HashMap<String, Integer>();
    /** bvid -> 当前阶段文案，如"下载音频 42%"。 */
    private final Map<String, String> downloadNote = new HashMap<String, String>();
    /** bvid -> 已落盘的 mp3 路径，从磁盘恢复，不依赖内存。 */
    private Map<String, String> doneMap = new HashMap<String, String>();
    private final Map<String, Bitmap> coverCache = new HashMap<String, Bitmap>();
    private RowAdapter adapter;
    private boolean showingFav = false;
    private boolean showingLib = false;
    private boolean showingHist = false;
    private int page = 1;
    private String lastKeyword = "";
    private Button loadMoreBtn;
    private Button newPlBtn;
    private Button plPlayBtn;
    private Button plBackBtn;
    /** 歌单页 / 歌单详情页的状态。playlistName 为空表示没进某个歌单。 */
    private boolean showingPl = false;
    private String playlistName = "";
    private final List<Playlists.Pl> plData = new ArrayList<Playlists.Pl>();
    private PlAdapter plAdapter;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 下载目录可能是用户自定义的，所有 Store.* 都依赖它，必须先初始化
        Store.init(this);
        buildUi();
        // 改名前下载的歌搬到新目录，再读记录（记录会自动认领新路径）
        try {
            int moved = Store.migrateOldFolder(this);
            if (moved > 0) {
                toast("已把 " + moved + " 首歌迁移到 Music/" + Store.APP_FOLDER);
            }
        } catch (Exception ignored) {
        }
        doneMap = Downloaded.load(this);
        showFavorites();
        // 从别的 app 分享/打开 B 站链接进来
        handleIncoming(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // app 已经在后台时再分享进来，也要能接住
        handleIncoming(intent);
    }

    /** 在歌单详情里按返回先回歌单列表，避免一路退到桌面。 */
    @Override
    public void onBackPressed() {
        if (showingPl && playlistName.length() > 0) {
            showPlaylists();
            return;
        }
        super.onBackPressed();
    }

    /** 解析分享/打开链接带进来的 B 站地址或纯 bvid。 */
    private void handleIncoming(Intent intent) {
        if (intent == null) {
            return;
        }
        String act = intent.getAction();
        String text = null;
        if (Intent.ACTION_SEND.equals(act)) {
            text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text == null) {
                CharSequence cs = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if (cs != null) {
                    text = cs.toString();
                }
            }
        } else if (Intent.ACTION_VIEW.equals(act)) {
            if (intent.getData() != null) {
                text = intent.getData().toString();
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(act)) {
            java.util.ArrayList<?> list =
                    intent.getParcelableArrayListExtra(Intent.EXTRA_TEXT) != null
                            ? intent.getParcelableArrayListExtra(Intent.EXTRA_TEXT) : null;
            java.util.ArrayList<CharSequence> cs =
                    intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT);
            if (cs != null && cs.size() > 0 && cs.get(0) != null) {
                text = cs.get(0).toString();
            } else if (list != null && list.size() > 0 && list.get(0) != null) {
                text = list.get(0).toString();
            }
        }
        if (text == null || text.trim().length() == 0) {
            return;
        }
        // 分享文案里常带一堆废话，只把 bvid / 链接抠出来
        String target = extractLink(text);
        // 清掉 intent，避免转屏重新触发
        setIntent(new Intent(Intent.ACTION_MAIN));
        if (target.length() == 0) {
            setStatus("这条分享里没找到 B 站链接");
            return;
        }
        if (input != null) {
            input.setText(target);
        }
        // 走"粘贴链接"分支；短链要在后台展开，不能卡 UI
        resolveAny(target);
    }

    /** 解析任意链接：短链先联网展开，拿到 bvid 再取详情。 */
    private void resolveAny(final String target) {
        final String direct = BiliApi.parseBvid(target);
        if (direct != null) {
            resolveLink(direct);
            return;
        }
        setBusy("正在展开短链…");
        pool.execute(new Runnable() {
            public void run() {
                final String bv = BiliApi.resolveShortLink(target);
                ui.post(new Runnable() {
                    public void run() {
                        clearBusy();
                        if (bv != null) {
                            resolveLink(bv);
                        } else {
                            setStatus("这个短链打不开，换个链接试试");
                        }
                    }
                });
            }
        });
    }

    /** 从任意文本里取出 bvid / av 号 / B 站链接。 */
    private static String extractLink(String raw) {
        String t = raw.replace('\u3000', ' ').trim();
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("BV[0-9A-Za-z]{10}").matcher(t);
        if (m.find()) {
            return m.group();
        }
        m = java.util.regex.Pattern.compile("(?i)\\bav(\\d{1,12})\\b").matcher(t);
        if (m.find()) {
            return "av" + m.group(1);
        }
        // b23.tv 短链原样带出去，交给 BiliApi 联网展开
        m = java.util.regex.Pattern.compile("https?://(?:b23\\.tv|bili2233\\.cn)/\\S+").matcher(t);
        if (m.find()) {
            return m.group().replaceAll("[,，。、;；)）】\"'<>]+$", "");
        }
        // 只有 URL 里才认纯数字
        m = java.util.regex.Pattern.compile("(https?://\\S+)").matcher(t);
        while (m.find()) {
            String url = m.group(1);
            java.util.regex.Matcher n =
                    java.util.regex.Pattern.compile("/video/(\\d{1,12})").matcher(url);
            if (n.find()) {
                return "av" + n.group(1);
            }
        }
        return "";
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 用户可能在系统里删了歌，回来时重新核对一遍
        Map<String, String> now = Downloaded.load(this);
        if (!now.equals(doneMap)) {
            doneMap = now;
            if (adapter != null) {
                adapter.notifyDataSetChanged();
            }
        }
    }

    // ------------------------------------------------------------------ UI

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private GradientDrawable round(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // 顶部标题栏
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(14), dp(12), dp(10));
        TextView title = new TextView(this);
        title.setText("拾音");
        title.setTextColor(TEXT);
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView hint = new TextView(this);
        hint.setText("B站音源 · 转标准MP3");
        hint.setTextColor(SUB);
        hint.setTextSize(11);
        bar.addView(hint);
        root.addView(bar);

        // Tab：搜索 / 收藏 / 我的歌单 / 听过
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(10), 0, dp(10), dp(6));
        tabSearch = makeTab("搜索");
        tabFav = makeTab("收藏");
        tabLib = makeTab("歌单");
        tabHist = makeTab("听过");
        tabs.addView(tabSearch, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(6);
        tabs.addView(tabFav, tp);
        LinearLayout.LayoutParams tp2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp2.leftMargin = dp(6);
        tabs.addView(tabLib, tp2);
        LinearLayout.LayoutParams tp3 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp3.leftMargin = dp(6);
        tabs.addView(tabHist, tp3);
        tabSearch.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                switchToSearch();
            }
        });
        tabFav.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showFavorites();
            }
        });
        tabLib.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showPlaylists();
            }
        });
        tabHist.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showHistory();
            }
        });
        root.addView(tabs);

        // 搜索行
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setPadding(dp(12), dp(4), dp(12), dp(6));
        input = new EditText(this);
        input.setHint("搜歌名，或粘贴 B 站视频链接");
        input.setHintTextColor(0xFF6B7280);
        input.setTextColor(TEXT);
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setBackground(round(CARD, 12));
        input.setPadding(dp(14), dp(11), dp(14), dp(11));
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        searchRow.addView(input, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button go = new Button(this);
        go.setText("搜索");
        go.setAllCaps(false);
        go.setTextSize(14);
        go.setTextColor(Color.WHITE);
        go.setTypeface(Typeface.DEFAULT_BOLD);
        go.setBackground(round(ACCENT, 12));
        go.setPadding(dp(18), dp(10), dp(18), dp(10));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gp.leftMargin = dp(8);
        searchRow.addView(go, gp);
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                onSearchClicked();
            }
        });
        root.addView(searchRow);

        // 状态条
        FrameLayout statusWrap = new FrameLayout(this);
        topProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        topProgress.setMax(1000);
        topProgress.setVisibility(View.GONE);
        // 默认进度条太细又是主题色，这里换成 6dp 的粉色条，看得见
        GradientDrawable track = round(0xFF262A33, 3);
        GradientDrawable barGrad = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFFB7299, 0xFFFF9EB8});
        barGrad.setCornerRadius(dp(3));
        topProgress.setProgressDrawable(new android.graphics.drawable.ClipDrawable(
                barGrad, Gravity.LEFT, android.graphics.drawable.ClipDrawable.HORIZONTAL));
        topProgress.setBackground(track);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        pp.gravity = Gravity.BOTTOM;
        statusWrap.addView(topProgress, pp);
        statusBar = new TextView(this);
        statusBar.setTextColor(SUB);
        statusBar.setTextSize(12);
        statusBar.setPadding(dp(16), dp(4), dp(16), dp(6));
        statusBar.setText("输入关键词搜索，或直接粘贴 B 站链接后点“搜索”");
        statusWrap.addView(statusBar);
        root.addView(statusWrap);

        // 列表
        FrameLayout listWrap = new FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setPadding(dp(12), 0, dp(12), dp(8));
        list.setClipToPadding(false);
        list.setBackgroundColor(BG);
        list.setVerticalScrollBarEnabled(false);
        adapter = new RowAdapter();
        plAdapter = new PlAdapter();
        list.setAdapter(adapter);
        listWrap.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(this);
        emptyView.setTextColor(SUB);
        emptyView.setTextSize(13);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(30), dp(40), dp(30), dp(30));
        emptyView.setText("还没有内容\n\n在上面搜索歌名，或者粘贴 B 站视频链接\n下载后会自动转成标准 MP3 存到 " + Store.FOLDER);
        emptyView.setVisibility(View.GONE);
        listWrap.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));
        root.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 底部：加载更多 + 打开目录
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setPadding(dp(12), dp(4), dp(12), dp(10));
        loadMoreBtn = new Button(this);
        loadMoreBtn.setText("加载更多");
        loadMoreBtn.setAllCaps(false);
        loadMoreBtn.setTextSize(13);
        loadMoreBtn.setTextColor(TEXT);
        loadMoreBtn.setBackground(round(CARD2, 12));
        loadMoreBtn.setVisibility(View.GONE);
        loadMoreBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                doSearch(lastKeyword, page + 1, true);
            }
        });
        bottom.addView(loadMoreBtn, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        newPlBtn = new Button(this);
        newPlBtn.setText("＋ 新建歌单");
        newPlBtn.setAllCaps(false);
        newPlBtn.setTextSize(13);
        newPlBtn.setTextColor(Color.WHITE);
        newPlBtn.setTypeface(Typeface.DEFAULT_BOLD);
        newPlBtn.setBackground(round(ACCENT, 12));
        newPlBtn.setVisibility(View.GONE);
        newPlBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                promptNewPlaylist();
            }
        });
        bottom.addView(newPlBtn, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        plPlayBtn = new Button(this);
        plPlayBtn.setText("▶ 播放全部");
        plPlayBtn.setAllCaps(false);
        plPlayBtn.setTextSize(13);
        plPlayBtn.setTextColor(Color.WHITE);
        plPlayBtn.setTypeface(Typeface.DEFAULT_BOLD);
        plPlayBtn.setBackground(round(ACCENT, 12));
        plPlayBtn.setVisibility(View.GONE);
        plPlayBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (playlistName.length() > 0) {
                    playPlaylist(playlistName);
                }
            }
        });
        bottom.addView(plPlayBtn, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button plBack = new Button(this);
        plBack.setText("返回");
        plBack.setAllCaps(false);
        plBack.setTextSize(13);
        plBack.setTextColor(TEXT);
        plBack.setBackground(round(CARD2, 12));
        plBack.setVisibility(View.GONE);
        plBack.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showPlaylists();
            }
        });
        plBackBtn = plBack;
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.leftMargin = dp(8);
        bottom.addView(plBack, bp);
        Button openDir = new Button(this);
        openDir.setText("目录");
        openDir.setAllCaps(false);
        openDir.setTextSize(13);
        openDir.setTextColor(TEXT);
        openDir.setBackground(round(CARD2, 12));
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        op.leftMargin = dp(8);
        bottom.addView(openDir, op);
        openDir.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openMusicFolder();
            }
        });
        Button setBtn = new Button(this);
        setBtn.setText("设置");
        setBtn.setAllCaps(false);
        setBtn.setTextSize(13);
        setBtn.setTextColor(TEXT);
        setBtn.setBackground(round(CARD2, 12));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.leftMargin = dp(8);
        bottom.addView(setBtn, sp);
        setBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showSettings();
            }
        });
        root.addView(bottom);

        setContentView(root);
        applyInsets(root);
    }

    private void applyInsets(View root) {
        if (Build.VERSION.SDK_INT >= 21) {
            root.setFitsSystemWindows(true);
        }
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
    }

    private TextView makeTab(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(9), 0, dp(9));
        t.setTextColor(SUB);
        t.setBackground(round(CARD, 10));
        return t;
    }

    /** 只让一个标签高亮。四个"当前在看什么"的标志由各 show* 自己设。 */
    private void setTab(int which) {
        TextView[] all = {tabSearch, tabFav, tabLib, tabHist};
        for (int i = 0; i < all.length; i++) {
            boolean on = i == which;
            all[i].setTextColor(on ? Color.WHITE : SUB);
            all[i].setBackground(round(on ? ACCENT : CARD, 10));
        }
    }

    /** 切换到某个页面时先把"在看什么"清干净，免得行渲染走进上一个页面的分支。 */
    private void clearFlags() {
        showingFav = false;
        showingLib = false;
        showingHist = false;
        showingPl = false;
        if (newPlBtn != null) {
            newPlBtn.setVisibility(View.GONE);
        }
        if (plPlayBtn != null) {
            plPlayBtn.setVisibility(View.GONE);
        }
        if (plBackBtn != null) {
            plBackBtn.setVisibility(View.GONE);
        }
    }

    private void setStatus(String s) {
        statusBar.setText(s);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // -------------------------------------------------------------- actions

    private void onSearchClicked() {
        String q = input.getText().toString().trim();
        if (q.length() == 0) {
            toast("先输入歌名或粘贴链接");
            return;
        }
        // 是链接/BV号就走直接解析（短链也能处理）
        if (BiliApi.parseBvid(q) != null
                || q.contains("b23.tv") || q.contains("bili2233.cn")) {
            resolveAny(q);
            return;
        }
        doSearch(q, 1, false);
    }

    /** 粘贴的是链接：解析成一条可直接下载的条目。 */
    private void resolveLink(final String bvid) {
        setBusy("正在解析链接…");
        pool.execute(new Runnable() {
            public void run() {
                try {
                    final VideoItem v = BiliApi.detail(bvid);
                    ui.post(new Runnable() {
                        public void run() {
                            clearBusy();
                            data.clear();
                            data.add(v);
                            setTab(0);
                            loadMoreBtn.setVisibility(View.GONE);
                            adapter.notifyDataSetChanged();
                            updateEmpty();
                            setStatus("已解析：" + v.title + "  ·  " + v.durationText()
                                    + "  ·  点“下载 MP3”开始");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            clearBusy();
                            setStatus("链接解析失败：" + msg(e));
                            toast("解析失败，检查链接或网络");
                        }
                    });
                }
            }
        });
    }

    private void doSearch(final String kw, final int pg, final boolean append) {
        setBusy(pg == 1 ? "正在搜索“" + kw + "”…" : "正在加载第 " + pg + " 页…");
        pool.execute(new Runnable() {
            public void run() {
                try {
                    final List<VideoItem> got = BiliApi.search(kw, pg);
                    ui.post(new Runnable() {
                        public void run() {
                            clearBusy();
                            lastKeyword = kw;
                            page = pg;
                            setTab(0);
                            if (!append) {
                                data.clear();
                            }
                            data.addAll(got);
                            adapter.notifyDataSetChanged();
                            loadMoreBtn.setVisibility(got.size() >= 15
                                    ? View.VISIBLE : View.GONE);
                            updateEmpty();
                            setStatus(got.isEmpty()
                                    ? "没有搜到结果，换个关键词试试"
                                    : "共 " + data.size() + " 条结果 · 点右侧按钮下载");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            clearBusy();
                            setStatus("搜索失败：" + msg(e));
                            toast("搜索失败：" + msg(e));
                        }
                    });
                }
            }
        });
    }

    private void showFavorites() {
        clearFlags();
        showingFav = true;
        final List<VideoItem> favs = Favorites.load(this);
        data.clear();
        data.addAll(favs);
        setTab(1);
        loadMoreBtn.setVisibility(View.GONE);
        list.setAdapter(adapter);
        adapter.notifyDataSetChanged();
        updateEmpty();
        setStatus(favs.isEmpty() ? "收藏夹是空的，搜索后点 ☆ 加入收藏"
                : "共收藏 " + favs.size() + " 首");
    }

    /** 「我的歌单」：用户自己建的可编辑歌单列表。 */
    private void showPlaylists() {
        clearFlags();
        showingPl = true;
        playlistName = "";
        setTab(2);
        loadMoreBtn.setVisibility(View.GONE);
        newPlBtn.setVisibility(View.VISIBLE);
        plData.clear();
        plData.addAll(Playlists.load(this));
        list.setAdapter(plAdapter);
        plAdapter.notifyDataSetChanged();
        updateEmpty();
        setStatus(plData.isEmpty()
                ? "还没有歌单，点「＋ 新建歌单」建一个，或者长按任意一首歌加入"
                : "共 " + plData.size() + " 个歌单");
    }

    /** 「已下载」：本地 MP3 一览，旧的「歌单」页就是这个。 */
    private void showDownloaded() {
        clearFlags();
        showingLib = true;
        final List<Library.Entry> rows = Library.downloaded(this);
        data.clear();
        for (Library.Entry e : rows) {
            data.add(toItem(e));
        }
        setTab(2);
        loadMoreBtn.setVisibility(View.GONE);
        list.setAdapter(adapter);
        adapter.notifyDataSetChanged();
        updateEmpty();
        long bytes = 0;
        for (Library.Entry e : rows) {
            if (e.path.length() > 0) {
                File f = new File(Store.absoluteOf(e.path));
                if (f.exists()) {
                    bytes += f.length();
                }
            }
        }
        setStatus(rows.isEmpty()
                ? "还没有下载的歌，搜索后点「下载」"
                : "已下载 " + rows.size() + " 首 · " + (bytes / 1024 / 1024) + " MB");
    }

    /** 打开某个歌单的详情：里面就是可以播、可以删的歌。 */
    private void showPlaylistDetail(String name) {
        clearFlags();
        showingPl = true;
        playlistName = name;
        setTab(2);
        loadMoreBtn.setVisibility(View.GONE);
        data.clear();
        Playlists.Pl pl = Playlists.find(this, name);
        if (pl != null) {
            for (VideoItem v : pl.items) {
                data.add(PlayQueue.copyOf(v));
            }
        }
        list.setAdapter(adapter);
        adapter.notifyDataSetChanged();
        plPlayBtn.setVisibility(View.VISIBLE);
        plBackBtn.setVisibility(View.VISIBLE);
        updateEmpty();
        setStatus("歌单《" + name + "》 共 " + data.size() + " 首");
    }

    /** 「听过的音乐」：按最近播放排序。 */
    private void showHistory() {
        clearFlags();
        showingHist = true;
        final List<Library.Entry> rows = Library.history(this);
        data.clear();
        for (Library.Entry e : rows) {
            data.add(toItem(e));
        }
        setTab(3);
        loadMoreBtn.setVisibility(View.GONE);
        list.setAdapter(adapter);
        adapter.notifyDataSetChanged();
        updateEmpty();
        setStatus(rows.isEmpty()
                ? "还没有播放记录，点任意一首歌播放就会记下来"
                : "共听过 " + rows.size() + " 首");
    }

    /** Library 条目 → 列表行。dur 与封面都从记录里带过来。 */
    private VideoItem toItem(Library.Entry e) {
        VideoItem v = new VideoItem();
        v.bvid = e.bvid;
        v.title = e.title;
        v.author = e.artist;
        v.pic = e.cover;
        v.durationSec = e.durationSec;
        return v;
    }

    /** 绝对路径 → 相对 /sdcard 的路径，Library 里存的都是相对的。 */
    private static String toRelPath(String abs) {
        if (abs == null) {
            return "";
        }
        String p = abs;
        int k = p.indexOf("/storage/emulated/0/");
        if (k >= 0) {
            return p.substring(k + "/storage/emulated/0/".length());
        }
        k = p.indexOf("/sdcard/");
        if (k >= 0) {
            return p.substring(k + "/sdcard/".length());
        }
        if (p.startsWith("/")) {
            return p.substring(1);
        }
        return p;
    }

    /**
     * 歌单里的歌要找本地文件：先按 bvid 查 downloaded.json，
     * 没有的话按 library 里的相对路径拼绝对路径。
     * 磁盘扫描补进来的条目 bvid 是空的，只能靠路径。
     */
    private String localPathOf(VideoItem v) {
        String p = doneMap.get(v.bvid);
        if (p != null && p.length() > 0 && new File(p).exists()) {
            return p;
        }
        Library.Entry e = Library.find(this, v.bvid);
        if (e != null && e.path.length() > 0) {
            String abs = Store.absoluteOf(e.path);
            if (abs.length() > 0 && new File(abs).exists()) {
                return abs;
            }
            if (new File(e.path).exists()) {
                return e.path;
            }
        }
        // 兜底：按标题在下载目录里找同名 mp3
        File dir = new File(Store.absoluteOf(Store.FOLDER));
        String want = v.title + ".mp3";
        File f = new File(dir, want);
        if (f.exists()) {
            return f.getAbsolutePath();
        }
        return null;
    }

    private void switchToSearch() {
        clearFlags();
        setTab(0);
        list.setAdapter(adapter);
        loadMoreBtn.setVisibility(data.size() >= 15 ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
        updateEmpty();
        setStatus(data.isEmpty() ? "输入关键词搜索，或直接粘贴 B 站链接"
                : "共 " + data.size() + " 条");
    }

    private void updateEmpty() {
        boolean empty = list.getAdapter() == plAdapter ? plData.isEmpty() : data.isEmpty();
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (showingLib) {
            emptyView.setText("还没有下载的歌\n\n搜索喜欢的歌，点「下载」\n下载完的 MP3 会自动收进这里");
        } else if (showingPl) {
            emptyView.setText(playlistName.length() > 0
                    ? "这个歌单还是空的\n\n搜索后在歌上长按，选「加入歌单」"
                    : "还没有歌单\n\n点顶部「新建歌单」建一个\n或者长按任意一首歌加入");
        } else if (showingHist) {
            emptyView.setText("还没有播放记录\n\n点任意一首歌开始播放\n听过的会自动记下来，方便再找");
        } else if (showingFav) {
            emptyView.setText("收藏夹还是空的\n\n搜索喜欢的歌，点 ☆ 收藏\n下次打开还在");
        } else {
            emptyView.setText("还没有内容\n\n在上面搜索歌名，或者粘贴 B 站视频链接\n下载后会自动转成标准 MP3 存到 "
                    + Store.FOLDER);
        }
    }

    private void setBusy(String s) {
        setStatus(s);
        topProgress.setVisibility(View.VISIBLE);
        topProgress.setIndeterminate(true);
    }

    private void clearBusy() {
        topProgress.setVisibility(View.GONE);
    }

    private static String msg(Throwable t) {
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    /** 把 webp/png/jpeg 统一转成 JPEG，保证 APIC 里的类型和内容一致。 */
    private static byte[] toJpeg(byte[] raw, int maxSide) {
        if (raw == null || raw.length < 64) {
            return null;
        }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            int w = o.outWidth, h = o.outHeight;
            int sample = 1;
            if (w > 0 && h > 0) {
                while (Math.max(w / sample, h / sample) > maxSide) {
                    sample *= 2;
                }
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bm = BitmapFactory.decodeByteArray(raw, 0, raw.length, o2);
            if (bm == null) {
                return null;
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.JPEG, 88, bos);
            bm.recycle();
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 依据文件头判断图片真实类型，避免 APIC 里的 MIME 写错。 */
    private static String sniffImageMime(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        return "image/jpeg";
    }

    private void openMusicFolder() {
        try {
            // 优先按目录打开，能落到自定义目录里
            File d = new File(Store.absoluteOf(Store.FOLDER));
            Uri u = Uri.parse("content://com.android.externalstorage.documents/root/primary");
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, "vnd.android.document/root");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(Uri.parse("content://media/external/audio/media"),
                        "vnd.android.cursor.dir/audio");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception e2) {
                toast("打开失败，请用文件管理器查看 " + Store.FOLDER);
            }
        }
    }

    // -------------------------------------------------------------- 设置

    /**
     * 设置面板：下载目录 + 在线播放缓存上限。
     * 都用系统自带 Dialog，不额外做布局文件。
     */
    private void showSettings() {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        TextView fl = new TextView(this);
        fl.setText("下载目录");
        fl.setTextColor(SUB);
        fl.setTextSize(12);
        box.addView(fl);

        final TextView folderVal = new TextView(this);
        folderVal.setText("/sdcard/" + Store.FOLDER);
        folderVal.setTextColor(TEXT);
        folderVal.setTextSize(14);
        folderVal.setPadding(0, dp(4), 0, dp(8));
        box.addView(folderVal);

        Button pick = new Button(this);
        pick.setText("修改目录");
        pick.setAllCaps(false);
        pick.setTextSize(13);
        pick.setTextColor(Color.WHITE);
        pick.setBackground(round(ACCENT, 10));
        box.addView(pick);

        TextView cl = new TextView(this);
        cl.setText("在线播放缓存上限（超出自动清理最久未听的）");
        cl.setTextColor(SUB);
        cl.setTextSize(12);
        cl.setPadding(0, dp(16), 0, dp(4));
        box.addView(cl);

        final TextView cacheVal = new TextView(this);
        cacheVal.setText("当前 " + Prefs.cacheMaxMb(this) + " MB · 已用 "
                + (AudioCache.totalBytes(this) / 1024 / 1024) + " MB");
        cacheVal.setTextColor(TEXT);
        cacheVal.setTextSize(14);
        cacheVal.setPadding(0, dp(2), 0, dp(8));
        box.addView(cacheVal);

        Button clear = new Button(this);
        clear.setText("清空缓存");
        clear.setAllCaps(false);
        clear.setTextSize(13);
        clear.setTextColor(TEXT);
        clear.setBackground(round(CARD2, 10));
        box.addView(clear);

        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("设置")
                .setView(box)
                .setNegativeButton("关闭", null)
                .create();

        pick.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg.dismiss();
                showFolderPicker();
            }
        });
        clear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                long n = AudioCache.clear(MainActivity.this);
                cacheVal.setText("当前 " + Prefs.cacheMaxMb(MainActivity.this) + " MB · 已用 0 MB");
                toast("已清空 " + (n / 1024 / 1024) + " MB 缓存");
            }
        });
        cl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showCacheLimit();
            }
        });
        cacheVal.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showCacheLimit();
            }
        });
        dlg.show();
    }

    /** 改缓存上限：给几个常用档，选完立即生效。 */
    private void showCacheLimit() {
        final int[] opts = {100, 200, 300, 500, 800, 1024, 2048};
        String[] labels = new String[opts.length];
        int cur = Prefs.cacheMaxMb(this);
        for (int i = 0; i < opts.length; i++) {
            labels[i] = opts[i] + " MB" + (opts[i] == cur ? "  ✓" : "");
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("缓存上限")
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        Prefs.setCacheMaxMb(MainActivity.this, opts[w]);
                        AudioCache.trim(MainActivity.this);
                        toast("缓存上限已设为 " + opts[w] + " MB");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 改下载目录：预设几个 + 手输。 */
    private void showFolderPicker() {
        final String[] presets = {
                "Music/拾音", "Music", "Download/拾音", "Download/Music",
                "Music/哔哔音乐", "Podcasts/拾音"
        };
        final String cur = Store.FOLDER;
        String[] labels = new String[presets.length + 1];
        for (int i = 0; i < presets.length; i++) {
            labels[i] = presets[i] + (presets[i].equals(cur) ? "  ✓" : "");
        }
        labels[presets.length] = "手动输入…";
        new android.app.AlertDialog.Builder(this)
                .setTitle("选择下载目录")
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (w == presets.length) {
                            askFolderManually();
                        } else {
                            applyFolder(presets[w]);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void askFolderManually() {
        final EditText et = new EditText(this);
        et.setText(Store.FOLDER);
        et.setTextColor(TEXT);
        et.setHint("如 Music/我的音乐");
        et.setHintTextColor(0xFF6B7280);
        et.setSingleLine(true);
        et.setPadding(dp(20), dp(10), dp(20), dp(10));
        new android.app.AlertDialog.Builder(this)
                .setTitle("输入目录（相对手机存储）")
                .setView(et)
                .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        applyFolder(et.getText().toString());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 切目录。不搬动已有文件 —— 搬几十首 MP3 既慢又容易失败，
     * 而且 downloaded.json 里存的是相对路径，改了目录就找不到旧歌。
     * 所以这里只对新下载生效，并明确告诉用户旧歌还在原处。
     */
    private void applyFolder(String raw) {
        String n = Prefs.normalize(raw);
        if (n.length() == 0) {
            toast("目录名不合法");
            return;
        }
        if (n.equals(Store.FOLDER)) {
            toast("已经是这个目录了");
            return;
        }
        String old = Store.FOLDER;
        Prefs.setFolder(this, n);
        Store.init(this);
        // 新目录要立刻建出来，否则第一次下载会碰 null
        try {
            File d = new File(Store.absoluteOf(Store.FOLDER));
            if (!d.exists()) {
                d.mkdirs();
            }
        } catch (Throwable ignored) {
        }
        toast("已改为 " + Store.FOLDER + "（旧歌仍在 " + old + "）");
        updateEmpty();
        if (showingLib) {
            showDownloaded();
        }
        setStatus("下载目录：" + Store.FOLDER);
    }

    private void openFile(final File f) {
        try {
            Uri u = Uri.parse("file://" + f.getAbsolutePath());
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, "audio/mpeg");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            toast("没有可用的播放器");
        }
    }

    // -------------------------------------------------------------- download

    private void startDownload(final VideoItem v) {
        final String key = v.bvid;
        if (key == null || key.length() == 0) {
            // 从文件夹扫描进来的歌没有 bvid，本来就在本地，不用也不能再下
            toast("这首已经在本机文件夹里了");
            return;
        }
        if (downloadState.containsKey(key) && "下载中".equals(downloadState.get(key))) {
            toast("这首正在下载中");
            return;
        }
        downloadState.put(key, "下载中");
        downloadPct.put(key, 0);
        downloadNote.put(key, "准备中…");
        adapter.notifyDataSetChanged();
        setStatus("准备下载：" + v.title);

        pool.execute(new Runnable() {
            public void run() {
                try {
                    final long tStart = android.os.SystemClock.elapsedRealtime();
                    final VideoItem full = BiliApi.detail(v.bvid);
                    if (full.title.length() == 0) {
                        full.title = v.title;
                    }
                    if (full.author.length() == 0) {
                        full.author = v.author;
                    }
                    if (full.pic.length() == 0) {
                        full.pic = v.pic;
                    }

                    // 先查文件夹：同名同曲已经在里面就直接拒绝，别重复下载浪费流量。
                    // 时长用来区分"同名但不同版本"，避免把 live 版当成 studio 版。
                    final File old = Store.existing(MainActivity.this, full.fileName(),
                            full.durationSec);
                    if (old != null) {
                        downloadState.put(key, "已有");
                        downloadPct.remove(key);
                        downloadNote.remove(key);
                        final String nm = old.getName();
                        android.util.Log.i("Download", "跳过下载：文件夹里已有 " + nm);
                        ui.post(new Runnable() {
                            public void run() {
                                adapter.notifyDataSetChanged();
                                setStatus("文件夹里已经有这首：" + nm);
                                toast("《" + nm + "》已经在文件夹里了，不重复下载");
                            }
                        });
                        return;
                    }

                    final BiliApi.AudioStream st = BiliApi.audio(full);

                    File work = new File(getCacheDir(), "dl");
                    if (!work.exists()) {
                        work.mkdirs();
                    }
                    final File src = new File(work, full.bvid + ".m4s");

                    // 封面在后台并行抓，绝不占用关键路径。QQ 音乐经常 500/超时，
                    // 之前串行等封面要 31 s，比下载还久；现在给它 6 s 上限，
                    // 超时就先用 B 站封面兜底，再不行就不要封面。
                    final Object covLock = new Object();
                    final byte[][] covBox = new byte[1][];
                    final boolean[] covDone = new boolean[1];
                    // 匹配到的 QQ 歌曲要留给 ID3 用：之前只用它取封面，
                    // 标签里写的还是 B 站标题和 UP 主名（实测 TPE1 = "VV…"），
                    // 这就是用户看到「歌名歌手不对」的直接原因。
                    final SongMatch.Song[] qqBox = new SongMatch.Song[1];
                    Thread covThread = new Thread(new Runnable() {
                        public void run() {
                            byte[] jpg = null;
                            try {
                                // 先用 B 站封面（本地已知 URL，一般 200 ms 内到手），
                                // 保证封面永远不缺席；之后再尝试 QQ 音乐官方封面升级。
                                byte[] best = null;
                                if (full.pic.length() > 0) {
                                    best = Downloader.fetchImage(
                                            full.pic + "@512w_512h_1c.webp", 1200000);
                                    if (best == null) {
                                        best = Downloader.fetchImage(full.pic, 1200000);
                                    }
                                }
                                byte[] first = toJpeg(best, 512);
                                if (first != null && first.length > 512) {
                                    synchronized (covLock) {
                                        covBox[0] = first;
                                        covLock.notifyAll();
                                    }
                                }
                                byte[] cov = null;
                                SongMatch.Song qq = SongMatch.resolve(full.title,
                                        full.author, full.durationSec);
                                if (qq != null) {
                                    synchronized (covLock) {
                                        qqBox[0] = qq;
                                    }
                                }
                                if (qq != null && qq.albumMid.length() > 0) {
                                    cov = SongMatch.coverBytes(qq.albumMid);
                                }
                                if (cov != null) {
                                    jpg = toJpeg(cov, 512);
                                    if (jpg != null && jpg.length <= 512) {
                                        jpg = null;
                                    }
                                }
                                if (jpg == null) {
                                    jpg = first;
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                synchronized (covLock) {
                                    if (covBox[0] == null || jpg != null) {
                                        covBox[0] = jpg;
                                    }
                                    covDone[0] = true;
                                    covLock.notifyAll();
                                }
                            }
                        }
                    }, "cover-fetch");
                    covThread.setDaemon(true);
                    covThread.start();

                    ui.post(new Runnable() {
                        public void run() {
                            topProgress.setVisibility(View.VISIBLE);
                            topProgress.setIndeterminate(false);
                            topProgress.setProgress(0);
                            setStatus("下载音频：" + full.title);
                        }
                    });

                    Downloader.fetch(st.url, st.backups, src, new Downloader.Progress() {
                        public void onProgress(long done, long total) {
                            final int pct = total > 0
                                    ? (int) Math.min(40, done * 40 / total) : 0;
                            ui.post(new Runnable() {
                                public void run() {
                                    topProgress.setProgress(pct * 10);
                                    downloadPct.put(key, pct);
                                    downloadNote.put(key, "下载音频 " + (pct * 100 / 40) + "%");
                                    setStatus("下载音频 " + (pct * 100 / 40) + "%  " + full.title);
                                    adapter.notifyDataSetChanged();
                                }
                            });
                        }
                    });
                    final long tFetched = android.os.SystemClock.elapsedRealtime();
                    android.util.Log.i("Download", "音频下载完成 " + src.length() + " B 用时 "
                            + (tFetched - tStart) + " ms");

                    final Mp3Encoder.Id3v2Tag tag = new Mp3Encoder.Id3v2Tag();

                    // 等封面：先用已到手的（B 站封面通常 <1 s），
                    // 若 QQ 官方封面在 3 s 内到货就升级，否则直接开转码。
                    // 这里必须等 covDone 而不是 covBox：B 站封面 200 ms 就填进去了，
                    // 那时 SongMatch 还没跑完，等 covBox 会读到空的 qqBox。
                    byte[] jpg = null;
                    {
                        long deadline = android.os.SystemClock.elapsedRealtime() + 3000;
                        synchronized (covLock) {
                            while (!covDone[0]) {
                                long left = deadline - android.os.SystemClock.elapsedRealtime();
                                if (left <= 0) {
                                    break;
                                }
                                try {
                                    covLock.wait(left);
                                } catch (InterruptedException ignored) {
                                }
                            }
                            jpg = covBox[0];
                        }
                    }
                    if (jpg != null) {
                        tag.cover = jpg;
                        tag.coverMime = "image/jpeg";
                    }

                    // 标签优先用 QQ 音乐匹配到的官方元数据（晴天 / 周杰伦 / 叶惠美），
                    // 匹配不到才退回 B 站标题。B 站标题常带【Hi-Res无损】、
                    // 数学粗体等装饰字符，直接写进 ID3 在播放器里会很难看。
                    SongMatch.Song mq;
                    synchronized (covLock) {
                        mq = qqBox[0];
                    }
                    if (mq != null && mq.name.length() > 0) {
                        tag.title = mq.name;
                        tag.artist = mq.singers.length() > 0 ? mq.singers : full.author;
                        tag.album = mq.albumName.length() > 0 ? mq.albumName : "拾音";
                    } else {
                        tag.title = VideoItem.clean(full.title);
                        tag.artist = full.author;
                        tag.album = "拾音";
                    }
                    android.util.Log.i("Download", "ID3: " + tag.title + " / "
                            + tag.artist + " / " + tag.album
                            + (mq != null ? "（QQ 匹配）" : "（B 站兜底）"));

                    ui.post(new Runnable() {
                        public void run() {
                            setStatus("转码中（标准 MP3）…");
                            topProgress.setProgress(420);
                            downloadPct.put(key, 45);
                            downloadNote.put(key, "转码中…");
                            adapter.notifyDataSetChanged();
                        }
                    });

                    File tmpMp3 = new File(work, full.fileName() + ".mp3");
                    final AudioConverter.Result r = AudioConverter.convert(src, tmpMp3, tag,
                            192, new AudioConverter.Progress() {
                                public void onProgress(int permille, String stage) {
                                    // 转码占总进度的 45% → 95%
                                    final int pct = 45 + Math.min(50, permille / 20);
                                    final String s = stage;
                                    ui.post(new Runnable() {
                                        public void run() {
                                            topProgress.setProgress(pct * 10);
                                            downloadPct.put(key, pct);
                                            downloadNote.put(key, s);
                                            setStatus(s + "  " + full.title);
                                            adapter.notifyDataSetChanged();
                                        }
                                    });
                                }
                            });

                    if (!r.ok) {
                        throw new Exception(r.error);
                    }
                    final long tConv = android.os.SystemClock.elapsedRealtime();
                    android.util.Log.i("Download", "转码完成 用时 " + (tConv - tFetched)
                            + " ms，总耗时 " + (tConv - tStart) + " ms");

                    // 加封面（可选，失败不影响）
                    // 已经下载过的走覆盖，避免生成 "(1).mp3" 副本
                    boolean replace = doneMap.containsKey(key);
                    final Store.Saved saved = Store.publish(MainActivity.this, r.file,
                            full.title, full.author, replace);
                    if (!saved.ok) {
                        throw new Exception("保存失败：" + saved.error);
                    }
                    // 清理临时文件
                    src.delete();
                    r.file.delete();

                    downloadState.put(key, "已完成");
                    downloadPct.remove(key);
                    downloadNote.remove(key);
                    Downloaded.mark(MainActivity.this, key, saved.path, saved.absPath);
                    doneMap = Downloaded.load(MainActivity.this);
                    // 记入歌单，歌单页与查重都以这里为准
                    Library.markDownloaded(MainActivity.this, full.bvid, full.title,
                            full.author, full.durationSec, full.pic, saved.path);
                    final long tEnd = android.os.SystemClock.elapsedRealtime();
                    android.util.Log.i("Download", "全部完成 总耗时 " + (tEnd - tStart) + " ms");
                    ui.post(new Runnable() {
                        public void run() {
                            topProgress.setProgress(1000);
                            topProgress.setVisibility(View.GONE);
                            adapter.notifyDataSetChanged();
                            String detail = r.mp3 == null ? "" : "  " + r.mp3.summary();
                            setStatus("完成：" + full.title + detail);
                            toast("已保存到 " + saved.path);
                        }
                    });
                } catch (final Exception e) {
                    downloadState.put(key, "失败");
                    downloadPct.remove(key);
                    downloadNote.remove(key);
                    android.util.Log.e("Download", "下载失败 bvid=" + key + " -> " + msg(e), e);
                    ui.post(new Runnable() {
                        public void run() {
                            topProgress.setVisibility(View.GONE);
                            adapter.notifyDataSetChanged();
                            setStatus("下载失败：" + msg(e));
                            toast("下载失败：" + msg(e));
                        }
                    });
                }
            }
        });
    }

    // --------------------------------------------------------------- adapter

    private class RowAdapter extends BaseAdapter {

        public int getCount() {
            return data.size();
        }

        public Object getItem(int p) {
            return data.get(p);
        }

        public long getItemId(int p) {
            return p;
        }

        public View getView(int pos, View cv, ViewGroup parent) {
            final VideoItem v = data.get(pos);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBackground(round(CARD, 14));
            row.setPadding(dp(10), dp(10), dp(10), dp(10));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = dp(8);
            row.setLayoutParams(rp);

            // 封面
            FrameLayout cover = new FrameLayout(MainActivity.this);
            cover.setBackground(round(CARD2, 10));
            ImageView iv = new ImageView(MainActivity.this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            TextView dur = new TextView(MainActivity.this);
            dur.setText(v.durationText());
            dur.setTextColor(Color.WHITE);
            dur.setTextSize(10);
            dur.setPadding(dp(4), dp(1), dp(4), dp(1));
            dur.setBackground(round(0xAA000000, 4));
            FrameLayout.LayoutParams dp2 = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dp2.gravity = Gravity.BOTTOM | Gravity.RIGHT;
            dp2.rightMargin = dp(3);
            dp2.bottomMargin = dp(3);
            cover.addView(dur, dp2);
            row.addView(cover, new LinearLayout.LayoutParams(dp(96), dp(60)));

            // 文字
            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(10), 0, dp(6), 0);
            TextView t = new TextView(MainActivity.this);
            t.setText(v.title);
            t.setTextColor(TEXT);
            t.setTextSize(13);
            t.setMaxLines(2);
            col.addView(t);
            TextView a = new TextView(MainActivity.this);
            // 搜索页/收藏页里 author 是 B 站 UP 主，标 "UP" 才说得通；
            // 歌单页/听过页的 author 已经被 ID3 刷成歌手（周杰伦），
            // 再写 "UP 周杰伦" 就不对了。
            boolean fromBili = !showingLib && !showingHist;
            a.setText(fromBili && v.author.length() > 0 ? "UP " + v.author : v.author);
            a.setTextColor(SUB);
            a.setTextSize(11);
            a.setPadding(0, dp(3), 0, 0);
            col.addView(a);
            String stt = downloadState.get(v.bvid);
            boolean done = "已完成".equals(stt) || doneMap.containsKey(v.bvid)
                    || (v.bvid.length() == 0 && localPathOf(v) != null);
            boolean busy = "下载中".equals(stt);
            if (busy) {
                // 行内进度：一条 6dp 的条 + 右侧百分比 + 下面一行阶段文字。
                // 这样同时下几首也能各自看清进度，不用挤在顶部状态条里。
                Integer p0 = downloadPct.get(v.bvid);
                int pct = p0 == null ? 0 : Math.max(0, Math.min(100, p0));
                LinearLayout bar = new LinearLayout(MainActivity.this);
                bar.setOrientation(LinearLayout.HORIZONTAL);
                bar.setGravity(Gravity.CENTER_VERTICAL);
                bar.setPadding(0, dp(4), 0, 0);
                ProgressBar pb = new ProgressBar(MainActivity.this, null,
                        android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                pb.setProgress(pct);
                GradientDrawable pTrack = round(0xFF2A2F3A, 3);
                GradientDrawable pGrad = new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0xFFFB7299, 0xFFFF9EB8});
                pGrad.setCornerRadius(dp(3));
                pb.setProgressDrawable(new android.graphics.drawable.ClipDrawable(
                        pGrad, Gravity.LEFT,
                        android.graphics.drawable.ClipDrawable.HORIZONTAL));
                pb.setBackground(pTrack);
                bar.addView(pb, new LinearLayout.LayoutParams(0, dp(6), 1f));
                TextView num = new TextView(MainActivity.this);
                num.setText(pct + "%");
                num.setTextColor(ACCENT);
                num.setTextSize(10);
                num.setPadding(dp(6), 0, 0, 0);
                bar.addView(num);
                col.addView(bar);
                String note = downloadNote.get(v.bvid);
                if (note != null && note.length() > 0) {
                    TextView nt = new TextView(MainActivity.this);
                    nt.setText(note);
                    nt.setTextColor(SUB);
                    nt.setTextSize(10);
                    nt.setPadding(0, dp(2), 0, 0);
                    col.addView(nt);
                }
            } else if (stt != null || done) {
                TextView st = new TextView(MainActivity.this);
                st.setText("已有".equals(stt) ? "✓ 文件夹里已有，未重复下载"
                        : (done ? "✓ 已下载" : "✕ 失败，可重试"));
                st.setTextColor(done || "已有".equals(stt) ? OKC
                        : ("失败".equals(stt) ? 0xFFFF6B6B : ACCENT));
                st.setTextSize(11);
                st.setPadding(0, dp(3), 0, 0);
                col.addView(st);
            }
            row.addView(col, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            // 按钮列
            LinearLayout btns = new LinearLayout(MainActivity.this);
            btns.setOrientation(LinearLayout.VERTICAL);
            btns.setGravity(Gravity.CENTER_VERTICAL);

            final boolean faved = Favorites.contains(MainActivity.this, v.bvid);
            TextView star = new TextView(MainActivity.this);
            star.setText(faved ? "★" : "☆");
            star.setTextSize(19);
            star.setTextColor(faved ? 0xFFFFC83D : SUB);
            star.setGravity(Gravity.CENTER);
            star.setPadding(0, 0, 0, dp(4));
            star.setOnClickListener(new View.OnClickListener() {
                public void onClick(View x) {
                    boolean added = Favorites.toggle(MainActivity.this, v);
                    toast(added ? "已加入收藏" : "已取消收藏");
                    if (showingFav) {
                        showFavorites();
                    } else if (showingLib) {
                        showDownloaded();
                    } else if (showingHist) {
                        showHistory();
                    } else if (showingPl) {
                        if (playlistName.length() > 0) {
                            showPlaylistDetail(playlistName);
                        } else {
                            showPlaylists();
                        }
                    } else {
                        notifyDataSetChanged();
                    }
                }
            });
            btns.addView(star);

            // 播放按钮
            TextView play = new TextView(MainActivity.this);
            play.setText("▶");
            play.setTextSize(13);
            play.setTextColor(Color.WHITE);
            play.setGravity(Gravity.CENTER);
            play.setPadding(dp(10), dp(4), dp(10), dp(4));
            play.setBackground(round(CARD2, 8));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.bottomMargin = dp(6);
            play.setOnClickListener(new View.OnClickListener() {
                public void onClick(View x) {
                    playItem(v);
                }
            });
            btns.addView(play, plp);

            TextView dl = new TextView(MainActivity.this);
            String cur = downloadState.get(v.bvid);
            boolean doneNow = "已完成".equals(cur) || doneMap.containsKey(v.bvid)
                    || (v.bvid.length() == 0 && localPathOf(v) != null);
            dl.setText(doneNow ? "重下" : "下载");
            dl.setTextSize(11);
            dl.setTextColor(Color.WHITE);
            dl.setGravity(Gravity.CENTER);
            dl.setPadding(dp(8), dp(5), dp(8), dp(5));
            dl.setBackground(round(ACCENT, 8));
            dl.setOnClickListener(new View.OnClickListener() {
                public void onClick(View x) {
                    startDownload(v);
                }
            });
            btns.addView(dl);

            row.addView(btns, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View x) {
                    playItem(v);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View x) {
                    showDetail(v);
                    return true;
                }
            });

            // 异步加载封面（优先 QQ 官方封面）
            loadCover(v, iv);
            return row;
        }
    }

    private void notifyDataSetChanged() {
        adapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------ 歌单页

    /** 歌单列表。每行：名字 + 首数，点进去看详情，长按改名/删除。 */
    private class PlAdapter extends BaseAdapter {

        public int getCount() {
            return plData.size();
        }

        public Object getItem(int p) {
            return plData.get(p);
        }

        public long getItemId(int p) {
            return p;
        }

        public View getView(int pos, View cv, ViewGroup parent) {
            final Playlists.Pl pl = plData.get(pos);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(round(CARD, 14));
            row.setPadding(dp(14), dp(14), dp(14), dp(14));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = dp(8);
            row.setLayoutParams(rp);

            // 左侧方块当"歌单封面"，用第一首的封面，没有就放个音符
            FrameLayout cover = new FrameLayout(MainActivity.this);
            cover.setBackground(round(CARD2, 10));
            TextView note = new TextView(MainActivity.this);
            note.setText(pl.items.isEmpty() ? "♫" : "♫");
            note.setTextSize(20);
            note.setTextColor(ACCENT);
            note.setGravity(Gravity.CENTER);
            cover.addView(note, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            row.addView(cover, new LinearLayout.LayoutParams(dp(48), dp(48)));

            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, dp(6), 0);
            TextView name = new TextView(MainActivity.this);
            name.setText(pl.name);
            name.setTextColor(TEXT);
            name.setTextSize(14);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            col.addView(name);
            TextView sub = new TextView(MainActivity.this);
            sub.setText(pl.items.size() + " 首");
            sub.setTextColor(SUB);
            sub.setTextSize(11);
            sub.setPadding(0, dp(3), 0, 0);
            col.addView(sub);
            row.addView(col, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView go = new TextView(MainActivity.this);
            go.setText("›");
            go.setTextSize(18);
            go.setTextColor(SUB);
            go.setPadding(dp(8), 0, dp(2), 0);
            row.addView(go);

            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View x) {
                    showPlaylistDetail(pl.name);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View x) {
                    showPlaylistMenu(pl.name);
                    return true;
                }
            });
            return row;
        }
    }

    /** 歌单的长按菜单：播放全部 / 改名 / 删除。 */
    private void showPlaylistMenu(final String name) {
        new AlertDialog.Builder(this)
                .setTitle("《" + name + "》")
                .setItems(new String[]{"播放全部", "改名", "删除歌单"},
                        new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int w) {
                                if (w == 0) {
                                    playPlaylist(name);
                                } else if (w == 1) {
                                    renamePlaylist(name);
                                } else {
                                    confirmDeletePlaylist(name);
                                }
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void playPlaylist(final String name) {
        Playlists.Pl pl = Playlists.find(this, name);
        if (pl == null || pl.items.isEmpty()) {
            toast("这个歌单还没有歌");
            return;
        }
        showPlaylistDetail(name);
        if (data.isEmpty()) {
            return;
        }
        // 从第一首开始，队列就是整个歌单
        PlayQueue.set(this, data, 0);
        final VideoItem v = data.get(0);
        final String local = localPathOf(v);
        boolean hasLocal = local != null && local.length() > 0 && new File(local).exists();
        NowPlayingActivity.open(this, v, hasLocal ? local : null, v.durationSec);
        if (hasLocal) {
            PlayerService.play(this, v.bvid, v.title, v.author, false, local);
        } else {
            PlayerService.play(this, v.bvid, v.title, v.author, true, "");
        }
    }

    private void renamePlaylist(final String name) {
        final EditText et = new EditText(this);
        et.setText(name);
        et.setSelection(et.getText().length());
        et.setSingleLine(true);
        et.setHint("歌单名");
        new AlertDialog.Builder(this)
                .setTitle("重命名歌单")
                .setView(et)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        String nn = Playlists.cleanName(et.getText().toString());
                        if (nn.equals(name)) {
                            return;
                        }
                        if (!Playlists.rename(MainActivity.this, name, nn)) {
                            toast("已经有同名歌单，改个别名");
                            return;
                        }
                        toast("已改名为《" + nn + "》");
                        showPlaylists();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeletePlaylist(final String name) {
        new AlertDialog.Builder(this)
                .setTitle("删除歌单")
                .setMessage("《" + name + "》会从列表里移除，已下载的 MP3 文件不会被删。")
                .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        Playlists.delete(MainActivity.this, name);
                        toast("已删除");
                        showPlaylists();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptNewPlaylist() {
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("歌单名，例如 中文金曲");
        new AlertDialog.Builder(this)
                .setTitle("新建歌单")
                .setView(et)
                .setPositiveButton("创建", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        Playlists.Pl pl = Playlists.create(MainActivity.this,
                                et.getText().toString());
                        toast("已创建《" + pl.name + "》");
                        showPlaylists();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 把一首歌加进歌单：列出所有歌单 + 最后的"新建歌单"。 */
    private void addToPlaylist(final VideoItem v) {
        final List<Playlists.Pl> all = Playlists.load(this);
        final String[] names = new String[all.size() + 1];
        for (int i = 0; i < all.size(); i++) {
            names[i] = all.get(i).name
                    + (Playlists.contains(this, all.get(i).name, v.bvid) ? "（已收录）" : "");
        }
        names[all.size()] = "＋ 新建歌单…";
        new AlertDialog.Builder(this)
                .setTitle("加入歌单")
                .setItems(names, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (w == all.size()) {
                            promptNewPlaylistFor(v);
                            return;
                        }
                        String nm = all.get(w).name;
                        boolean added = Playlists.add(MainActivity.this, nm, v);
                        toast(added ? "已加入《" + nm + "》" : "《" + nm + "》里已经有这首了");
                        if (showingPl && playlistName.length() > 0) {
                            showPlaylistDetail(playlistName);
                        } else if (showingPl) {
                            showPlaylists();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptNewPlaylistFor(final VideoItem v) {
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("歌单名");
        new AlertDialog.Builder(this)
                .setTitle("新建歌单并加入")
                .setView(et)
                .setPositiveButton("创建", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        Playlists.Pl pl = Playlists.create(MainActivity.this,
                                et.getText().toString());
                        Playlists.add(MainActivity.this, pl.name, v);
                        toast("已加入《" + pl.name + "》");
                        if (showingPl) {
                            showPlaylists();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 列表封面：先用在线曲库官方封面，匹配不上才用 B 站自己的。 */
    private void loadCover(final VideoItem v, final ImageView iv) {
        final String key = v.bvid;
        Bitmap cached = coverCache.get(key);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setTag(key);
        pool.execute(new Runnable() {
            public void run() {
                Bitmap bm = null;
                // 1) 在线曲库官方封面（歌名清洗过才准）
                try {
                    SongMatch.Song s = SongMatch.resolve(v.title, v.author, v.durationSec);
                    if (s != null && s.albumMid.length() > 0) {
                        byte[] b = SongMatch.coverBytes(s.albumMid);
                        if (b != null) {
                            bm = BitmapFactory.decodeByteArray(b, 0, b.length);
                        }
                    }
                } catch (Throwable ignored) {
                }
                // 2) 退回 B 站封面
                if (bm == null && v.pic != null && v.pic.length() > 0) {
                    byte[] b = Downloader.fetchImage(v.pic + "@192w_120h_1c.webp", 400000);
                    if (b != null) {
                        bm = BitmapFactory.decodeByteArray(b, 0, b.length);
                    }
                }
                if (bm == null) {
                    return;
                }
                final Bitmap out = bm;
                coverCache.put(key, out);
                ui.post(new Runnable() {
                    public void run() {
                        if (key.equals(iv.getTag())) {
                            iv.setImageBitmap(out);
                        }
                    }
                });
            }
        });
    }

    /** 点一行 → 进播放页。已下载过就放本地 MP3，否则在线播 B 站的音频流。 */
    private void playItem(final VideoItem v) {
        // 当前正在看的这一整个列表就是播放队列，播完自动接下一首。
        // 队列里只有这一首时，连续播放在界面上就等于"放完停住"。
        int at = -1;
        for (int i = 0; i < data.size(); i++) {
            if (data.get(i) == v) {
                at = i;
                break;
            }
        }
        PlayQueue.set(this, data, at < 0 ? 0 : at);
        android.util.Log.i("Queue", "set " + PlayQueue.size() + " items @ " + at);

        final String local = localPathOf(v);
        boolean hasLocal = local != null && local.length() > 0 && new File(local).exists();
        if (hasLocal) {
            NowPlayingActivity.open(this, v, local, v.durationSec);
            PlayerService.play(this, v.bvid, v.title, v.author, false, local);
        } else {
            NowPlayingActivity.open(this, v, null, v.durationSec);
            PlayerService.play(this, v.bvid, v.title, v.author, true, "");
        }
        // 记进"听过的音乐"：本地播放立刻记，在线播放由 Service 在取流成功后记
        // （Service 那边能拿到完整标题和真实时长，比列表行准确）
        if (hasLocal) {
            try {
                Library.markPlayed(this, v.bvid, v.title, v.author, v.durationSec, v.pic,
                        toRelPath(local));
            } catch (Throwable ignored) {
            }
        }
        // 在线播放需要 cid，后台顺手补全，避免二次请求
        if (!hasLocal && v.cid == 0) {
            pool.execute(new Runnable() {
                public void run() {
                    try {
                        VideoItem full = BiliApi.detail(v.bvid);
                        if (full != null) {
                            v.cid = full.cid;
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
        }
    }

    private void showDetail(final VideoItem v) {
        StringBuilder sb = new StringBuilder();
        sb.append("标题：").append(v.title).append("\n\n");
        sb.append("UP 主：").append(v.author).append("\n");
        sb.append("时长：").append(v.durationText()).append("\n");
        sb.append("BV 号：").append(v.bvid).append("\n");
        String st = downloadState.get(v.bvid);
        sb.append("状态：").append(st == null ? "未下载" : st).append("\n\n");
        sb.append("输出：").append(Store.FOLDER).append("/*.mp3（标准 MP3，192kbps）");

        final boolean inPl = showingPl && playlistName.length() > 0;
        new AlertDialog.Builder(this)
                .setTitle("曲目信息")
                .setMessage(sb.toString())
                .setPositiveButton("下载 MP3", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        startDownload(v);
                    }
                })
                .setNeutralButton("加入歌单", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        addToPlaylist(v);
                    }
                })
                .setNegativeButton(inPl ? "移出歌单" : "关闭",
                        inPl ? new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int w) {
                                Playlists.remove(MainActivity.this, playlistName, v.bvid);
                                toast("已移出《" + playlistName + "》");
                                showPlaylistDetail(playlistName);
                            }
                        } : null)
                .show();
    }
}
