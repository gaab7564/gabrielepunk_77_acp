/*
 * Phone notifications of Gabrielepunk 77 ACP, also while the app is closed: new messages and announcements,
 * requests to decide, decisions on your own requests, and the server coming online after a manual start or
 * restart (the WCP leaves out the automatic ones, like the 03:00 restart).
 *
 * A foreground service (Android requires its small permanent notification, in a silent "Background connection"
 * channel) keeps one long request to the WCP open at a time (see Feed), signed in with the session cookie that
 * MainActivity copies here. No Google services are needed. It starts again by itself after a reboot, an app update
 * or when the system ends it (WatchdogJob checks every 15 minutes), and stops when the user signs out, the session
 * ends or notifications are turned off for the app. Every answer also updates the home screen widgets (Widgets).
 */
package gabrielepunk_77.acp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

public final class NotifyService extends Service {

    static final String HOST = "gabrielepunk-77-wcp.sole-fiordland.ts.net";
    static final String HOME = "https://" + HOST + "/";
    static final String SESSION_COOKIE = "__Host-panel=";
    static final String EXTRA_OPEN = "open"; // what MainActivity opens: "?chat=<key>", "?board=1", "#/<page>"

    private static final String PREFS = "notifications";
    private static final String KEY_COOKIE = "cookie";
    private static final String KEY_REJECTED = "rejected_cookie"; // the WCP said this session is over
    private static final String KEY_SINCE = "since";
    private static final String KEY_SHOWN = "shown";

    private static final String CH_MESSAGES = "messages";
    private static final String CH_REQUESTS = "requests";
    private static final String CH_SERVER = "server";
    private static final String CH_ACCOUNT = "account";
    private static final String CH_CONNECTION = "connection";

    private static final int ID_CONNECTION = 1; // the permanent notification of the service
    private static final int ID_ITEM = 2;       // every other one, told apart by its tag
    private static final int WATCHDOG_JOB = 1;
    private static final long WATCHDOG_MS = 15 * 60 * 1000L;

    private static final long[] BACKOFF_MS = {5_000, 10_000, 30_000, 60_000, 120_000, 300_000};
    private static final long BUSY_PAUSE_MS = 15_000;   // the WCP answered at once without waiting
    private static final long STUCK_MS = 90_000;        // a request open this long is dead (Feed's timeout is 80 s)
    private static final long WAKE_MS = 10_000;
    private static final int SHOWN_KEPT = 300;
    private static final int LINES_KEPT = 5;            // lines of a conversation's notification

    /** True while MainActivity is on screen: the page shows everything itself, so nothing is posted then;
     *  new messages and requests wait in "deferred" and are posted when the app leaves the screen if they are
     *  still unread / waiting (the page may have been too slow to show them, e.g. while it was closing). */
    private static volatile boolean appVisible;
    private static final int DEFERRED_KEPT = 100;
    private static volatile NotifyService instance;

    private final Object pauseLock = new Object();
    private final Map<String, ArrayDeque<CharSequence>> lines = new HashMap<>(); // conversation tag -> newest lines
    private final List<Feed.Item> deferred = new ArrayList<>(); // what came while the app was on screen
    private Feed.Result last;                                    // the newest answer (unread counts, requests)
    private Feed feed;
    private SharedPreferences prefs;
    private NotificationManager manager;
    private PowerManager.WakeLock wakeLock;
    private ConnectivityManager.NetworkCallback networkCallback;
    private Thread worker;
    private volatile boolean running;
    private boolean wakeUp;
    private Boolean connected;
    private Network network;

    // ------------------------------------------------------------------ control (any thread)

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    /** Called by MainActivity with the WebView's cookies of the WCP (null: signed out). */
    static void saveSession(Context c, String cookie) {
        SharedPreferences p = prefs(c);
        String old = p.getString(KEY_COOKIE, null);
        if (cookie == null || !cookie.contains(SESSION_COOKIE)) {
            if (old == null) return;
            p.edit().clear().apply();
            stop(c);
            cancelWatchdog(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancelAll();
            Widgets.setState(c, "signed_out");
            Widgets.updateAll(c);
            return;
        }
        if (cookie.equals(old)) return;
        // A new sign-in (maybe another account): start over from now.
        p.edit().putString(KEY_COOKIE, cookie).remove(KEY_REJECTED).remove(KEY_SINCE).remove(KEY_SHOWN).apply();
        NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(CH_ACCOUNT, ID_ITEM);
        if (Widgets.any(c)) Widgets.refresh(c, false, null);
    }

    /** The session cookie to use (null: signed out, or a session the WCP has refused). */
    static String cookie(Context c) {
        SharedPreferences p = prefs(c);
        String cookie = p.getString(KEY_COOKIE, null);
        return cookie != null && !cookie.equals(p.getString(KEY_REJECTED, null)) ? cookie : null;
    }

    /** The User-Agent of the app's own requests (not the WebView's). */
    static String agent(Context c) {
        return "Gabrielepunk77ACP/" + version(c) + " (Android " + Build.VERSION.RELEASE + ")";
    }

    @SuppressWarnings("deprecation")
    private static String versionName(Context c) throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
    }

    /** The app's version ("2.0"): the site compares it with the newest one published. */
    static String version(Context c) {
        try {
            return versionName(c);
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }

    /** The text of a message, with its photos and files ("📷 2 photos · text"); only them if there is no text. */
    static String messageText(Context context, String text, int photos, int files) {
        Context c = Lang.of(context);
        List<String> parts = new ArrayList<>();
        if (photos > 0) parts.add("📷 " + c.getResources().getQuantityString(R.plurals.notify_photos, photos, photos));
        if (files > 0) parts.add("📎 " + c.getResources().getQuantityString(R.plurals.notify_files, files, files));
        String attached = TextUtils.join(", ", parts);
        if (text == null || text.isEmpty()) return attached;
        return attached.isEmpty() ? text : attached + " · " + text;
    }

    /** Signed in (with a session the WCP has not refused) and notifications allowed for the app. */
    static boolean canRun(Context c) {
        SharedPreferences p = prefs(c);
        String cookie = p.getString(KEY_COOKIE, null);
        NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        return cookie != null && !cookie.equals(p.getString(KEY_REJECTED, null))
                && nm != null && nm.areNotificationsEnabled();
    }

    /** Starts the service if it can run. Android may refuse while the app is in the background (then the
     *  watchdog or the next opening of the app tries again). */
    static void start(Context c) {
        if (!canRun(c)) return;
        Intent intent = new Intent(c, NotifyService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(intent);
            else c.startService(intent);
        } catch (IllegalStateException | SecurityException e) {
            // not allowed right now (background start limits)
        }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, NotifyService.class));
    }

    static boolean isRunning() {
        return instance != null;
    }

    /** MainActivity comes on screen (true) or leaves it (false: what came meanwhile and is still new is posted). */
    static void setAppVisible(boolean visible) {
        appVisible = visible;
        NotifyService s = instance;
        if (!visible && s != null) s.postDeferred();
    }

    /** Wakes the service (WatchdogJob, network changes): retries at once and drops a request that hangs. */
    static void kick() {
        NotifyService s = instance;
        if (s != null) s.wake(STUCK_MS);
    }

    private void wake(long dropOlderThanMs) {
        Feed f = feed; // closing a connection may use the network: never on the main thread
        if (f != null) new Thread(() -> f.disconnect(dropOlderThanMs), "disconnect").start();
        synchronized (pauseLock) {
            wakeUp = true;
            pauseLock.notifyAll();
        }
    }

    private static void scheduleWatchdog(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(JOB_SCHEDULER_SERVICE);
        if (js == null || js.getPendingJob(WATCHDOG_JOB) != null) return;
        js.schedule(new JobInfo.Builder(WATCHDOG_JOB, new ComponentName(c, WatchdogJob.class))
                .setPeriodic(WATCHDOG_MS)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build());
    }

    private static void cancelWatchdog(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(JOB_SCHEDULER_SERVICE);
        if (js != null) js.cancel(WATCHDOG_JOB);
    }

    // ------------------------------------------------------------------ service lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        prefs = prefs(this);
        manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        feed = new Feed(HOME, agent(this).replace(")", "; notifications)"));
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gabrielepunk_77_acp:notifications");
        wakeLock.setReferenceCounted(false);
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Android ends the app if a service started with startForegroundService() does not do this in time.
        try {
            startForeground(ID_CONNECTION, connectionNotification(connected == null || connected));
        } catch (RuntimeException e) { // restarted by the system while foreground starts are not allowed
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!canRun(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        scheduleWatchdog(this);
        watchNetwork();
        if (worker == null) {
            running = true;
            worker = new Thread(this::loop, "notifications");
            worker.start();
        } else {
            wake(STUCK_MS);
        }
        return START_STICKY; // started again by the system if it has to end it
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        if (networkCallback != null) {
            try {
                ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(networkCallback);
            } catch (RuntimeException ignored) {
                // already gone
            }
            networkCallback = null;
        }
        wake(0);
        if (worker != null) worker.interrupt();
        wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }


    /** A new network (Wi-Fi <-> mobile data): the open request is on the old one, so start a new one at once. */
    private void watchNetwork() {
        if (networkCallback != null) return;
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (cm == null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network n) {
                Network previous = network;
                network = n;
                if (previous != null && !previous.equals(n)) wake(0);
                else if (previous == null) wake(STUCK_MS);
            }
        };
        try {
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException e) {
            networkCallback = null; // too many callbacks or no permission: the backoff still retries
        }
    }

    // ------------------------------------------------------------------ the connection (worker thread)

    private void loop() {
        int failures = 0;
        while (running) {
            if (!canRun(this)) {
                stopSelf();
                return;
            }
            String cookie = prefs.getString(KEY_COOKIE, null);
            if (cookie == null) continue; // signed out meanwhile: canRun() stops it
            double since = savedSince();
            Feed.Result result;
            try {
                result = feed.poll(cookie, since, since > 0);
            } catch (IOException | RuntimeException e) { // an exception left here would end the whole app
                if (!running) return;
                setConnected(false);
                pause(BACKOFF_MS[Math.min(failures++, BACKOFF_MS.length - 1)]);
                continue;
            }
            if (!running) return; // stopped meanwhile (signed out): show nothing more
            if (result.status == 401) { // signed out elsewhere, password changed or the session expired
                sessionOver(cookie);
                return;
            }
            if (result.status != 200) { // the WCP is stopped (502 from Tailscale), busy or refusing this address
                setConnected(false);
                long wait = BACKOFF_MS[Math.min(failures++, BACKOFF_MS.length - 1)];
                pause(result.status == 403 || result.status == 429 ? Math.max(wait, 60_000) : wait);
                continue;
            }
            failures = 0;
            setConnected(true);
            wakeLock.acquire(WAKE_MS); // the phone may be asleep: finish showing them first
            try {
                if (cookie.equals(prefs.getString(KEY_COOKIE, null))) { // not signed in again meanwhile
                    show(result);
                    prefs.edit().putString(KEY_SINCE, Double.toString(result.now)).apply();
                    if (result.widget != null && Widgets.save(this, result.widget)) Widgets.updateAll(this);
                }
            } catch (RuntimeException e) {
                // a notification that cannot be shown must not stop the others
            } finally {
                wakeLock.release();
            }
            if (since > 0 && !result.waited) pause(BUSY_PAUSE_MS);
        }
    }

    /** The "now" of the last answer (0: none yet, or a value that cannot be read). */
    private double savedSince() {
        try {
            return Double.parseDouble(prefs.getString(KEY_SINCE, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void pause(long ms) {
        synchronized (pauseLock) {
            long end = System.currentTimeMillis() + ms;
            while (running && !wakeUp) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                try {
                    pauseLock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            wakeUp = false;
        }
    }

    private void sessionOver(String cookie) {
        prefs.edit().putString(KEY_REJECTED, cookie).apply();
        cancelWatchdog(this);
        Widgets.setState(this, "signed_out");
        Widgets.updateAll(this);
        if (!appVisible) {
            post(CH_ACCOUNT, CH_ACCOUNT, text().getString(R.string.notify_signed_out_title),
                    text().getString(R.string.notify_signed_out_text), null, 0, null);
        }
        stopSelf();
    }

    private void setConnected(boolean now) {
        if (!running || (connected != null && connected == now)) return;
        connected = now;
        try {
            manager.notify(ID_CONNECTION, connectionNotification(now));
        } catch (RuntimeException e) {
            // only its text: keep going
        }
    }

    // ------------------------------------------------------------------ notifications

    /** This service's texts, in the language chosen in the site (see Lang). */
    private Context text() {
        return Lang.of(this);
    }

    /** The site's language changed: channel names and the permanent notification follow it. */
    static void languageChanged() {
        NotifyService s = instance;
        if (s == null) return;
        try {
            s.createChannels();
            s.manager.notify(ID_CONNECTION, s.connectionNotification(s.connected == null || s.connected));
        } catch (RuntimeException e) {
            // only texts: they follow at the next start
        }
    }

    /** Posts what is new (unless the app is on screen) and removes what was read or decided elsewhere. */
    private synchronized void show(Feed.Result r) {
        last = r;
        LinkedHashSet<String> shown = new LinkedHashSet<>(Arrays.asList(prefs.getString(KEY_SHOWN, "").split(" ")));
        shown.remove("");
        Map<String, List<Feed.Item>> messages = new LinkedHashMap<>(); // conversation tag -> its new messages
        Feed.Item serverStart = null;
        for (Feed.Item it : r.items) {
            if (!shown.add(it.key)) continue;
            if (appVisible) {
                if (it.kind.matches("message|board|request") && deferred.size() < DEFERRED_KEPT) deferred.add(it);
                continue;
            }
            switch (it.kind) {
                case "message":
                case "board":
                    String tag = "board".equals(it.kind) ? "board" : "chat:" + it.peer;
                    if (!messages.containsKey(tag)) messages.put(tag, new ArrayList<>());
                    messages.get(tag).add(it);
                    break;
                case "request":
                    showRequest(it);
                    break;
                case "decision":
                    showDecision(it);
                    break;
                case "server":
                    serverStart = it; // only the newest
                    break;
                default:
                    break;
            }
        }
        for (Map.Entry<String, List<Feed.Item>> e : messages.entrySet()) showMessages(e.getKey(), e.getValue(), r);
        if (serverStart != null) showServerStart(serverStart);
        while (shown.size() > SHOWN_KEPT) shown.remove(shown.iterator().next());
        prefs.edit().putString(KEY_SHOWN, TextUtils.join(" ", shown)).apply();
        removeHandled(r);
    }

    /** Posts the messages and requests that came while the app was on screen and are still unread / waiting. */
    private synchronized void postDeferred() {
        Feed.Result r = last;
        if (appVisible || r == null || deferred.isEmpty()) return;
        Map<String, List<Feed.Item>> messages = new LinkedHashMap<>();
        try {
            for (Feed.Item it : deferred) {
                if ("request".equals(it.kind)) {
                    if (r.requests.contains(it.id)) showRequest(it);
                    continue;
                }
                boolean board = "board".equals(it.kind);
                Integer unread = board ? Integer.valueOf(r.board) : r.chats.get(it.peer);
                if (unread == null || unread == 0) continue; // read in the page meanwhile
                String tag = board ? "board" : "chat:" + it.peer;
                if (!messages.containsKey(tag)) messages.put(tag, new ArrayList<>());
                messages.get(tag).add(it);
            }
            for (Map.Entry<String, List<Feed.Item>> e : messages.entrySet()) showMessages(e.getKey(), e.getValue(), r);
        } catch (RuntimeException e) {
            // a notification that cannot be shown must not stop the others
        } finally {
            deferred.clear();
        }
    }

    private void showMessages(String tag, List<Feed.Item> items, Feed.Result r) {
        boolean board = "board".equals(tag);
        if (!isActive(tag)) lines.remove(tag); // dismissed: start a new list
        ArrayDeque<CharSequence> list = lines.get(tag);
        if (list == null) {
            list = new ArrayDeque<>();
            lines.put(tag, list);
        }
        for (Feed.Item it : items) {
            String body = messageText(this, it.text, it.photos, it.files);
            list.addLast(board ? text().getString(R.string.notify_board_line, it.name, body) : body);
            while (list.size() > LINES_KEPT) list.removeFirst();
        }
        Feed.Item last = items.get(items.size() - 1);
        Integer unread = board ? Integer.valueOf(r.board) : r.chats.get(last.peer);
        int count = Math.max(unread == null ? 0 : unread, items.size());
        String title = board ? text().getString(R.string.notify_board_title) : last.name;
        String lastBody = messageText(this, last.text, last.photos, last.files);
        String text = board ? text().getString(R.string.notify_board_line, last.name, lastBody) : lastBody;
        String open = board ? "?board=1" : "?chat=" + last.peer;
        Notification.Builder b = builder(CH_MESSAGES, title, text, open, (long) (last.t * 1000));
        b.setCategory(Notification.CATEGORY_MESSAGE);
        if (count > 1 && list.size() > 1) {
            Notification.InboxStyle style = new Notification.InboxStyle();
            for (CharSequence line : list) style.addLine(line);
            style.setSummaryText(text().getResources().getQuantityString(R.plurals.notify_unread, count, count));
            b.setStyle(style).setNumber(count);
        } else {
            b.setStyle(new Notification.BigTextStyle().bigText(text));
        }
        manager.notify(tag, ID_ITEM, b.build());
    }

    private void showRequest(Feed.Item it) {
        String text;
        if ("rename".equals(it.what)) {
            text = text().getString(R.string.notify_request_rename, it.name, it.newName);
        } else if ("command".equals(it.what)) {
            text = text().getString(R.string.notify_request_command, it.name, "/" + (it.command != null ? it.command : ""));
        } else {
            text = text().getResources().getQuantityString(R.plurals.notify_request_rights, it.count, it.name, it.count);
        }
        post(CH_REQUESTS, "request:" + it.id, text().getString(R.string.notify_request_title), text, "#/requests",
                it.t, null);
    }

    private void showDecision(Feed.Item it) {
        boolean approved = "approved".equals(it.state);
        String title = text().getString(approved ? R.string.notify_approved_title : R.string.notify_rejected_title);
        String text = text().getString("rename".equals(it.what) ? R.string.notify_decision_rename
                : "command".equals(it.what) ? R.string.notify_decision_command : R.string.notify_decision_rights);
        String by = it.byName != null ? text().getString(R.string.notify_decided_by, it.byName) : null;
        post(CH_REQUESTS, "decision:" + it.id, title, text, "#/profile", it.t, by);
    }

    private void showServerStart(Feed.Item it) {
        String text = it.by != null ? text().getString(R.string.notify_server_by, it.by) : text().getString(R.string.notify_server_text);
        post(CH_SERVER, "server", text().getString(R.string.notify_server_title), text, "#/dashboard", it.t, null);
    }

    /** Removes notifications of messages read and requests decided meanwhile (on any device). */
    private void removeHandled(Feed.Result r) {
        for (StatusBarNotification n : manager.getActiveNotifications()) {
            String tag = n.getTag();
            if (tag == null || n.getId() != ID_ITEM) continue;
            boolean done = false;
            if (tag.startsWith("chat:")) {
                Integer unread = r.chats.get(tag.substring(5));
                done = unread == null || unread == 0;
            } else if (tag.equals("board")) {
                done = r.board == 0;
            } else if (tag.startsWith("request:")) {
                try {
                    done = !r.requests.contains(Long.parseLong(tag.substring(8)));
                } catch (NumberFormatException e) {
                    done = true;
                }
            }
            if (done) {
                manager.cancel(tag, ID_ITEM);
                lines.remove(tag);
            }
        }
    }

    private boolean isActive(String tag) {
        for (StatusBarNotification n : manager.getActiveNotifications()) {
            if (n.getId() == ID_ITEM && tag.equals(n.getTag())) return true;
        }
        return false;
    }

    private void post(String channel, String tag, String title, String text, String open, double t, String subText) {
        Notification.Builder b = builder(channel, title, text, open, t > 0 ? (long) (t * 1000) : System.currentTimeMillis());
        b.setStyle(new Notification.BigTextStyle().bigText(text));
        if (subText != null) b.setSubText(subText);
        manager.notify(tag, ID_ITEM, b.build());
    }

    /** A notification that opens the app (on `open`, see MainActivity) when tapped. */
    private Notification.Builder builder(String channel, String title, String text, String open, long when) {
        Notification.Builder b = newBuilder(channel)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(text)
                .setWhen(when)
                .setShowWhen(true)
                .setAutoCancel(true)
                .setContentIntent(openApp(open));
        if (Build.VERSION.SDK_INT < 26) setLegacyPriority(b, true);
        return b;
    }

    /** The permanent notification: just the app's name (in its header); expanded, what it is doing. */
    private Notification connectionNotification(boolean ok) {
        Notification.Builder b = newBuilder(CH_CONNECTION)
                .setSmallIcon(R.drawable.ic_notify)
                .setStyle(new Notification.BigTextStyle()
                        .bigText(text().getString(ok ? R.string.notify_connection_ok : R.string.notify_connection_retry)))
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(openApp(null));
        if (Build.VERSION.SDK_INT < 26) setLegacyPriority(b, false);
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED);
        return b.build();
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder newBuilder(String channel) {
        return Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, channel) : new Notification.Builder(this);
    }

    /** Android 7 (no channels): high for what is new, minimum for the permanent notification. */
    @SuppressWarnings("deprecation")
    private static void setLegacyPriority(Notification.Builder b, boolean high) {
        b.setPriority(high ? Notification.PRIORITY_HIGH : Notification.PRIORITY_MIN);
    }

    private PendingIntent openApp(String open) {
        Intent intent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (open != null) intent.putExtra(EXTRA_OPEN, open);
        int code = open == null ? 0 : open.hashCode();
        return PendingIntent.getActivity(this, code, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Android 8+: one channel per kind, so each can be turned off or made silent in the system settings. */
    private void createChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        channel(CH_MESSAGES, R.string.channel_messages, R.string.channel_messages_text, NotificationManager.IMPORTANCE_HIGH);
        channel(CH_REQUESTS, R.string.channel_requests, R.string.channel_requests_text, NotificationManager.IMPORTANCE_DEFAULT);
        channel(CH_SERVER, R.string.channel_server, R.string.channel_server_text, NotificationManager.IMPORTANCE_DEFAULT);
        channel(CH_ACCOUNT, R.string.channel_account, R.string.channel_account_text, NotificationManager.IMPORTANCE_DEFAULT);
        channel(CH_CONNECTION, R.string.channel_connection, R.string.channel_connection_text, NotificationManager.IMPORTANCE_MIN);
    }

    private void channel(String id, int name, int description, int importance) {
        NotificationChannel ch = new NotificationChannel(id, text().getString(name), importance);
        ch.setDescription(text().getString(description));
        if (importance == NotificationManager.IMPORTANCE_MIN) ch.setShowBadge(false);
        manager.createNotificationChannel(ch);
    }
}
