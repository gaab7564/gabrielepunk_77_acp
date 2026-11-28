/*
 * The actions of the home screen widgets on Gabrielepunk 77 WCP (start/stop/restart, quick actions), signed in with
 * the app's session cookie: like the page, it first asks /api/me for the session's CSRF token, then posts.
 *
 * Plain Java (java.net and org.json only), so it can also be tested outside Android.
 */
package gabrielepunk_77.acp;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class PanelApi {

    private static final int TIMEOUT_MS = 15_000;
    private static final int MAX_BODY = 256 * 1024;

    /** The result of an action: status 0 = the WCP could not be reached; error = its error code, or null. */
    static final class Answer {
        int status;
        String error;

        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private final String base;
    private final String agent;

    /** base: the WCP's address ending with "/", agent: the User-Agent header. */
    PanelApi(String base, String agent) {
        this.base = base;
        this.agent = agent;
    }

    /** POST of a JSON body (may be null) to path (e.g. "api/server/start"). Never throws: see Answer. */
    Answer post(String cookie, String path, JSONObject body) {
        Answer answer = new Answer();
        try {
            HttpURLConnection me = open(cookie, "api/me");
            answer.status = me.getResponseCode();
            String meBody = read(me);
            if (answer.status != 200) {
                answer.error = errorOf(meBody);
                return answer;
            }
            String csrf = new JSONObject(meBody).getString("csrf");
            HttpURLConnection c = open(cookie, path);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("X-CSRF-Token", csrf);
            byte[] data = (body == null ? "{}" : body.toString()).getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(data);
            }
            answer.status = c.getResponseCode();
            String text = read(c);
            if (!answer.ok()) answer.error = errorOf(text);
        } catch (IOException | JSONException e) {
            answer.status = 0;
            answer.error = "network";
        }
        return answer;
    }

    private HttpURLConnection open(String cookie, String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Cookie", cookie);
        c.setRequestProperty("User-Agent", agent);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("X-Requested-With", "panel");
        return c;
    }

    /** The body of an answer (error answers too), or "" if there is none. */
    private static String read(HttpURLConnection c) throws IOException {
        InputStream stream = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream();
        if (stream == null) return "";
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_BODY) throw new IOException("answer too large");
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String errorOf(String body) {
        try {
            String code = new JSONObject(body).optString("error", "");
            return code.isEmpty() ? "unknown" : code;
        } catch (JSONException e) {
            return "unknown";
        }
    }
}
