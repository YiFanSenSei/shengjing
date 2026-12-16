package org.shengjing.phone;

import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import android.os.SystemClock;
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
import org.shengjing.core.PlanReview;
import org.shengjing.core.TaskFollowUp;
import org.shengjing.core.VisitIntent.Mode;

/** One check OR one consented draft. No global cookie jar, raw exceptions, retries or redirects. */
class PlanWire {
    static final class Access {
        final String source;
        final int remaining, expiresIn;
        Access(String source, int remaining, int expiresIn) {
            this.source=source;
            this.remaining=remaining;
            this.expiresIn=expiresIn;
        }
    }

    enum Failure { UNKNOWN, CODE, EXPIRED, VERSION, LIMIT, BUSY, TIMEOUT, MODE }
    private Failure failure=Failure.UNKNOWN;
    Failure failure() { return failure; }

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
                && !code.regionMatches(true, 0, "sk-", 0, 3)
                && !code.regionMatches(true, 0, "sj_d_", 0, 5);
    }

    static String invitationMode(String code) {
        PlanProvider provider=PlanProvider.invited(code);
        return provider==null ? null : provider.source;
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
        return visible && !TaskFollowUp.isChange(s.replaceAll("[\\p{Z}\\s]","")) && !SENSITIVE.matcher(s).find()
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

    private void checkSource(String expected, String actual) throws IOException {
        if (expected==null || !expected.equals(actual)) {
            failure=Failure.MODE;
            throw invalid();
        }
    }

    // This method deliberately has no access to the review, sentence, or device context.
    Access access(String endpoint, String token) throws IOException {
        if (!started.compareAndSet(false,true)) throw invalid();
        try {
            if (pair!=null || !validEndpoint(endpoint) || invitationMode(token)==null) throw invalid();
            String body=post(endpoint,token,"/v1/access",new byte[]{'{','}'});
            String source=null;
            int remaining=-1, expires=-1;
            try (JsonReader json=new JsonReader(new StringReader(body))) {
                json.beginObject();
                while (json.hasNext()) {
                    String key=json.nextName();
                    if ("source".equals(key) && source==null) source=string(json);
                    else if ("remaining".equals(key) && remaining<0) remaining=integer(json,10_000);
                    else if ("expiresIn".equals(key) && expires<0) expires=integer(json,604_800);
                    else throw invalid();
                }
                json.endObject();
                if (json.peek()!=JsonToken.END_DOCUMENT || source==null || remaining<0 || expires<0)
                    throw invalid();
            }
            checkSource(invitationMode(token),source);
            check();
            return new Access(source,remaining,expires);
        } catch (IOException | RuntimeException rejected) {
            throw invalid();
        }
    }

    private static int integer(JsonReader json,int max) throws IOException {
        if (json.peek()!=JsonToken.NUMBER) throw invalid();
        String s=json.nextString();
        if (!s.matches("0|[1-9][0-9]{0,5}")) throw invalid();
        int n=Integer.parseInt(s);
        if (n>max) throw invalid();
        return n;
    }

    Reply request(String endpoint, String token, String text, List<Goal> active, String scene)
            throws IOException {
        if (!started.compareAndSet(false, true)) throw invalid();
        try {
            check();
            if (!validEndpoint(endpoint) || !validToken(token) || !validText(text)
                    || (pair==null ? invitationMode(token)==null :
                            !pair.origin.equals(endpoint) || !pair.token.equals(token))
                    || text.contains(token) || active == null || active.size() > 2
                    || scene == null || !scene.matches("NONE|DOOR|CLOCK|BOTH|UNCERTAIN")) throw invalid();
            EnumSet<Goal> goals = EnumSet.noneOf(Goal.class);
            byte[] body = encode(text, active, scene, goals);
            Reply result=decode(post(endpoint,token,"/v1/plan",body),goals);
            check();
            checkSource(pair==null ? invitationMode(token) : pair.expectedSource(),result.source);
            return result;
        } catch (IOException | RuntimeException rejected) {
            // Never propagate transport details, URLs, or untrusted JSON.
            throw invalid();
        }
    }

    // A single consent covers both requests to the same installed origin. The temporary
    // capability never leaves this worker, the invitation parser, UI and disk never see it.
    Reply direct(AppFiling filing,String text,List<Goal> active,String scene) throws IOException {
        if (!started.compareAndSet(false,true)) throw invalid();
        try {
            check();
            if (pair!=null || filing==null || !filing.direct() || !validText(text) ||
                    !PlanReview.issue(text).isEmpty() || active==null || active.size()>2 ||
                    scene==null || !scene.matches("NONE|DOOR|CLOCK|BOTH|UNCERTAIN")) throw invalid();
            String origin=filing.teamOrigin();
            EnumSet<Goal> goals=EnumSet.noneOf(Goal.class);
            byte[] body=encode(text,active,scene,goals);
            long startedAt=SystemClock.elapsedRealtime();
            String token=oneTimeAccess(origin);
            check();
            if (SystemClock.elapsedRealtime()-startedAt>=120_000) {
                failure=Failure.EXPIRED;
                throw invalid();
            }
            Reply reply=decode(post(origin,token,"/v1/plan",body),goals);
            check();
            checkSource(PlanProvider.DEEPSEEK.source,reply.source);
            return reply;
        } catch (IOException | RuntimeException rejected) {
            throw invalid();
        }
    }

    private String oneTimeAccess(String origin) throws IOException {
        String body=post(origin,null,"/v1/access",new byte[]{'{','}'});
        String source=null,token=null;
        int expires=-1,remaining=-1;
        try (JsonReader json=new JsonReader(new StringReader(body))) {
            json.beginObject();
            while (json.hasNext()) {
                String key=json.nextName();
                if ("source".equals(key) && source==null) source=string(json);
                else if ("token".equals(key) && token==null) token=string(json);
                else if ("expiresIn".equals(key) && expires<0) expires=integer(json,120);
                else if ("remaining".equals(key) && remaining<0) remaining=integer(json,1);
                else throw invalid();
            }
            json.endObject();
            if (json.peek()!=JsonToken.END_DOCUMENT || token==null ||
                    !token.matches("sj_d_[A-Za-z0-9_-]{32}") || expires!=120 || remaining!=1)
                throw invalid();
        }
        checkSource(PlanProvider.DEEPSEEK.source,source);
        return token;
    }

    private String post(String endpoint,String token,String path,byte[] body) throws IOException {
        try {
            check();
            HttpsURLConnection c = open(new URL(endpoint + path));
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
            if (token!=null) c.setRequestProperty("Authorization", "Bearer " + token);
            check();
            try (OutputStream out = c.getOutputStream()) {
                check();
                out.write(body);
            }
            check();
            int status=c.getResponseCode();
            if (status!=200) {
                failure=switch (status) {
                    case 401 -> Failure.CODE;
                    case 403 -> Failure.EXPIRED;
                    case 404 -> Failure.VERSION;
                    case 429 -> Failure.LIMIT;
                    case 503 -> Failure.BUSY;
                    case 504 -> Failure.TIMEOUT;
                    default -> Failure.UNKNOWN;
                };
                throw invalid();
            }
            if (c.getContentLengthLong() > LIMIT) throw invalid();
            String type = c.getContentType(), enc = c.getContentEncoding();
            if (type == null || !type.matches("(?i)application/json(\\s*;\\s*charset=(utf-8|\"utf-8\"))?")
                    || (enc != null && !"identity".equalsIgnoreCase(enc))) throw invalid();
            try (InputStream in = c.getInputStream()) {
                return read(in);
            }
        } catch (java.net.SocketTimeoutException slow) {
            failure=Failure.TIMEOUT;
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
            else if ("minutes".equals(key) && minutes < 0) minutes=integer(json,120);
            else throw invalid();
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
                    || PlanProvider.reported(source)==null
                    || !(items.isEmpty() ? "CLARIFY".equals(status) || "UNSUPPORTED".equals(status)
                                         : "PLAN".equals(status))) throw invalid();
            return new Reply(source, status, items);
        }
    }
}
