/*
 * Saves WCP downloads where the user chose in the system file manager ("save as": MainActivity asks for the place and
 * the name first), signed in with the app's session. A foreground service, so big files (backups) keep downloading
 * when the app is closed: a notification shows the progress (with Cancel), then "saved" (tap to open the file) or
 * the error. Downloads run one at a time, in the order they were asked for.
 */
package gabrielepunk_77.acp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

public final class DownloadService extends Service {

    private static final String ACTION_CANCEL = "gabrielepunk_77.acp.download.CANCEL";
    private static final String EXTRA_URL = "url";
    private static final String EXTRA_COOKIE = "cookie";
    private static final String EXTRA_AGENT = "agent";
    private static final String EXTRA_NAME = "name";
    private static final String EXTRA_TYPE = "type";
    private static final String CHANNEL = "downloads";
    private static final int ID_PROGRESS = 100;
    private static final int TIMEOUT_MS = 30_000;
    private static final long PROGRESS_EVERY_MS = 700;

    private static final AtomicInteger resultIds = new AtomicInteger(200);

    /** A failure explained to the user (its message is shown as it is). */
    private static final class Failure extends IOException {
        private static final long serialVersionUID = 1L;

        Failure(String message) {
            super(message);
        }
    }

    /** One download: from the WCP's url to the document the user created. */
    private static final class Job {
        String url, cookie, agent, name, type;
        Uri target;
    }

    private final LinkedBlockingQueue<Job> queue = new LinkedBlockingQueue<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private NotificationManager manager;
    private Thread worker;      // guarded by "this"
    private int lastStartId;    // guarded by "this"
    private volatile HttpURLConnection connection;
    private volatile boolean cancelled;

    /** Starts saving url into target (a document of ACTION_CREATE_DOCUMENT, with write permission kept). */
    static void start(Context c, String url, String cookie, String agent, Uri target, String name, String type) {
        Intent intent = new Intent(c, DownloadService.class).setData(target)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_COOKIE, cookie).putExtra(EXTRA_AGENT, agent)
                .putExtra(EXTRA_NAME, name).putExtra(EXTRA_TYPE, type);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(intent);
        else c.startService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, Lang.of(this).getString(R.string.channel_downloads),
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(Lang.of(this).getString(R.string.channel_downloads_text));
            manager.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(ID_PROGRESS, progress(intent != null ? intent.getStringExtra(EXTRA_NAME) : "", 0, 0));
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            cancel();
        } else if (intent != null && intent.getData() != null && intent.getStringExtra(EXTRA_URL) != null) {
            Job job = new Job();
            job.url = intent.getStringExtra(EXTRA_URL);
            job.cookie = intent.getStringExtra(EXTRA_COOKIE);
            job.agent = intent.getStringExtra(EXTRA_AGENT);
            job.name = intent.getStringExtra(EXTRA_NAME);
            job.type = intent.getStringExtra(EXTRA_TYPE);
            job.target = intent.getData();
            job.name = displayName(job.target, job.name); // the name chosen in the save dialog
            queue.add(job);
        }
        synchronized (this) {
            lastStartId = startId;
            if (worker == null) {
                worker = new Thread(this::loop, "downloads");
                worker.start();
            }
        }
        return START_NOT_STICKY; // a download cut by the system is not started again by itself
    }

    /** Android 15+: a data transfer service may run 6 hours a day at most. */
    @Override
    public void onTimeout(int startId, int type) {
        queue.clear();
        cancel();
    }

    private void cancel() {
        cancelled = true;
        HttpURLConnection c = connection;
        if (c != null) new Thread(c::disconnect, "cancel").start(); // never network on the main thread
    }

    /** The name the user gave the file in the save dialog (the suggested one if it cannot be read). */
    private String displayName(Uri target, String fallback) {
        try (Cursor c = getContentResolver().query(target, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException ignored) {
            // provider without names
        }
        return fallback;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void loop() {
        while (true) {
            Job job;
            synchronized (this) {
                job = queue.poll();
                if (job == null) {
                    worker = null;
                    break;
                }
            }
            cancelled = false;
            save(job);
        }
        // On the main thread, like onStartCommand: a download asked for meanwhile keeps the service going.
        main.post(() -> {
            synchronized (this) {
                if (worker != null) return;
            }
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(lastStartIdNow());
        });
    }

    private synchronized int lastStartIdNow() {
        return lastStartId;
    }

    private void save(Job job) {
        ContentResolver resolver = getContentResolver();
        String error = null;
        boolean answered = false; // the WCP answered (a later failure is not a network one)
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(job.url).openConnection();
            connection = c;
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(false);
            if (job.cookie != null) c.setRequestProperty("Cookie", job.cookie);
            if (job.agent != null) c.setRequestProperty("User-Agent", job.agent);
            int status = c.getResponseCode();
            answered = true;
            if (status != 200) {
                throw new Failure(status == 401 ? Lang.of(this).getString(R.string.widget_err_session)
                        : status == 403 || status == 404 ? Lang.of(this).getString(R.string.widget_err_forbidden)
                        : Lang.of(this).getString(R.string.widget_err_other, "HTTP " + status));
            }
            long total = c.getContentLengthLong();
            long done = 0, shown = 0;
            byte[] buffer = new byte[64 * 1024];
            try (InputStream in = c.getInputStream(); OutputStream out = resolver.openOutputStream(job.target, "wt")) {
                if (out == null) throw new IOException("no output stream");
                int n;
                while ((n = in.read(buffer)) > 0) {
                    if (cancelled) throw new IOException("cancelled");
                    out.write(buffer, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (now - shown >= PROGRESS_EVERY_MS) {
                        shown = now;
                        manager.notify(ID_PROGRESS, progress(job.name, done, total));
                    }
                }
            }
            if (cancelled) throw new IOException("cancelled");
            if (total >= 0 && done != total) throw new IOException("incomplete");
        } catch (IOException | RuntimeException e) {
            error = e instanceof Failure ? e.getMessage() : !answered ? Lang.of(this).getString(R.string.widget_err_network)
                    : Lang.of(this).getString(R.string.widget_err_other, String.valueOf(e.getMessage()));
            try {
                DocumentsContract.deleteDocument(resolver, job.target); // no half-written file left
            } catch (Exception ignored) {
                // already gone, or the provider cannot delete
            }
            try { // the file is gone: its permission is no longer needed
                resolver.releasePersistableUriPermission(job.target, Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (RuntimeException ignored) {
                // it was not kept
            }
        } finally {
            connection = null;
        }
        // A saved file keeps its permission, so "tap to open" works later (Android drops the oldest by itself).
        if (cancelled) return;
        boolean ok = error == null;
        Notification.Builder b = builder()
                .setSmallIcon(ok ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_error)
                .setContentTitle(getString(ok ? R.string.download_done : R.string.download_error, job.name))
                .setContentText(ok ? Lang.of(this).getString(R.string.download_done_text) : error)
                .setAutoCancel(true);
        if (ok) {
            Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(job.target, job.type)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            b.setContentIntent(PendingIntent.getActivity(this, job.target.hashCode(), view,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }
        manager.notify(resultIds.incrementAndGet(), b.build());
    }

    private Notification progress(String name, long done, long total) {
        Intent cancel = new Intent(this, DownloadService.class).setAction(ACTION_CANCEL);
        PendingIntent cancelIntent = PendingIntent.getService(this, 1, cancel,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        int percent = total > 0 ? (int) (done * 100 / total) : 0;
        return builder()
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(Lang.of(this).getString(R.string.download_progress, name == null ? "" : name))
                .setProgress(100, percent, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, Lang.of(this).getString(R.string.download_cancel), cancelIntent).build())
                .build();
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder builder() {
        return Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
    }
}
