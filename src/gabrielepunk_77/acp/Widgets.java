/*
 * The home screen widgets of Gabrielepunk 77 ACP:
 * - Server (ServerWidget): state, players and start / stop / restart (stop and restart are confirmed first);
 * - Server status (StatusWidget): small, the state dot and the players online;
 * - Messages (MessagesWidget): unread messages and the newest one, tapping opens that chat;
 * - Quick actions (ActionsWidget): save the world, make it day, clear the weather.
 * Only the buttons the user's account may use are shown (the WCP says which in "can").
 *
 * What they show comes from the WCP's /api/notifications answer ("server", "unread", "can"), kept in the "widgets"
 * preferences: NotifyService saves every answer of its open connection (so the widgets follow the server live
 * while notifications are on), and the widgets ask for it themselves when added, every 30 minutes, with their
 * refresh button and a few times after one of their actions.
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
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

final class Widgets {

    static final String ACTION_REFRESH = "gabrielepunk_77.acp.widget.REFRESH";
    static final String ACTION_RUN = "gabrielepunk_77.acp.widget.RUN";
    static final String EXTRA_ACTION = "action"; // start, stop, restart, save, day, weather

    private static final String PREFS = "widgets";
    private static final String KEY_DATA = "data";   // the last "server", "unread" and "can" of the WCP (JSON)
    private static final String KEY_STATE = "state"; // ok, unknown (the WCP could not be reached) or signed_out
    private static final Class<?>[] KINDS = {ServerWidget.class, StatusWidget.class, MessagesWidget.class, ActionsWidget.class};
    private static final int[] REFRESH_JOBS = {20, 21, 22};
    private static final long[] REFRESH_AFTER_MS = {4_000, 15_000, 45_000}; // after an action: see it happen
    private static final long MIN_AUTO_REFRESH_MS = 10_000;
    private static final int GREEN = Color.rgb(34, 197, 94);
    private static final int AMBER = Color.rgb(245, 158, 11);
    private static final int GRAY = Color.rgb(139, 139, 148);
    private static final int RED = Color.rgb(239, 68, 68);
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
        boolean lastBoard;
        int lastPhotos;
        int lastFiles;
        final Set<String> can = new HashSet<>();
        boolean known;              // at least one answer of the WCP was saved
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Saves a new answer of the WCP; false if it is the same as the last one (nothing to redraw). */
    static boolean save(Context c, String json) {
        SharedPreferences p = prefs(c);
        if (json.equals(p.getString(KEY_DATA, null)) && "ok".equals(p.getString(KEY_STATE, null))) return false;
        p.edit().putString(KEY_DATA, json).putString(KEY_STATE, "ok").apply();
        return true;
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
                toast(c, a.ok() ? doneText(c, action) : errorText(c, a.error));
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

    /** Redraws every widget from the saved data (no network). */
    static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        Data d = load(c);
        for (Class<?> kind : KINDS) {
            int[] ids = m.getAppWidgetIds(new ComponentName(c, kind));
            if (ids.length == 0) continue;
            RemoteViews views;
            if (kind == ServerWidget.class) views = server(c, d);
            else if (kind == StatusWidget.class) views = status(c, d);
            else if (kind == MessagesWidget.class) views = messages(c, d);
            else views = actions(c, d);
            m.updateAppWidget(ids, views);
        }
    }

    private static int color(String state) {
        switch (state) {
            case "online": return GREEN;
            case "starting":
            case "stopping": return AMBER;
            case "offline": return GRAY;
            default: return RED;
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

    private static RemoteViews server(Context c, Data d) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_server);
        boolean signedOut = "signed_out".equals(d.state);
        v.setInt(R.id.dot, "setColorFilter", color(d.state));
        v.setTextViewText(R.id.state, stateText(c, d.state));
        v.setOnClickPendingIntent(R.id.refresh, broadcast(c, ServerWidget.class, ACTION_REFRESH, null));
        v.setOnClickPendingIntent(R.id.header, open(c, signedOut ? null : "#/dashboard"));
        v.setOnClickPendingIntent(R.id.players, open(c, signedOut ? null : "#/dashboard"));
        String players;
        if (signedOut) players = c.getString(R.string.widget_signed_out);
        else if (!d.known) players = "";
        else if ("offline".equals(d.state)) players = c.getString(R.string.widget_server_off);
        else if (d.names.isEmpty()) players = "online".equals(d.state) ? c.getString(R.string.widget_no_players) : "";
        else players = c.getString(R.string.widget_players, d.online, d.max, TextUtils.join(", ", d.names));
        boolean start = d.can.contains("server.start"), stop = d.can.contains("server.stop"), restart = d.can.contains("server.restart");
        boolean controls = !signedOut && (start || stop || restart);
        if (!signedOut && d.known && !controls) players = players.isEmpty() ? c.getString(R.string.widget_no_controls)
                : players + "\n" + c.getString(R.string.widget_no_controls);
        v.setTextViewText(R.id.players, players);
        v.setViewVisibility(R.id.buttons, controls ? View.VISIBLE : View.GONE);
        boolean online = "online".equals(d.state), offline = "offline".equals(d.state);
        button(c, v, R.id.btn_start, start, offline, broadcast(c, ServerWidget.class, ACTION_RUN, "start"));
        button(c, v, R.id.btn_stop, stop, online, confirm(c, "stop"));
        button(c, v, R.id.btn_restart, restart, online, confirm(c, "restart"));
        return v;
    }

    private static RemoteViews status(Context c, Data d) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_status);
        v.setInt(R.id.dot, "setColorFilter", color(d.state));
        String text = "online".equals(d.state) && d.max > 0 ? d.online + "/" + d.max : stateText(c, d.state);
        v.setTextViewText(R.id.state, text);
        v.setOnClickPendingIntent(android.R.id.background, open(c, "signed_out".equals(d.state) ? null : "#/dashboard"));
        return v;
    }

    private static RemoteViews messages(Context c, Data d) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_messages);
        boolean signedOut = "signed_out".equals(d.state);
        v.setTextViewText(R.id.title, d.unread > 0 && !signedOut
                ? c.getResources().getQuantityString(R.plurals.widget_unread, d.unread, d.unread)
                : c.getString(R.string.widget_messages));
        String preview;
        if (signedOut) preview = c.getString(R.string.widget_signed_out);
        else if (!d.known) preview = c.getString(R.string.state_unknown);
        else if (d.unread > 0 && d.lastName != null) preview = (d.lastBoard ? "📣 " : "") + d.lastName + ": "
                + NotifyService.messageText(c, d.lastText, d.lastPhotos, d.lastFiles);
        else preview = c.getString(R.string.widget_all_read);
        v.setTextViewText(R.id.preview, preview);
        v.setViewVisibility(R.id.badge, d.unread > 0 && !signedOut ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.badge, d.unread > 99 ? "99+" : String.valueOf(d.unread));
        String target = signedOut ? null : d.unread > 0 && d.lastBoard ? "?board=1"
                : d.unread > 0 && d.lastPeer != null ? "?chat=" + d.lastPeer : "?chat=";
        v.setOnClickPendingIntent(android.R.id.background, open(c, target));
        v.setOnClickPendingIntent(R.id.refresh, broadcast(c, MessagesWidget.class, ACTION_REFRESH, null));
        return v;
    }

    private static RemoteViews actions(Context c, Data d) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_actions);
        boolean signedOut = "signed_out".equals(d.state);
        boolean online = "online".equals(d.state);
        boolean save = !signedOut && d.can.contains("dashboard.save"), day = !signedOut && d.can.contains("dashboard.time"),
                weather = !signedOut && d.can.contains("dashboard.weather");
        button(c, v, R.id.act_save, save, online, broadcast(c, ActionsWidget.class, ACTION_RUN, "save"));
        button(c, v, R.id.act_day, day, online, broadcast(c, ActionsWidget.class, ACTION_RUN, "day"));
        button(c, v, R.id.act_weather, weather, online, broadcast(c, ActionsWidget.class, ACTION_RUN, "weather"));
        boolean none = !save && !day && !weather;
        v.setViewVisibility(R.id.note, none ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.note, signedOut ? c.getString(R.string.widget_signed_out)
                : d.known ? c.getString(R.string.widget_no_actions) : c.getString(R.string.state_unknown));
        if (none) v.setOnClickPendingIntent(R.id.note, open(c, signedOut ? null : "#/dashboard"));
        return v;
    }

    /** A widget button: hidden without the permission, dimmed when it does not apply now (it still answers). */
    private static void button(Context c, RemoteViews v, int id, boolean allowed, boolean applies, PendingIntent click) {
        v.setViewVisibility(id, allowed ? View.VISIBLE : View.GONE);
        if (!allowed) return;
        int icon = id == R.id.btn_start ? R.id.btn_start_icon : id == R.id.btn_stop ? R.id.btn_stop_icon
                : id == R.id.btn_restart ? R.id.btn_restart_icon : id == R.id.act_save ? R.id.act_save_icon
                : id == R.id.act_day ? R.id.act_day_icon : R.id.act_weather_icon;
        int label = id == R.id.btn_start ? R.id.btn_start_label : id == R.id.btn_stop ? R.id.btn_stop_label
                : id == R.id.btn_restart ? R.id.btn_restart_label : id == R.id.act_save ? R.id.act_save_label
                : id == R.id.act_day ? R.id.act_day_label : R.id.act_weather_label;
        v.setInt(icon, "setImageAlpha", applies ? 255 : DIM);
        v.setTextColor(label, c.getColor(applies ? R.color.widget_text : R.color.widget_text_secondary));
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
