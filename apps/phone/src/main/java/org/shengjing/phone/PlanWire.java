package org.shengjing.phone;

import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.net.CookieHandler;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.VisitIntent.Mode;

/** One foreground, consented draft. No global cookie jar, raw exceptions, retries or redirects. */
class PlanWire {
    static final class Reply {
        final String source, status;
        final List<Item> items;
        Reply(String source, String status, List<Item> items) {
            this.source = source;
            this.status = status;
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }
    }

    private static final int LIMIT = 4096;
    private static final Pattern SENSITIVE = Pattern.compile(
            "@|://|https?:|www\\.|[a-z0-9-]\\.(?:com|org|net|cn|io|top)(?![a-z0-9])|(?:sk-|sj_)[a-z0-9_-]{12}");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\p{Nd}{7}");
    private final AtomicBoolean started = new AtomicBoolean();
    private final PhonePair pair;
    private volatile boolean cancelled;
    private volatile HttpsURLConnection current;

    PlanWire() { this(null); }
    PlanWire(PhonePair pair) { this.pair=pair; }

    static boolean validEndpoint(String origin) {
        if (origin == null || origin.length() > 270
                || !origin.matches("https://[A-Za-z0-9.-]+(:[1-9][0-9]{0,4})?")) return false;
        try {
            URI u = URI.create(origin);
            String host = u.getHost();
            return host != null && host.length() <= 253 && !host.endsWith(".")
                    && u.getPort() <= 65535;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean validToken(String code) {
        return code != null && code.matches("[A-Za-z0-9_-]{16,64}")
                && !code.regionMatches(true, 0, "sk-", 0, 3);
    }

    // A conservative preflight, not a guarantee that the sentence is anonymous.
    static boolean validText(String text) {
        if (text == null || text.isEmpty() || text.codePointCount(0, text.length()) > 160) return false;
        boolean visible = false;
        for (int i=0; i<text.length();) {
            int cp = text.codePointAt(i);
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) return false;
            if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) visible = true;
            i += Character.charCount(cp);
        }
        String s = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return visible && !SENSITIVE.matcher(s).find()
                && !LONG_DIGITS.matcher(s.replaceAll("[\\s\\p{Z}+().-]", "")).find();
    }

    void cancel() {
        cancelled = true;
        HttpsURLConnection c = current;
        if (c != null) c.disconnect();
    }

    HttpsURLConnection open(URL url) throws IOException {
        if (CookieHandler.getDefault() != null) throw invalid();
        return (HttpsURLConnection) (pair==null ? url.openConnection() : url.openConnection(Proxy.NO_PROXY));
    }

    private static IOException invalid() {
        return new IOException("Plan unavailable");
    }

    private void check() throws IOException {
        if (cancelled || Thread.currentThread().isInterrupted() ||
                (pair!=null && (!PhonePair.enabled() || !pair.validNow()))) throw invalid();
    }

    Reply request(String endpoint, String token, String text, List<Goal> active, String scene)
            throws IOException {
        if (!started.compareAndSet(false, true)) throw invalid();
        try {
            check();
            if (!validEndpoint(endpoint) || !validToken(token) || !validText(text)
                    || (pair!=null && (!pair.origin.equals(endpoint) || !pair.token.equals(token)))
                    || text.contains(token) || active == null || active.size() > 2
                    || scene == null || !scene.matches("NONE|DOOR|CLOCK|BOTH|UNCERTAIN")) throw invalid();
            EnumSet<Goal> goals = EnumSet.noneOf(Goal.class);
            byte[] body = encode(text, active, scene, goals);
            check();
            HttpsURLConnection c = open(new URL(endpoint + "/v1/plan"));
            current = c;
            check();
            if (pair!=null) pair.configure(c);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setAllowUserInteraction(false);
            c.setConnectTimeout(2500);
            c.setReadTimeout(11000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Cache-Control", "no-store");
            c.setRequestProperty("Authorization", "Bearer " + token);
            check();
            try (OutputStream out = c.getOutputStream()) {
                check();
                out.write(body);
            }
            check();
            if (c.getResponseCode() != 200 || c.getContentLengthLong() > LIMIT) throw invalid();
            String type = c.getContentType(), enc = c.getContentEncoding();
            if (type == null || !type.matches("(?i)application/json(\\s*;\\s*charset=(utf-8|\"utf-8\"))?")
                    || (enc != null && !"identity".equalsIgnoreCase(enc))) throw invalid();
            Reply result;
            try (InputStream in = c.getInputStream()) {
                result = decode(read(in), goals);
            }
            check();
            if (pair!=null && !("live".equals(pair.mode) ? "deepseek" : "mock").equals(result.source))
                throw invalid();
            return result;
        } catch (IOException | RuntimeException rejected) {
            // Transport details, captured URLs and untrusted JSON must not escape to UI/logs.
            throw invalid();
        } finally {
            HttpsURLConnection c = current;
            current = null;
            if (c != null) c.disconnect();
        }
    }

    private static byte[] encode(String text, List<Goal> active, String scene, EnumSet<Goal> goals)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JsonWriter json = new JsonWriter(new OutputStreamWriter(bytes, StandardCharsets.UTF_8))) {
            json.beginObject().name("text").value(text).name("active").beginArray();
            for (Goal g : active) {
                add(goals, g);
                json.value(g.name());
            }
            json.endArray().name("scene").value(scene).endObject();
        }
        if (bytes.size() > LIMIT) throw invalid();
        return bytes.toByteArray();
    }

    private String read(InputStream in) throws IOException {
        byte[] bytes = new byte[LIMIT+1];
        int size = 0;
        for (;;) {
            check();
            int n = in.read(bytes, size, bytes.length-size);
            if (n < 0) break;
            if (n == 0 || (size += n) > LIMIT) throw invalid();
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, size)).toString();
    }

    private static void add(EnumSet<Goal> goals, Goal g) throws IOException {
        if (g == null || !goals.add(g) || goals.size() > 3
                || (goals.contains(Goal.VISIT) && goals.size() > (goals.contains(Goal.CLOCK) ? 2 : 1)))
            throw invalid();
    }

    private static String string(JsonReader json) throws IOException {
        if (json.peek() != JsonToken.STRING) throw invalid();
        return json.nextString();
    }

    private static Item item(JsonReader json) throws IOException {
        Goal goal = null;
        Mode mode = null;
        int minutes = -1;
        json.beginObject();
        while (json.hasNext()) {
            String key = json.nextName();
            if ("goal".equals(key) && goal == null) goal = Goal.valueOf(string(json));
            else if ("mode".equals(key) && mode == null) mode = Mode.valueOf(string(json));
            else if ("minutes".equals(key) && minutes < 0 && json.peek() == JsonToken.NUMBER) {
                String n = json.nextString();
                if (!n.matches("0|[1-9][0-9]{0,2}")) throw invalid();
                minutes = Integer.parseInt(n);
            } else throw invalid();
        }
        json.endObject();
        if (goal == null || mode == null || minutes < 0 || minutes > 120) throw invalid();
        return new Item(goal, minutes == 0 ? 30 : minutes, minutes != 0, mode);
    }

    private static Reply decode(String body, EnumSet<Goal> goals) throws IOException {
        try (JsonReader json = new JsonReader(new StringReader(body))) {
            String source = null, status = null;
            List<Item> items = null;
            json.beginObject();
            while (json.hasNext()) {
                String key = json.nextName();
                if ("source".equals(key) && source == null) source = string(json);
                else if ("status".equals(key) && status == null) status = string(json);
                else if ("items".equals(key) && items == null) {
                    items = new ArrayList<>();
                    json.beginArray();
                    while (json.hasNext()) {
                        Item i = item(json);
                        add(goals, i.goal);
                        items.add(i);
                    }
                    json.endArray();
                } else throw invalid();
            }
            json.endObject();
            if (json.peek() != JsonToken.END_DOCUMENT || items == null
                    || !("deepseek".equals(source) || "mock".equals(source))
                    || !(items.isEmpty() ? "CLARIFY".equals(status) || "UNSUPPORTED".equals(status)
                                         : "PLAN".equals(status))) throw invalid();
            return new Reply(source, status, items);
        }
    }
}
