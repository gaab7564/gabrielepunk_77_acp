/*
 * The home screen widgets of Gabrielepunk 77 ACP:
 * - Server (ServerWidget): state, players and start / stop / restart (stop and restart are confirmed first);
 *   made small (about 1x1) it shows just the logo and the state pill, one row high its main action;
 * - Messages (MessagesWidget): unread messages and the newest one with its sender's picture, tapping opens that chat;
 * - Quick actions (ActionsWidget): save the world, make it day, clear the weather.
 * Only the buttons the user's account may use are shown (the WCP says which in "can"). Every widget has a layout
 * for each size range (the *_SIZES tables): Android 12+ switches between them by itself while it is resized, older
 * versions get the one for the size the launcher reports.
 *
 * What they show comes from the WCP's /api/notifications answer ("server", "unread", "can"), kept in the "widgets"
 * preferences: NotifyService saves every answer of its open connection (so the widgets follow the server live
 * while notifications are on), and the widgets ask for it themselves when added, every 30 minutes, with their
 * refresh button and a few times after one of their actions. Their texts are in the language chosen in the site
 * (Lang): every text is set here, because the launcher would show the layouts' own texts in the phone's language.
 */
package gabrielepunk_77.acp;

import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

final class Widgets {

    static final String ACTION_REFRESH = "gabrielepunk_77.acp.widget.REFRESH";
    static final String ACTION_RUN = "gabrielepunk_77.acp.widget.RUN";
    static final String EXTRA_ACTION = "action"; // start, stop, restart, save, day, weather

    private static final String PREFS = "widgets";
    private static final String KEY_DATA = "data";   // the last "server", "unread" and "can" of the WCP (JSON)
    private static final String KEY_STATE = "state"; // ok, unknown (the WCP could not be reached) or signed_out
    private static final String KEY_AVATAR = "avatar"; // address of the picture saved in AVATAR_FILE
    private static final String AVATAR_FILE = "widget_avatar.png";
    private static final int AVATAR_PX = 128;
    private static final int AVATAR_MAX_BYTES = 4 * 1024 * 1024;
    private static final Class<?>[] KINDS = {ServerWidget.class, MessagesWidget.class, ActionsWidget.class};

    // Layout variants: the smallest size (dp, width x height) each one needs. The biggest one that fits is shown.
    private static final int SERVER_TINY = 0, SERVER_ROW = 1, SERVER_NARROW = 2, SERVER_FULL = 3;
    private static final int MESSAGES_TINY = 0, MESSAGES_ROW = 1, MESSAGES_TALL = 2;
    private static final int ACTIONS_ICONS = 0, ACTIONS_LABELS = 1, ACTIONS_COLUMN = 2;
    static final int[][] SERVER_SIZES = {{40, 40}, {130, 40}, {110, 150}, {220, 150}};
    static final int[][] MESSAGES_SIZES = {{40, 40}, {130, 40}, {130, 150}};
    static final int[][] ACTIONS_SIZES = {{40, 40}, {210, 40}, {110, 150}};
    private static final int[] REFRESH_JOBS = {20, 21, 22};
    private static final long[] REFRESH_AFTER_MS = {4_000, 15_000, 45_000}; // after an action: see it happen
    private static final long MIN_AUTO_REFRESH_MS = 10_000;
    private static final int DIM = 90; // image alpha (of 255) of buttons that do not apply right now

    private static final AtomicBoolean refreshing = new AtomicBoolean();
    private static volatile long lastRefresh;

    private Widgets() {
    }

    // ------------------------------------------------------------------ data

    /** What the widgets show, read from the preferences. */
    private static final class Data {
        String state = "unknown";   // online, offline, starting, stopping, unknown, signed_out
        int online;
        int max;
        final List<String> names = new ArrayList<>();
        int unread;
        String lastName;
        String lastPeer;
        String lastText = "";
        String lastAvatar;          // address of the sender's picture on the WCP, or null
        boolean lastBoard;
        int lastPhotos;
        int lastFiles;
        final Set<String> can = new HashSet<>();
        boolean known;              // at least one answer of the WCP was saved
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Saves a new answer of the WCP (and the picture of the newest message's sender, downloaded here: call it off
     *  the main thread); false if it is the same as the last one (nothing to redraw). */
    static boolean save(Context c, String json) {
        SharedPreferences p = prefs(c);
        if (json.equals(p.getString(KEY_DATA, null)) && "ok".equals(p.getString(KEY_STATE, null))) return false;
        p.edit().putString(KEY_DATA, json).putString(KEY_STATE, "ok").apply();
        Data d = load(c);
        if (d.lastAvatar != null) saveAvatar(c, d.lastAvatar);
        return true;
    }

    // ------------------------------------------------------------------ the sender's picture

    /** Downloads a profile picture of the WCP (signed in with the app's session) and keeps it round, unless it is the
     *  one already saved. A picture that cannot be loaded leaves the initial in its place. */
    private static void saveAvatar(Context c, String address) {
        File file = new File(c.getCacheDir(), AVATAR_FILE);
        SharedPreferences p = prefs(c);
        if (address.equals(p.getString(KEY_AVATAR, null)) && file.isFile()) return;
        String cookie = NotifyService.cookie(c);
        if (cookie == null || !address.startsWith("/api/avatar/")) return;
        try {
            HttpURLConnection http = (HttpURLConnection) new URL(NotifyService.HOME + address.substring(1)).openConnection();
            http.setConnectTimeout(15_000);
            http.setReadTimeout(15_000);
            http.setInstanceFollowRedirects(false);
            http.setRequestProperty("Cookie", cookie);
            http.setRequestProperty("User-Agent", NotifyService.agent(c));
            http.setRequestProperty("X-Requested-With", "panel");
            if (http.getResponseCode() != 200) return;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = http.getInputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    bytes.write(buffer, 0, n);
                    if (bytes.size() > AVATAR_MAX_BYTES) return;
                }
            }
            Bitmap picture = BitmapFactory.decodeByteArray(bytes.toByteArray(), 0, bytes.size());
            if (picture == null) return;
            Bitmap round = round(picture);
            File part = new File(c.getCacheDir(), AVATAR_FILE + ".part");
            try (FileOutputStream out = new FileOutputStream(part)) {
                round.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            if (part.renameTo(file)) p.edit().putString(KEY_AVATAR, address).apply();
        } catch (IOException | RuntimeException e) {
            // no picture this time: the initial is shown
        }
    }

    /** The middle square of a picture, round, AVATAR_PX wide. */
    private static Bitmap round(Bitmap source) {
        int side = Math.min(source.getWidth(), source.getHeight());
        Bitmap square = Bitmap.createBitmap(source, (source.getWidth() - side) / 2, (source.getHeight() - side) / 2, side, side);
        Bitmap scaled = Bitmap.createScaledBitmap(square, AVATAR_PX, AVATAR_PX, true);
        Bitmap out = Bitmap.createBitmap(AVATAR_PX, AVATAR_PX, Bitmap.Config.ARGB_8888);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        new Canvas(out).drawCircle(AVATAR_PX / 2f, AVATAR_PX / 2f, AVATAR_PX / 2f, paint);
        return out;
    }

    /** The saved picture of this sender, or null. */
    private static Bitmap avatar(Context c, String address) {
        if (address == null || !address.equals(prefs(c).getString(KEY_AVATAR, null))) return null;
        return BitmapFactory.decodeFile(new File(c.getCacheDir(), AVATAR_FILE).getPath());
    }

    /** "unknown" (WCP not reachable: the last data stays) or "signed_out" (the data goes). */
    static void setState(Context c, String state) {
        SharedPreferences.Editor e = prefs(c).edit().putString(KEY_STATE, state);
        if ("signed_out".equals(state)) e.remove(KEY_DATA);
        e.apply();
    }

    private static Data load(Context c) {
        SharedPreferences p = prefs(c);
        Data d = new Data();
        String json = p.getString(KEY_DATA, null);
        String state = p.getString(KEY_STATE, NotifyService.cookie(c) == null ? "signed_out" : "unknown");
        if (json != null) {
            try {
                JSONObject o = new JSONObject(json);
                JSONObject server = o.optJSONObject("server");
                if (server != null) {
                    d.state = server.optString("state", "unknown");
                    d.online = server.optInt("online", 0);
                    d.max = server.optInt("max", 0);
                    JSONArray names = server.optJSONArray("names");
                    for (int i = 0; names != null && i < names.length(); i++) d.names.add(names.getString(i));
                }
                JSONObject unread = o.optJSONObject("unread");
                if (unread != null) {
                    d.unread = unread.optInt("count", 0);
                    JSONObject last = unread.optJSONObject("last");
                    if (last != null) {
                        d.lastName = last.isNull("name") ? null : last.optString("name", null);
                        d.lastPeer = last.isNull("peer") ? null : last.optString("peer", null);
                        d.lastText = last.isNull("text") ? "" : last.optString("text", "");
                        d.lastAvatar = last.isNull("avatar") ? null : last.optString("avatar", null);
                        d.lastBoard = last.optBoolean("board", false);
                        d.lastPhotos = last.optInt("photos", 0);
                        d.lastFiles = last.optInt("files", 0);
                    }
                }
                JSONArray can = o.optJSONArray("can");
                for (int i = 0; can != null && i < can.length(); i++) d.can.add(can.getString(i));
                d.known = true;
            } catch (JSONException e) {
                d.known = false;
            }
        }
        if (!"ok".equals(state)) d.state = state;
        return d;
    }

    /** Players online now (for the stop/restart confirmation), from the last answer. */
    static int playersOnline(Context c) {
        Data d = load(c);
        return "online".equals(d.state) ? d.online : 0;
    }

    static boolean any(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (Class<?> kind : KINDS) {
            if (m.getAppWidgetIds(new ComponentName(c, kind)).length > 0) return true;
        }
        return false;
    }

    /** Asks the WCP for fresh data (in the background) and redraws every widget; done runs at the end (any thread).
     *  auto: skipped if it was done a few seconds ago (every widget asks when the launcher updates them). */
    static void refresh(Context context, boolean auto, Runnable done) {
        Context c = context.getApplicationContext();
        if ((auto && System.currentTimeMillis() - lastRefresh < MIN_AUTO_REFRESH_MS) || !refreshing.compareAndSet(false, true)) {
            if (done != null) done.run();
            return;
        }
        new Thread(() -> {
            try {
                String cookie = NotifyService.cookie(c);
                if (cookie == null) {
                    setState(c, "signed_out");
                } else {
                    try {
                        Feed.Result r = new Feed(NotifyService.HOME, NotifyService.agent(c)).poll(cookie, 0, false);
                        if (r.status == 200 && r.widget != null) save(c, r.widget);
                        else setState(c, r.status == 401 ? "signed_out" : "unknown");
                    } catch (IOException | RuntimeException e) {
                        setState(c, "unknown");
                    }
                }
                lastRefresh = System.currentTimeMillis();
                updateAll(c);
            } finally {
                refreshing.set(false);
                if (done != null) done.run();
            }
        }, "widgets").start();
    }

    // ------------------------------------------------------------------ actions

    /** Runs a widget button on the WCP (in the background), says how it went, and refreshes a few times. */
    static void run(Context context, String action, Runnable done) {
        Context c = context.getApplicationContext();
        String path = action == null ? null : action.matches("start|stop|restart") ? "api/server/" + action
                : action.matches("save|day|weather") ? "api/quick" : null;
        if (path == null) {
            if (done != null) done.run();
            return;
        }
        new Thread(() -> {
            try {
                String cookie = NotifyService.cookie(c);
                PanelApi.Answer a;
                if (cookie == null) {
                    a = new PanelApi.Answer();
                    a.status = 401;
                    a.error = "unauthorized";
                } else {
                    JSONObject body = null;
                    if (path.equals("api/quick")) {
                        body = new JSONObject();
                        try {
                            body.put("action", action);
                        } catch (JSONException e) {
                            body = null;
                        }
                    }
                    a = new PanelApi(NotifyService.HOME, NotifyService.agent(c)).post(cookie, path, body);
                }
                Context text = Lang.of(c);
                toast(c, a.ok() ? doneText(text, action) : errorText(text, a.error));
                lastRefresh = 0;
                refresh(c, false, null);
                if (a.ok()) scheduleRefreshes(c);
            } finally {
                if (done != null) done.run();
            }
        }, "widget-action").start();
    }

    private static String doneText(Context c, String action) {
        switch (action) {
            case "start": return c.getString(R.string.widget_done_start);
            case "stop": return c.getString(R.string.widget_done_stop);
            case "restart": return c.getString(R.string.widget_done_restart);
            case "save": return c.getString(R.string.widget_done_save);
            case "day": return c.getString(R.string.widget_done_day);
            default: return c.getString(R.string.widget_done_weather);
        }
    }

    private static String errorText(Context c, String code) {
        switch (code == null ? "" : code) {
            case "forbidden": return c.getString(R.string.widget_err_forbidden);
            case "server_offline": return c.getString(R.string.widget_err_offline);
            case "already_online": return c.getString(R.string.widget_err_online);
            case "busy": return c.getString(R.string.widget_err_busy);
            case "maintenance": return c.getString(R.string.widget_err_maintenance);
            case "server_starting": return c.getString(R.string.widget_err_starting);
            case "unauthorized": return c.getString(R.string.widget_err_session);
            case "network": return c.getString(R.string.widget_err_network);
            default: return c.getString(R.string.widget_err_other, code);
        }
    }

    private static void toast(Context c, String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, text, Toast.LENGTH_LONG).show());
    }

    private static void scheduleRefreshes(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        for (int i = 0; i < REFRESH_JOBS.length; i++) {
            js.schedule(new JobInfo.Builder(REFRESH_JOBS[i], new ComponentName(c, WidgetRefreshJob.class))
                    .setMinimumLatency(REFRESH_AFTER_MS[i])
                    .setOverrideDeadline(REFRESH_AFTER_MS[i] + 10_000)
                    .build());
        }
    }

    // ------------------------------------------------------------------ drawing

    /** Redraws every widget from the saved data (no network), with texts in the site's language. */
    static void updateAll(Context context) {
        AppWidgetManager m = AppWidgetManager.getInstance(context);
        Context c = Lang.of(context.getApplicationContext());
        Data d = load(c);
        for (Class<?> kind : KINDS) {
            for (int id : m.getAppWidgetIds(new ComponentName(context, kind))) m.updateAppWidget(id, views(c, m, id, kind, d));
        }
    }

    private static int[][] sizes(Class<?> kind) {
        return kind == ServerWidget.class ? SERVER_SIZES : kind == MessagesWidget.class ? MESSAGES_SIZES : ACTIONS_SIZES;
    }

    /** All the size variants of a widget (Android 12+ picks the one that fits), or the one for its current size. */
    private static RemoteViews views(Context c, AppWidgetManager m, int id, Class<?> kind, Data d) {
        int[][] sizes = sizes(kind);
        if (Build.VERSION.SDK_INT >= 31) {
            Map<SizeF, RemoteViews> all = new ArrayMap<>();
            for (int v = 0; v < sizes.length; v++) all.put(new SizeF(sizes[v][0], sizes[v][1]), build(c, kind, v, d));
            return new RemoteViews(all);
        }
        Bundle o = m.getAppWidgetOptions(id); // portrait: the minimum width and the maximum height
        int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT);
        int fallback = kind == ServerWidget.class ? SERVER_FULL : kind == MessagesWidget.class ? MESSAGES_ROW : ACTIONS_LABELS;
        return build(c, kind, pick(sizes, w, h, fallback), d);
    }

    /** The biggest variant that fits w x h dp; fallback when the launcher does not tell the size. */
    static int pick(int[][] sizes, int w, int h, int fallback) {
        if (w <= 0 || h <= 0) return fallback;
        int best = 0;
        for (int v = 0; v < sizes.length; v++) {
            boolean fits = sizes[v][0] <= w && sizes[v][1] <= h;
            if (fits && sizes[v][0] * sizes[v][1] >= sizes[best][0] * sizes[best][1]) best = v;
        }
        return best;
    }

    private static RemoteViews build(Context c, Class<?> kind, int variant, Data d) {
        if (kind == ServerWidget.class) {
            return variant == SERVER_TINY ? serverTiny(c, d) : variant == SERVER_ROW ? serverRow(c, d)
                    : server(c, d, variant == SERVER_FULL);
        }
        if (kind == MessagesWidget.class) return messages(c, d, variant);
        return actions(c, d, variant);
    }

    /** The state dot's color: the WCP's green / amber / red, grey when the WCP cannot say. */
    private static int color(Context c, String state) {
        switch (state) {
            case "online": return c.getColor(R.color.w_green);
            case "starting":
            case "stopping": return c.getColor(R.color.w_amber);
            case "offline": return c.getColor(R.color.w_red);
            default: return c.getColor(R.color.w_text3);
        }
    }

    private static String stateText(Context c, String state) {
        switch (state) {
            case "online": return c.getString(R.string.state_online);
            case "offline": return c.getString(R.string.state_offline);
            case "starting": return c.getString(R.string.state_starting);
            case "stopping": return c.getString(R.string.state_stopping);
            case "signed_out": return c.getString(R.string.state_signed_out);
            default: return c.getString(R.string.state_unknown);
        }
    }

    /** The state pill (dot + text), as in the WCP's top bar. */
    private static void pill(Context c, RemoteViews v, Data d, String text) {
        v.setInt(R.id.dot, "setColorFilter", color(c, d.state));
        v.setTextViewText(R.id.state, text);
    }

    /** The whole server widget (2x2 and bigger); narrow (not wide): the buttons show only their icons. */
    private static RemoteViews server(Context c, Data d, boolean wide) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_server);
        for (int label : new int[] {R.id.btn_start_label, R.id.btn_restart_label, R.id.btn_stop_label}) {
            v.setViewVisibility(label, wide ? View.VISIBLE : View.GONE);
        }
        v.setTextViewText(R.id.btn_start_label, c.getString(R.string.widget_start));
        v.setTextViewText(R.id.btn_restart_label, c.getString(R.string.widget_restart));
        v.setTextViewText(R.id.btn_stop_label, c.getString(R.string.widget_stop));
        v.setTextViewText(R.id.count_label, c.getString(R.string.widget_players_label));
        v.setContentDescription(R.id.refresh, c.getString(R.string.widget_refresh));
        boolean signedOut = "signed_out".equals(d.state), online = "online".equals(d.state), offline = "offline".equals(d.state);
        pill(c, v, d, stateText(c, d.state));
        v.setInt(R.id.refresh, "setColorFilter", c.getColor(R.color.w_text3));
        v.setOnClickPendingIntent(R.id.refresh, broadcast(c, ServerWidget.class, ACTION_REFRESH, null));
        PendingIntent openApp = open(c, signedOut ? null : "#/dashboard");
        v.setOnClickPendingIntent(R.id.header, openApp);
        v.setOnClickPendingIntent(R.id.stats, openApp);
        v.setOnClickPendingIntent(R.id.hint, openApp);
        // Players when online; otherwise one sentence about what is going on.
        String hint = signedOut ? c.getString(R.string.widget_signed_out)
                : !d.known || "unknown".equals(d.state) ? c.getString(R.string.widget_hint_unknown)
                : offline ? c.getString(R.string.widget_server_off)
                : "starting".equals(d.state) ? c.getString(R.string.widget_hint_starting)
                : "stopping".equals(d.state) ? c.getString(R.string.widget_hint_stopping) : null;
        v.setViewVisibility(R.id.stats, hint == null ? View.VISIBLE : View.GONE);
        if (hint == null) {
            v.setTextViewText(R.id.count, d.max > 0 ? d.online + "/" + d.max : String.valueOf(d.online));
            v.setTextViewText(R.id.names, d.names.isEmpty() ? c.getString(R.string.widget_no_players) : TextUtils.join(", ", d.names));
        }
        // Only the actions that apply now and that the account may use.
        boolean start = offline && d.can.contains("server.start");
        boolean restart = online && d.can.contains("server.restart");
        boolean stop = online && d.can.contains("server.stop");
        boolean controls = !signedOut && d.known && (d.can.contains("server.start") || d.can.contains("server.stop")
                || d.can.contains("server.restart"));
        if (!signedOut && d.known && !controls) hint = (hint == null ? "" : hint + "\n") + c.getString(R.string.widget_no_controls);
        v.setViewVisibility(R.id.hint, hint == null ? View.GONE : View.VISIBLE);
        v.setTextViewText(R.id.hint, hint == null ? "" : hint);
        v.setViewVisibility(R.id.buttons, start || restart || stop ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.btn_start, start ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.btn_restart, restart ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.btn_stop, stop ? View.VISIBLE : View.GONE);
        v.setInt(R.id.btn_stop_icon, "setColorFilter", c.getColor(R.color.w_red));
        v.setTextColor(R.id.btn_stop_label, c.getColor(R.color.w_red));
        v.setOnClickPendingIntent(R.id.btn_start, broadcast(c, ServerWidget.class, ACTION_RUN, "start"));
        v.setOnClickPendingIntent(R.id.btn_restart, confirm(c, "restart"));
        v.setOnClickPendingIntent(R.id.btn_stop, confirm(c, "stop"));
        return v;
    }

    private static String compactState(Context c, Data d) {
        return "online".equals(d.state) && d.max > 0 ? d.online + "/" + d.max
                : "signed_out".equals(d.state) ? c.getString(R.string.widget_sign_in) : stateText(c, d.state);
    }

    /** The server widget at its smallest (about 1x1): logo and state pill (the players when online). */
    private static RemoteViews serverTiny(Context c, Data d) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_server_tiny);
        pill(c, v, d, compactState(c, d));
        v.setOnClickPendingIntent(android.R.id.background, open(c, "signed_out".equals(d.state) ? null : "#/dashboard"));
        return v;
    }

    /** The server widget one row high: name, state pill and the main action that applies (start, or stop). */
    private static RemoteViews serverRow(Context c, Data d) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_server_row);
        boolean online = "online".equals(d.state);
        pill(c, v, d, online && d.max > 0 ? stateText(c, d.state) + " · " + compactState(c, d) : compactState(c, d));
        v.setOnClickPendingIntent(android.R.id.background, open(c, "signed_out".equals(d.state) ? null : "#/dashboard"));
        boolean start = "offline".equals(d.state) && d.can.contains("server.start");
        boolean stop = online && d.can.contains("server.stop");
        v.setViewVisibility(R.id.action, start || stop ? View.VISIBLE : View.GONE);
        v.setInt(R.id.action, "setBackgroundResource", start ? R.drawable.w_btn_primary : R.drawable.w_btn);
        v.setImageViewResource(R.id.action_icon, start ? R.drawable.ic_w_play_primary : R.drawable.ic_w_stop);
        if (stop) v.setInt(R.id.action_icon, "setColorFilter", c.getColor(R.color.w_red));
        v.setOnClickPendingIntent(R.id.action, start ? broadcast(c, ServerWidget.class, ACTION_RUN, "start") : confirm(c, "stop"));
        return v;
    }

    private static RemoteViews messages(Context c, Data d, int variant) {
        int layout = variant == MESSAGES_TINY ? R.layout.widget_messages_tiny
                : variant == MESSAGES_TALL ? R.layout.widget_messages_tall : R.layout.widget_messages;
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        boolean signedOut = "signed_out".equals(d.state);
        boolean news = !signedOut && d.unread > 0 && d.lastName != null;
        String title = news ? (d.lastBoard ? c.getString(R.string.notify_board_title) : d.lastName) : c.getString(R.string.widget_messages);
        String preview;
        if (signedOut) preview = c.getString(R.string.widget_signed_out);
        else if (!d.known) preview = c.getString(R.string.state_unknown);
        else if (news) preview = (d.lastBoard ? d.lastName + ": " : "") + NotifyService.messageText(c, d.lastText, d.lastPhotos, d.lastFiles);
        else preview = c.getString(R.string.widget_all_read);
        if (variant != MESSAGES_TINY) { // the smallest one has only the picture and the count
            v.setTextViewText(R.id.title, title);
            v.setTextViewText(R.id.preview, preview);
        }
        // Who wrote the newest message: their picture, else their initial; the message icon when there is none.
        Bitmap picture = news ? avatar(c, d.lastAvatar) : null;
        boolean initial = picture == null && news && !d.lastName.isEmpty();
        v.setViewVisibility(R.id.avatar, picture != null ? View.VISIBLE : View.GONE);
        if (picture != null) v.setImageViewBitmap(R.id.avatar, picture);
        v.setViewVisibility(R.id.initial, initial ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.icon, picture == null && !initial ? View.VISIBLE : View.GONE);
        if (initial) v.setTextViewText(R.id.initial, d.lastName.substring(0, 1).toUpperCase(java.util.Locale.ROOT));
        v.setImageViewResource(R.id.icon, !signedOut && d.known && d.unread == 0 ? R.drawable.ic_w_check : R.drawable.ic_w_message);
        v.setViewVisibility(R.id.badge, news ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.badge, d.unread > 99 ? "99+" : String.valueOf(d.unread));
        String target = signedOut ? null : news && d.lastBoard ? "?board=1" : news && d.lastPeer != null ? "?chat=" + d.lastPeer : "?chat=";
        v.setOnClickPendingIntent(android.R.id.background, open(c, target));
        return v;
    }

    private static RemoteViews actions(Context c, Data d, int variant) {
        RemoteViews v = new RemoteViews(c.getPackageName(), variant == ACTIONS_COLUMN ? R.layout.widget_actions_column : R.layout.widget_actions);
        if (variant == ACTIONS_ICONS) { // too narrow for the names
            for (int label : new int[] {R.id.act_save_label, R.id.act_day_label, R.id.act_weather_label}) v.setViewVisibility(label, View.GONE);
        }
        v.setTextViewText(R.id.act_save_label, c.getString(R.string.widget_save));
        v.setTextViewText(R.id.act_day_label, c.getString(R.string.widget_day));
        v.setTextViewText(R.id.act_weather_label, c.getString(R.string.widget_weather));
        boolean signedOut = "signed_out".equals(d.state);
        boolean online = "online".equals(d.state);
        boolean save = !signedOut && d.can.contains("dashboard.save"), day = !signedOut && d.can.contains("dashboard.time"),
                weather = !signedOut && d.can.contains("dashboard.weather");
        tile(c, v, R.id.act_save, R.id.act_save_icon, R.id.act_save_label, save, online, broadcast(c, ActionsWidget.class, ACTION_RUN, "save"));
        tile(c, v, R.id.act_day, R.id.act_day_icon, R.id.act_day_label, day, online, broadcast(c, ActionsWidget.class, ACTION_RUN, "day"));
        tile(c, v, R.id.act_weather, R.id.act_weather_icon, R.id.act_weather_label, weather, online,
                broadcast(c, ActionsWidget.class, ACTION_RUN, "weather"));
        boolean none = !save && !day && !weather;
        v.setViewVisibility(R.id.note, none ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.note, signedOut ? c.getString(R.string.widget_signed_out)
                : d.known ? c.getString(R.string.widget_no_actions) : c.getString(R.string.state_unknown));
        if (none) v.setOnClickPendingIntent(R.id.note, open(c, signedOut ? null : "#/dashboard"));
        return v;
    }

    /** A quick action tile: hidden without the permission, faded while the server is not online (it still answers). */
    private static void tile(Context c, RemoteViews v, int id, int icon, int label, boolean allowed, boolean applies, PendingIntent click) {
        v.setViewVisibility(id, allowed ? View.VISIBLE : View.GONE);
        if (!allowed) return;
        v.setInt(icon, "setImageAlpha", applies ? 255 : DIM);
        v.setTextColor(label, c.getColor(applies ? R.color.w_text : R.color.w_text3));
        v.setOnClickPendingIntent(id, click);
    }

    private static PendingIntent broadcast(Context c, Class<?> kind, String action, String extra) {
        Intent intent = new Intent(c, kind).setAction(action);
        if (extra != null) intent.putExtra(EXTRA_ACTION, extra);
        return PendingIntent.getBroadcast(c, (kind.getName() + action + extra).hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Opens the app on a page or chat (see MainActivity), or on its start page (null). */
    private static PendingIntent open(Context c, String target) {
        Intent intent = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (target != null) intent.putExtra(NotifyService.EXTRA_OPEN, target);
        return PendingIntent.getActivity(c, ("widget" + target).hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent confirm(Context c, String action) {
        Intent intent = new Intent(c, ConfirmActivity.class).putExtra(EXTRA_ACTION, action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return PendingIntent.getActivity(c, ("confirm" + action).hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
