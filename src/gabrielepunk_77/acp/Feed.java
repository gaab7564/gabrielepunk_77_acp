/*
 * The connection of the notifications to Gabrielepunk 77 WCP: one request to /api/notifications, which the WCP
 * holds open until there is something new (or about 50 seconds pass), signed in with the app's session cookie.
 *
 * Plain Java (java.net and org.json only), so it can also be tested outside Android.
 */
package gabrielepunk_77.acp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class Feed {

    private static final int CONNECT_TIMEOUT_MS = 20_000;
    private static final int READ_TIMEOUT_MS = 80_000;   // the WCP answers within ~50 s
    private static final int MAX_BODY = 1024 * 1024;

    /** Something to notify (see notifications() in the WCP's app.py). Missing values are null / 0. */
    static final class Item {
        String kind;     // message, board, request, decision, server
        String key;      // unique: the app never shows the same item twice
        String peer;     // message, board: account key of the sender
        String name;     // message, board: sender's name; request: who asks
        String text;     // message, board
        String what;     // request, decision: "rights", "rename" or "command"
        String newName;  // request (rename): the name asked for
        String command;  // request (command): the command to send to the Minecraft server
        String state;    // decision: "approved" or "rejected"
        String byName;   // decision: who decided
        String by;       // server: WCP user who started it (null: started from the computer)
        long id;         // request, decision
        int count;       // request (rights): how many permissions
        int photos;      // message, board: attached photos
        int files;       // message, board: attached files (not photos)
        double t;        // when it happened (WCP time, seconds)
    }

    /** An answer: status is the HTTP status; the other fields are set only when it is 200. */
    static final class Result {
        int status;
        double now;                                  // "since" of the next request
        boolean waited;                              // false: the WCP answered at once (busy or first request)
        final List<Item> items = new ArrayList<>();
        final Map<String, Integer> chats = new HashMap<>(); // unread messages per sender key
        int board;                                   // unread announcements
        final Set<Long> requests = new HashSet<>();  // requests the user can decide now
        String widget;                               // {"server", "unread", "can"} for the widgets (JSON), or null
    }

    private final String endpoint;
    private final String agent;
    private volatile HttpURLConnection current;
    private volatile long openedAt;

    /** base: the WCP's address ending with "/", agent: the User-Agent header. */
    Feed(String base, String agent) {
        this.endpoint = base + "api/notifications";
        this.agent = agent;
    }

    /** One request. since: "now" of the previous answer (0: first request); wait: let the WCP hold it. */
    Result poll(String cookie, double since, boolean wait) throws IOException {
        String query = since > 0 ? String.format(Locale.ROOT, "?since=%.6f%s", since, wait ? "&wait=1" : "") : "";
        HttpURLConnection c = (HttpURLConnection) new URL(endpoint + query).openConnection();
        current = c;
        openedAt = System.currentTimeMillis();
        try {
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Cookie", cookie);
            c.setRequestProperty("User-Agent", agent);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("X-Requested-With", "panel");
            Result result = new Result();
            result.status = c.getResponseCode();
            if (result.status != 200) {
                drain(c.getErrorStream());
                return result;
            }
            String body;
            try (InputStream in = c.getInputStream()) {
                body = read(in);
            }
            try {
                parse(new JSONObject(body), result);
            } catch (JSONException e) {
                throw new IOException("unexpected answer", e);
            }
            return result;
        } finally {
            current = null;
        }
    }

    /** Ends the open request (if it has been open for at least minAgeMs): poll() then fails at once. */
    void disconnect(long minAgeMs) {
        HttpURLConnection c = current;
        if (c != null && System.currentTimeMillis() - openedAt >= minAgeMs) c.disconnect();
    }

    private static void parse(JSONObject json, Result r) throws JSONException {
        r.now = json.getDouble("now");
        r.waited = json.optBoolean("waited", false);
        r.board = json.optInt("board", 0);
        JSONObject chats = json.optJSONObject("chats");
        if (chats != null) {
            JSONArray names = chats.names();
            for (int i = 0; names != null && i < names.length(); i++) {
                String peer = names.getString(i);
                r.chats.put(peer, chats.getInt(peer));
            }
        }
        JSONObject widget = new JSONObject();
        for (String key : new String[] {"server", "unread", "can"}) {
            if (json.has(key)) widget.put(key, json.get(key));
        }
        r.widget = widget.length() > 0 ? widget.toString() : null;
        JSONArray requests = json.optJSONArray("requests");
        for (int i = 0; requests != null && i < requests.length(); i++) r.requests.add(requests.getLong(i));
        JSONArray items = json.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject o = items.getJSONObject(i);
            Item it = new Item();
            it.kind = text(o, "kind");
            it.key = text(o, "key");
            if (it.kind == null || it.key == null) continue;
            it.peer = text(o, "peer");
            it.name = text(o, "name");
            it.text = text(o, "text");
            it.what = text(o, "what");
            it.newName = text(o, "new_name");
            it.command = text(o, "command");
            it.state = text(o, "state");
            it.byName = text(o, "by_name");
            it.by = text(o, "by");
            it.id = o.optLong("id", 0);
            it.count = o.optInt("count", 0);
            it.photos = o.optInt("photos", 0);
            it.files = o.optInt("files", 0);
            it.t = o.optDouble("t", 0);
            r.items.add(it);
        }
    }

    /** A string value, or null when missing or JSON null (Android's optString would give "null"). */
    private static String text(JSONObject o, String key) {
        return o.isNull(key) ? null : o.optString(key, null);
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            if (out.size() > MAX_BODY) throw new IOException("answer too large");
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Reads an error answer to the end, so the connection can be used again. */
    private static void drain(InputStream in) {
        if (in == null) return;
        try (InputStream s = in) {
            byte[] buffer = new byte[4096];
            while (s.read(buffer) > 0) {
                // discard
            }
        } catch (IOException ignored) {
            // nothing to do
        }
    }
}
