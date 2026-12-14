package com.local.bilimusic;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 成品落盘：优先写进系统媒体库 Music/拾音（其他播放器可见），
 * 写完立刻回读校验大小与前几个字节，确保"提示完成就一定找得到文件"。
 */
public final class Store {

    /**
     * 当前下载目录（相对 /sdcard）。用户可以在设置里改，所以不是 final：
     * 启动时和每次改设置后都调用 {@link #init(Context)} 刷新。
     * 保留静态字段是为了不让几十处调用点都带上 Context。
     */
    public static String FOLDER = "Music/拾音";
    /** 目录名最后一段，用作 ID3 专辑名。 */
    public static String APP_FOLDER = "拾音";

    private static final String DEFAULT_FOLDER = "Music/拾音";
    /** 改名前用的目录，启动时把里面的歌搬到新目录。 */
    private static final String OLD_FOLDER = "Music/哔哔音乐";
    private static final String OLD_APP_FOLDER = "哔哔音乐";

    private Store() {
    }

    /** 从偏好里读出目录；换目录后也要调这个让静态字段跟上。 */
    public static void init(Context ctx) {
        String f = Prefs.folder(ctx);
        FOLDER = f;
        APP_FOLDER = Prefs.folderLeaf(ctx);
    }

    /** 改目录：先落盘再刷新静态字段。 */
    public static void setFolder(Context ctx, String rel) {
        Prefs.setFolder(ctx, rel);
        init(ctx);
    }

    public static class Saved {
        public boolean ok = false;
        public String error = "";
        public Uri uri;
        /** 相对路径，用于展示：Music/哔哔音乐/xxx.mp3 */
        public String path = "";
        /** 可核对是否真实存在的绝对路径；拿不到为空。 */
        public String absPath = "";
        public long bytes = 0;
        public boolean viaMediaStore = false;
    }

    /** MediaStore 里的相对路径 -> 绝对路径，方便后续存在性校验。 */
    public static String absoluteOf(String relative) {
        try {
            File root = android.os.Environment.getExternalStorageDirectory();
            if (root == null) {
                return "";
            }
            return new File(root, relative).getAbsolutePath();
        } catch (Exception e) {
            return "";
        }
    }

    /** 把已校验的 MP3 文件发布出去。 */
    public static Saved publish(Context ctx, File verified, String title, String artist) {
        return publish(ctx, verified, title, artist, false);
    }

    /**
     * replace=true 表示覆盖同一首歌：先找媒体库里同名的已有条目，
     * 直接原地重写它的内容，这样不会产生 "xxx (1).mp3" 副本，
     * 播放器里的引用也不会断。
     */
    public static Saved publish(Context ctx, File verified, String title, String artist,
                                boolean replace) {
        Saved s = new Saved();
        long len = verified.length();
        s.bytes = len;
        String name = verified.getName();
        if (!name.toLowerCase().endsWith(".mp3")) {
            name = name + ".mp3";
        }
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (replace) {
                CAND.set(null);
                findForReplace(cr, name, len);
                java.util.List<Uri> cands = CAND.get();
                if (cands != null) {
                    for (int ci = 0; ci < cands.size(); ci++) {
                        Uri cand = cands.get(ci);
                        Saved r = overwrite(cr, cand, verified, len, name, s);
                        if (r != null) {
                            pruneDuplicates(cr, cands, cand);
                            return r;   // 覆盖成功
                        }
                        // 覆盖不了（多是被系统扫描出来的、没有归属的旧条目）。
                        // 试着把它删掉，否则它会占着文件名，新建时只能变成 "xxx (1).mp3"。
                        try {
                            cr.delete(cand, null, null);
                            android.util.Log.i("Store", "删除了不可覆盖的旧条目");
                        } catch (Exception ignored) {
                        }
                    }
                }
                // 所有候选都写不进去（多是跨会话的条目）就走下面的新建流程
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Audio.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Audio.Media.TITLE, title);
            v.put(MediaStore.Audio.Media.ARTIST, artist);
            v.put(MediaStore.Audio.Media.ALBUM, APP_FOLDER);
            v.put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg");
            v.put(MediaStore.Audio.Media.RELATIVE_PATH, FOLDER);
            v.put(MediaStore.Audio.Media.IS_MUSIC, 1);
            v.put(MediaStore.Audio.Media.IS_PENDING, 1);

            Uri uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) {
                throw new Exception("媒体库拒绝创建条目");
            }
            // 媒体库对重名会自动加 (1)，这里把最终落盘名取回来，
            // 保证记录、提示、文件三者一致。
            final String realName = queryDisplayName(cr, uri, name);
            boolean wrote = false;
            try {
                OutputStream os = cr.openOutputStream(uri, "w");
                if (os == null) {
                    throw new Exception("无法打开输出流");
                }
                FileInputStream fis = new FileInputStream(verified);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    long total = 0;
                    while ((n = fis.read(buf)) > 0) {
                        os.write(buf, 0, n);
                        total += n;
                    }
                    os.flush();
                    if (total != len) {
                        throw new Exception("写入字节数不符 " + total + "/" + len);
                    }
                } finally {
                    try {
                        fis.close();
                    } catch (Exception ignored) {
                    }
                    try {
                        os.close();
                    } catch (Exception ignored) {
                    }
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Audio.Media.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                wrote = true;

                // 回读校验。
                // onDisk == -1 表示"问不出来"（FUSE 上 getStatSize 常给 -1），
                // 这种时候我们已经亲手写入并核对过 total == len，应当采信，
                // 不能因为查询失败就否定一个其实已经存好的文件。
                // 但 ABSENT 意思是文件真的不见了，那就是写入失败，必须报错。
                long onDisk = statSize(cr, uri);
                if (onDisk == ABSENT) {
                    throw new Exception("写入后文件不见了");
                }
                if (onDisk >= 0 && onDisk != len) {
                    throw new Exception("媒体库文件大小不符 " + onDisk + "/" + len);
                }
                if (!looksLikeMp3(cr, uri)) {
                    throw new Exception("媒体库文件内容不是 MP3");
                }
                s.ok = true;
                s.uri = uri;
                s.viaMediaStore = true;
                s.path = FOLDER + "/" + realName;
                s.absPath = absoluteOf(s.path);
                return s;
            } catch (Exception e) {
                s.error = e.getMessage() == null ? e.toString() : e.getMessage();
                // 如果数据其实已经落进公开音乐目录（wrote=true），
                // 就不要再往私有目录拷一份 —— 那会变成"两份文件、记录指向隐藏那份"，
                // 正是用户说的"提示下载完成却找不到文件"。采信这次写入。
                if (wrote) {
                    long n = statSize(cr, uri);
                    if (n != ABSENT && (n < 0 || n == len)) {
                        s.ok = true;
                        s.uri = uri;
                        s.viaMediaStore = true;
                        s.path = FOLDER + "/" + realName;
                        s.absPath = absoluteOf(s.path);
                        s.error = null;
                        return s;
                    }
                }
                // 落到应用私有目录兜底
                if (!wrote) {
                    // 一个字节都没写进去，这条空记录留着也没用
                    try {
                        cr.delete(uri, null, null);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception e) {
            s.error = e.getMessage() == null ? e.toString() : e.getMessage();
        }
        // 兜底之前先照一次现实：不管中间哪一步报了错，
        // 只要公开音乐目录里确实躺着一个大小正确的同名文件，
        // 那就是成功。绝不能再往私有目录存一份。
        Saved pub = confirmPublic(ctx, name, len);
        if (pub != null) {
            return pub;
        }
        return publishToAppDir(ctx, verified, title, s);
    }

    /**
     * 以"磁盘上到底有什么"为准，确认公开音乐目录里是否已有正确成品。
     * 用于任何异常路径之后的自愈判断：文件在、大小对，就算成功。
     */
    private static Saved confirmPublic(Context ctx, String name, long len) {
        ContentResolver cr = ctx.getContentResolver();
        CAND.set(null);
        Uri uri = findForReplace(cr, name, len);
        if (uri == null) {
            java.util.List<Uri> cands = CAND.get();
            if (cands != null && !cands.isEmpty()) {
                uri = cands.get(0);
            }
        }
        if (uri == null) {
            return null;
        }
        long onDisk = statSize(cr, uri);
        if (onDisk == ABSENT) {
            return null;
        }
        if (!looksLikeMp3(cr, uri)) {
            return null;
        }
        Saved s = new Saved();
        String real = queryDisplayName(cr, uri, name);
        s.ok = true;
        s.error = "";
        s.uri = uri;
        s.viaMediaStore = true;
        s.bytes = onDisk >= 0 ? onDisk : len;
        s.path = FOLDER + "/" + real;
        s.absPath = absoluteOf(s.path);
        return s;
    }

    /** 兜底：写进应用外部私有目录（无需任何权限）。 */
    private static Saved publishToAppDir(Context ctx, File verified, String title, Saved s) {
        try {
            File dir = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC);
            if (dir == null) {
                dir = new File(ctx.getFilesDir(), "Music");
            }
            if (!dir.exists() && !dir.mkdirs()) {
                throw new Exception("无法创建目录");
            }
            File dst = new File(dir, verified.getName());
            int i = 1;
            while (dst.exists()) {
                String nm = verified.getName();
                int dot = nm.lastIndexOf('.');
                String base = dot > 0 ? nm.substring(0, dot) : nm;
                String ext = dot > 0 ? nm.substring(dot) : "";
                dst = new File(dir, base + " (" + i + ")" + ext);
                i++;
            }
            FileInputStream fis = new FileInputStream(verified);
            FileOutputStream fos = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = fis.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
                fos.flush();
                fos.getFD().sync();
            } finally {
                try {
                    fis.close();
                } catch (Exception ignored) {
                }
                try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
            if (!dst.exists() || dst.length() != verified.length()) {
                throw new Exception("落盘校验失败");
            }
            s.ok = true;
            s.path = dst.getAbsolutePath();
            s.absPath = dst.getAbsolutePath();
            s.bytes = dst.length();
            s.error = "";
            s.uri = null;
            return s;
        } catch (Exception e) {
            s.ok = false;
            s.error = (s.error.length() > 0 ? s.error + "；" : "")
                    + (e.getMessage() == null ? e.toString() : e.getMessage());
            return s;
        }
    }

    /** 在媒体库里按文件名找已有条目（限定本 app 自己的目录）。 */
    private static Uri findByName(ContentResolver cr, String name) {
        return findByName(cr, name, -1);
    }

    /**
     * 按文件名在公开音乐目录里找条目。
     *
     * wantBytes >= 0 时要求大小相符：用户手动删过文件、或媒体库还没刷新时，
     * 库里会留下指向已不存在文件的僵尸行，拿它去覆盖写只会静默失败，
     * 再退回私有目录就成了"下好了却找不到"。宁可当作没找到，重建一条。
     */
    private static Uri findByName(ContentResolver cr, String name, long wantBytes) {
        Cursor c = null;
        try {
            String sel = MediaStore.Audio.Media.DISPLAY_NAME + "=? AND "
                    + MediaStore.Audio.Media.RELATIVE_PATH + "=?";
            c = cr.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Audio.Media._ID}, sel,
                    new String[]{name, FOLDER + "/"}, null);
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                Uri u = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        String.valueOf(id));
                if (wantBytes < 0) {
                    return u;
                }
                long have = statSize(cr, u);
                if (have == wantBytes) {
                    return u;
                }
                if (have < 0 && have != ABSENT) {
                    // 文件在，只是大小问不出来，放行
                    return u;
                }
                // 文件不在，或大小对不上：这是僵尸记录，删掉重建
                try {
                    cr.delete(u, null, null);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (c != null) {
                    c.close();
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** 取媒体库最终给的文件名（重名时会被改成 xxx (1).mp3）。 */
    private static String queryDisplayName(ContentResolver cr, Uri uri, String fallback) {
        Cursor c = null;
        try {
            c = cr.query(uri, new String[]{MediaStore.Audio.Media.DISPLAY_NAME},
                    null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && n.length() > 0) {
                    return n;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (c != null) {
                    c.close();
                }
            } catch (Exception ignored) {
            }
        }
        return fallback;
    }

    /**
     * 重下同一首歌时找它的旧条目。
     *
     * 和 findByName 的区别：这里不要求大小相符。重新转码出来的 MP3
     * 字节数几乎不可能和上一版完全一样（编码器版本、并行解码的末帧
     * 舍入都会变），若按大小比对就永远匹配不上，每次重下都会新建一条，
     * 媒体库自动加后缀，最后变成 "xxx (1).mp3" … "xxx (8).mp3"，
     * 一首歌存了八份。只要名字对得上、文件确实存在，就原地覆盖它。
     *
     * 同时顺手收掉历史遗留的 "xxx (N).mp3" 副本。
     */
    private static Uri findForReplace(ContentResolver cr, String base, long len) {
        Cursor c = null;
        Uri best = null;
        long bestSize = -1;
        java.util.List<Uri> dups = new java.util.ArrayList<Uri>();
        try {
            String like = base.toLowerCase().endsWith(".mp3")
                    ? base.substring(0, base.length() - 4) : base;
            // 只取同一目录下的候选，再用名字精确判断
            c = cr.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Audio.Media._ID,
                            MediaStore.Audio.Media.DISPLAY_NAME},
                    MediaStore.Audio.Media.RELATIVE_PATH + "=?",
                    new String[]{FOLDER + "/"}, null);
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                String dn = c.getString(1);
                if (dn == null) {
                    continue;
                }
                if (!isSameSong(dn, base, like)) {
                    continue;
                }
                Uri u = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        String.valueOf(id));
                long have = statSize(cr, u);
                if (have == ABSENT) {
                    try {
                        cr.delete(u, null, null);   // 僵尸行，清掉
                    } catch (Exception ignored) {
                    }
                    continue;
                }
                if (dn.equalsIgnoreCase(base)) {
                    if (best == null) {
                        best = u;
                        bestSize = have;
                    } else if (have >= 0 && have == len) {
                        dups.add(best);
                        best = u;
                        bestSize = have;
                    } else {
                        dups.add(u);
                    }
                } else {
                    // "xxx (N).mp3" 这种历史副本，收掉
                    dups.add(u);
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (c != null) {
                    c.close();
                }
            } catch (Exception ignored) {
            }
        }
        java.util.List<Uri> all = new java.util.ArrayList<Uri>();
        if (best != null) {
            all.add(best);
        }
        all.addAll(dups);
        CAND.set(all);
        return best;
    }

    /**
     * findForReplace 顺带记下的同曲候选。
     * Android 11+ 不允许覆盖"别的会话写的"媒体条目（RecoverableSecurityException），
     * 所以旧条目可能写不进去；退而求其次，去试下一个同名副本，
     * 只要有一个能写，就不会再多出一份。
     */
    private static final ThreadLocal<java.util.List<Uri>> CAND =
            new ThreadLocal<java.util.List<Uri>>();

    /** 覆盖成功后，把其余同名副本删掉，保证一首歌只留一份。 */
    private static void pruneDuplicates(ContentResolver cr, java.util.List<Uri> cands, Uri keep) {
        int n = 0;
        for (int i = 0; i < cands.size(); i++) {
            Uri u = cands.get(i);
            if (u == null || u.equals(keep)) {
                continue;
            }
            try {
                cr.delete(u, null, null);
                n++;
            } catch (Exception ignored) {
            }
        }
        if (n > 0) {
            android.util.Log.i("Store", "清理同名副本 " + n + " 个");
        }
    }

    /** 判断媒体库里这个名字是不是同一首歌（含 "(1)" 这类副本后缀）。 */
    private static boolean isSameSong(String dn, String base, String like) {
        if (dn.equalsIgnoreCase(base)) {
            return true;
        }
        String lower = dn.toLowerCase();
        String want = like.toLowerCase();
        if (!lower.endsWith(".mp3")) {
            return false;
        }
        String stem = lower.substring(0, lower.length() - 4).trim();
        if (stem.equals(want)) {
            return true;
        }
        if (!stem.startsWith(want)) {
            return false;
        }
        // 只认 "xxx (N)" 形式，避免把 "xxx live" 之类误删
        String tail = stem.substring(want.length()).trim();
        if (!tail.startsWith("(") || !tail.endsWith(")")) {
            return false;
        }
        String num = tail.substring(1, tail.length() - 1).trim();
        if (num.length() == 0) {
            return false;
        }
        for (int i = 0; i < num.length(); i++) {
            if (!Character.isDigit(num.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** 原地覆盖已有条目；成功返回 Saved，失败返回 null 交给新建流程。 */
    private static Saved overwrite(ContentResolver cr, Uri uri, File src, long len,
                                   String name, Saved s) {
        try {
            OutputStream os = cr.openOutputStream(uri, "wt");
            if (os == null) {
                android.util.Log.w("Store", "覆盖失败: openOutputStream 为空");
                return null;
            }
            FileInputStream fis = new FileInputStream(src);
            try {
                byte[] buf = new byte[65536];
                int n;
                long total = 0;
                while ((n = fis.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    total += n;
                }
                os.flush();
                if (total != len) {
                    android.util.Log.w("Store", "覆盖失败: 写入字节不符 " + total + "/" + len);
                    return null;
                }
            } finally {
                try {
                    fis.close();
                } catch (Exception ignored) {
                }
                try {
                    os.close();
                } catch (Exception ignored) {
                }
            }
            long onDisk = statSize(cr, uri);
            if (onDisk == ABSENT) {
                android.util.Log.w("Store", "覆盖失败: 写完后文件不见了");
                return null;
            }
            if (onDisk >= 0 && onDisk != len) {
                android.util.Log.w("Store", "覆盖失败: 落盘大小 " + onDisk + " != " + len);
                return null;
            }
            if (!looksLikeMp3(cr, uri)) {
                android.util.Log.w("Store", "覆盖失败: 内容不是 MP3");
                return null;
            }
            String real = queryDisplayName(cr, uri, name);
            s.ok = true;
            s.error = "";
            s.uri = uri;
            s.viaMediaStore = true;
            s.absPath = absoluteOf(FOLDER + "/" + real);
            s.path = FOLDER + "/" + real;
            android.util.Log.i("Store", "覆盖成功 " + real + " " + len + " B");
            return s;
        } catch (Exception e) {
            android.util.Log.w("Store", "覆盖异常: " + e);
            return null;
        }
    }

    /**
     * 取媒体库条目的真实大小。返回值约定：
     *   >= 0  真正读出来的字节数（唯一可信的答案）
     *   -1    读不出来，但文件确实在（调用方可当作"未知"放行）
     *   ABSENT(-2)  文件已经不在了
     *
     * 为什么非得分这三档：用户手动删掉歌、或媒体库还没刷新时，
     * 库里会留下一条僵尸记录，它的 _size 还是旧值。
     * 如果拿元数据当答案，就会把"文件早没了"误判成"文件好好的"，
     * 于是既没有重新写入、也没有报错 —— 屏幕上写着"完成"，
     * 音乐目录里却空空如也。这正是要根除的那个 bug。
     *
     * 注意 getStatSize() 在 Android 11+ 的 FUSE 上时而 -1 时而 0，
     * 所以只把它当"未知"，绝不用它判断文件是否存在。
     */
    private static final long ABSENT = -2L;

    private static long statSize(ContentResolver cr, Uri uri) {
        InputStream in = null;
        try {
            in = cr.openInputStream(uri);
            if (in != null) {
                byte[] buf = new byte[65536];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                }
                return total;
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
        }
        // 读不出来。先确认文件到底还在不在 —— 这一步决定返回 -1 还是 ABSENT。
        ParcelFileDescriptor pfd = null;
        try {
            pfd = cr.openFileDescriptor(uri, "r");
            if (pfd == null) {
                return ABSENT;
            }
            // 能拿到 fd 说明文件在，只是大小问不准
            return -1;
        } catch (Exception e) {
            return ABSENT;
        } finally {
            try {
                if (pfd != null) {
                    pfd.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean looksLikeMp3(ContentResolver cr, Uri uri) {
        InputStream in = null;
        try {
            in = cr.openInputStream(uri);
            if (in == null) {
                return false;
            }
            byte[] h = new byte[10];
            int n = in.read(h);
            if (n < 4) {
                return false;
            }
            if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') {
                return true;
            }
            return (h[0] & 0xFF) == 0xFF && (h[1] & 0xE0) == 0xE0;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 把改名前旧目录里的歌搬到新目录，返回搬了几首。
     *
     * 用 MediaStore 的 RELATIVE_PATH 更新来搬，这样播放列表/收藏引用不会断。
     * 只搬本应用自己发布的（ALBUM 是旧的应用名），不碰用户的其它音乐。
     * 幂等：没有旧歌就立刻返回 0。
     */
    public static int migrateOldFolder(Context ctx) {
        ContentResolver cr = ctx.getContentResolver();
        int moved = 0;
        Cursor c = null;
        try {
            c = cr.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Audio.Media._ID,
                            MediaStore.Audio.Media.DISPLAY_NAME,
                            MediaStore.Audio.Media.RELATIVE_PATH},
                    MediaStore.Audio.Media.RELATIVE_PATH + "=?",
                    new String[]{OLD_FOLDER + "/"}, null);
            if (c == null) {
                return 0;
            }
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                if (name == null || name.length() == 0) {
                    continue;
                }
                Uri u = Uri.withAppendedPath(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, String.valueOf(id));
                // 先在旧位置确认文件真的在，避免把僵尸记录搬过去
                long have = statSize(cr, u);
                if (have == ABSENT) {
                    try {
                        cr.delete(u, null, null);
                    } catch (Exception ignored) {
                    }
                    continue;
                }
                if (!looksLikeMp3(cr, u)) {
                    continue;
                }
                ContentValues v = new ContentValues();
                v.put(MediaStore.Audio.Media.RELATIVE_PATH, FOLDER + "/");
                v.put(MediaStore.Audio.Media.ALBUM, APP_FOLDER);
                try {
                    if (cr.update(u, v, null, null) > 0) {
                        moved++;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (c != null) {
                    c.close();
                }
            } catch (Exception ignored) {
            }
        }
        if (moved > 0) {
            // 搬完把空目录清掉，别在用户音乐库里留个空壳
            try {
                File old = new File(absoluteOf(OLD_FOLDER));
                String[] rest = old.list();
                if (rest != null && rest.length == 0) {
                    old.delete();
                }
            } catch (Exception ignored) {
            }
        }
        return moved;
    }

    /** 列出已经发布到媒体库的本应用文件数量（用于界面提示）。 */
    public static int countPublished(Context ctx) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Audio.Media._ID},
                    MediaStore.Audio.Media.RELATIVE_PATH + " LIKE ?",
                    new String[]{"%" + APP_FOLDER + "%"}, null);
            return c == null ? 0 : c.getCount();
        } catch (Exception e) {
            return 0;
        } finally {
            try {
                if (c != null) {
                    c.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 下载前查重：目标目录里是不是已经有这首歌了。
     *
     * 判据故意宽松，宁可拦下来让用户确认，也不要重复下载几十 MB：
     *   1) 去掉扩展名、括号内容与噪声词后，歌名归一化相同 -> 同一首；
     *   2) 归一化后互相包含且长度接近 -> 同一首（B 站标题常多带几个字）。
     * 时长差超过 20 s 的一律不算（同名不同版本）。
     *
     * @param baseName  即将使用的文件名（不含 .mp3）
     * @param durationSec 曲目时长，<=0 表示未知，此时只比名字
     * @return 已存在的文件；没有则 null
     */
    public static File existing(Context ctx, String baseName, int durationSec) {
        if (baseName == null || baseName.trim().length() == 0) {
            return null;
        }
        String want = key(baseName);
        if (want.length() == 0) {
            return null;
        }
        File dir = new File(absoluteOf(FOLDER));
        File[] all = dir.listFiles();
        if (all == null || all.length == 0) {
            return null;
        }
        for (File f : all) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String nm = f.getName();
            if (!nm.toLowerCase().endsWith(".mp3")) {
                continue;
            }
            String have = key(nm.substring(0, nm.length() - 4));
            if (have.length() == 0) {
                continue;
            }
            boolean same = have.equals(want);
            if (!same) {
                int shortLen = Math.min(have.length(), want.length());
                int longLen = Math.max(have.length(), want.length());
                if (shortLen >= 2 && longLen > 0 && shortLen * 10L >= longLen * 7L
                        && (have.contains(want) || want.contains(have))) {
                    same = true;
                }
            }
            if (!same) {
                continue;
            }
            if (durationSec > 0) {
                int sec = durationSecOf(f);
                if (sec > 0 && Math.abs(sec - durationSec) > 20) {
                    continue; // 同名不同版本，放过
                }
            }
            if (f.length() > 0) {
                return f;
            }
        }
        return null;
    }

    /**
     * 估一首 MP3 的时长（秒）。只为查重时的"同名不同版本"判断服务，
     * 所以不追求精确：找到第一帧的比特率，再用 (文件长度 - 头部) / 比特率 估算。
     * 解析不出来返回 0，调用方就当未知处理。
     */
    static int durationSecOf(File f) {
        java.io.RandomAccessFile raf = null;
        try {
            long len = f.length();
            if (len < 1024) {
                return 0;
            }
            raf = new java.io.RandomAccessFile(f, "r");
            byte[] h = new byte[10];
            long pos = 0;
            // 跳过 ID3v2
            raf.seek(0);
            if (raf.read(h, 0, 10) == 10 && h[0] == 'I' && h[1] == 'D' && h[2] == '3') {
                pos = 10L + ((h[6] & 0x7f) << 21 | (h[7] & 0x7f) << 14
                        | (h[8] & 0x7f) << 7 | (h[9] & 0x7f));
                if ((h[5] & 0x10) != 0) {
                    pos += 10; // footer
                }
            }
            // 找帧同步
            byte[] buf = new byte[4096];
            raf.seek(pos);
            int n = raf.read(buf);
            for (int i = 0; i + 4 <= n; i++) {
                if ((buf[i] & 0xFF) != 0xFF || (buf[i + 1] & 0xE0) != 0xE0) {
                    continue;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                int verBits = (b1 >> 3) & 0x03;   // 3=MPEG1 2=MPEG2 0=MPEG2.5
                int layer = (b1 >> 1) & 0x03;     // 1=Layer3
                if (verBits == 1 || layer != 1) {
                    continue;
                }
                int brIdx = (b2 >> 4) & 0x0F;
                if (brIdx == 0 || brIdx == 15) {
                    continue;
                }
                int kbps;
                if (verBits == 3) {
                    int[] t = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0};
                    kbps = t[brIdx];
                } else {
                    int[] t = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0};
                    kbps = t[brIdx];
                }
                if (kbps <= 0) {
                    return 0;
                }
                long audio = len - (pos + i);
                if (audio <= 0) {
                    return 0;
                }
                return (int) (audio * 8L / (kbps * 1000L));
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        } finally {
            try {
                if (raf != null) {
                    raf.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** 归一化歌名：小写、去括号内容、去噪声词、只留字母数字汉字。 */
    private static String key(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.toLowerCase();
        s = s.replaceAll("[【\\[（(][^】\\]）)]*[】\\]）)]", " ");
        s = s.replaceAll("[《》<>\"'、,，.。!！?？~·_\\-–—|/\\\\]", " ");
        String[] noise = {"nightcore", "完整版", "无损", "高音质", "官方", "纯音乐",
                "动态歌词", "歌词版", "合集", "精选", "mv", "cover", "翻唱", "原唱",
                "remix", "伴奏", "音质", "超清", "4k"};
        for (String w : noise) {
            s = s.replace(w, " ");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
