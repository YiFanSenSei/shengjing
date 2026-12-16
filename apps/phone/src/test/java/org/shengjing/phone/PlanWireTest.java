package org.shengjing.phone;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class PlanWireTest {
    private static final String HOST = "https://relay.example.invalid:9443";
    private static final String CODE = "sj_l_"+"b".repeat(32);
    private static final String QUERY = "我先去洗个澡，帮我留意一下“家人”";
    private static final List<Goal> EMPTY = Collections.emptyList();
    private static final String FAMILY = "{\"goal\":\"FAMILY\",\"minutes\":0,\"mode\":\"AUTO\"}";
    private static final String BELL = "{\"mode\":\"AUTO\",\"minutes\":120,\"goal\":\"CLOCK\"}";
    private static final String BODY = plan(FAMILY);
    private static final String MOCK="sj_m_"+"a".repeat(32), CAMPUS="sj_w_"+"c".repeat(32);
    private static final String ACCESS="{\"source\":\"mock\",\"remaining\":2,\"expiresIn\":90}";

    private static String plan(String items) {
        return "{\"status\":\"PLAN\",\"source\":\"deepseek\",\"items\":[" + items + "]}";
    }

    /** Exercises headers, posted bytes, response framing and cancellation without sockets. */
    private static final class Connection extends HttpsURLConnection {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        String type = "application/json; charset=UTF-8", encoding;
        byte[] bytes = BODY.getBytes(StandardCharsets.UTF_8);
        int status = 200;
        int announced = -1;
        boolean closed, read;
        Runnable onOutput, onRead;
        Connection(URL url) { super(url); }
        @Override public void disconnect() { closed = true; }
        @Override public void connect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return null; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
        @Override public String getContentType() { return type; }
        @Override public String getContentEncoding() { return encoding; }
        @Override public long getContentLengthLong() { return announced; }
        @Override public int getResponseCode() { return status; }
        @Override public OutputStream getOutputStream() {
            if (onOutput != null) onOutput.run();
            return out;
        }
        @Override public InputStream getInputStream() {
            read = true;
            if (onRead != null) onRead.run();
            return new ByteArrayInputStream(bytes);
        }
    }

    private static final class Wire extends PlanWire {
        final Connection c;
        int opened;
        Wire() throws IOException { this("/v1/plan"); }
        Wire(String path) throws IOException { c = new Connection(new URL(HOST+path)); }
        @Override HttpsURLConnection open(URL url) {
            assertEquals(c.getURL().toString(), url.toString());
            opened++;
            return c;
        }
        Reply send() throws IOException { return request(HOST, CODE, QUERY, EMPTY, "NONE"); }
        Wire body(String body) { c.bytes = body.getBytes(StandardCharsets.UTF_8); return this; }
        void reject() {
            IOException error = assertThrows(IOException.class, this::send);
            assertEquals("Plan unavailable", error.getMessage());
            assertNull(error.getCause());
            assertTrue(opened == 0 || c.closed);
        }
    }

    private static final String SINGLE="sj_d_"+"aZ0-_xX9".repeat(4);
    private static final String GRANT="{\"source\":\"deepseek\",\"token\":\""+SINGLE
            +"\",\"remaining\":1,\"expiresIn\":120}";

    private static final class DirectWire extends PlanWire {
        final Connection grant,plan;
        final AppFiling service;
        int count;
        DirectWire() throws IOException {
            AppFilingTest.preset(true);
            service=AppFiling.read(org.robolectric.RuntimeEnvironment.getApplication());
            grant=new Connection(new URL("https://api.example.org/v1/access"));
            grant.bytes=GRANT.getBytes(StandardCharsets.UTF_8);
            plan=new Connection(new URL("https://api.example.org/v1/plan"));
        }
        @Override HttpsURLConnection open(URL url) {
            assertTrue("no retry",++count<=2);
            Connection next=count==1?grant:plan;
            assertEquals(next.getURL().toString(),url.toString());
            return next;
        }
        Reply send() throws IOException { return direct(service,QUERY,EMPTY,"NONE"); }
    }

    @Test public void onlyOneEmptyGrantThenTheApprovedPlanAtTheInstalledOrigin() throws IOException {
        DirectWire wire=new DirectWire();
        if (!BuildConfig.CLOUD_PLANS) {
            assertThrows(IOException.class,wire::send);
            assertEquals(0,wire.count);
            return;
        }
        assertEquals("deepseek",wire.send().source);
        assertNull(wire.grant.getRequestProperty("Authorization"));
        assertEquals("{}",wire.grant.out.toString(StandardCharsets.UTF_8));
        assertEquals("Bearer "+SINGLE,wire.plan.getRequestProperty("Authorization"));
        assertEquals("{\"text\":\""+QUERY+"\",\"active\":[],\"scene\":\"NONE\"}",
                wire.plan.out.toString(StandardCharsets.UTF_8));
        for (Connection c:new Connection[]{wire.grant,wire.plan}) {
            assertEquals("POST",c.getRequestMethod());
            assertTrue(c.closed);
            assertFalse(c.getInstanceFollowRedirects());
            assertFalse(c.getUseCaches());
        }
        assertThrows(IOException.class,wire::send);
        assertEquals(2,wire.count);
    }

    @Test public void malformedGrantOrCancellationNeverSendsTheSentence() throws IOException {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS);
        for (String value:new String[]{GRANT+GRANT,"{}",GRANT.replace("deepseek","mock"),
                GRANT.replace(SINGLE,MOCK),GRANT.replace(SINGLE,SINGLE+"-"),GRANT.replace(SINGLE,SINGLE.substring(1)),
                GRANT.replace("120","119"),GRANT.replace("120","121"),GRANT.replace("120","\"120\""),
                GRANT.replace("120","120,\"another\":0"),GRANT.replace("120","120,\"remaining\":1"),
                GRANT.replace(":1,",":2,"),GRANT.replace(":1,",":0,")}) {
            DirectWire wire=new DirectWire();
            wire.grant.bytes=value.getBytes(StandardCharsets.UTF_8);
            assertThrows(IOException.class,wire::send);
            assertEquals(1,wire.count);
            assertEquals(0,wire.plan.out.size());
        }
        DirectWire cancelled=new DirectWire();
        cancelled.grant.onRead=cancelled::cancel;
        assertThrows(IOException.class,cancelled::send);
        assertEquals(1,cancelled.count);
    }

    @Test public void neitherStageRetriesOrSwitchesProvidersOnFailure() throws IOException {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS);
        for (int status:new int[]{401,403,429}) for (int stage:new int[]{1,2}) {
            DirectWire wire=new DirectWire();
            (stage==1?wire.grant:wire.plan).status=status;
            assertThrows(IOException.class,wire::send);
            assertEquals(stage,wire.count);
            assertEquals(status==401?"CODE":status==403?"EXPIRED":"LIMIT",wire.failure().name());
        }
        DirectWire switched=new DirectWire();
        switched.plan.bytes=BODY.replace("deepseek","whu").getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class,switched::send);
        assertEquals(PlanWire.Failure.MODE,switched.failure());
    }

    @Test public void missingOriginSensitiveTextAndReusedGrantFailBeforeAnyConnection() throws IOException {
        DirectWire missing=new DirectWire();
        assertThrows(IOException.class,()->missing.direct(AppFiling.parse(null),QUERY,EMPTY,"NONE"));
        assertEquals(0,missing.count);
        DirectWire privateText=new DirectWire();
        assertThrows(IOException.class,()->privateText.direct(privateText.service,SINGLE,EMPTY,"NONE"));
        assertEquals(0,privateText.count);
        assertFalse(PlanWire.validToken(SINGLE));
        Wire legacy=new Wire();
        assertThrows(IOException.class,()->legacy.request(HOST,SINGLE,QUERY,EMPTY,"NONE"));
        assertEquals(0,legacy.opened);
    }

    @Test public void checkingInviteOnlyPostsEmptyObjectWithoutConsentOrPlan() throws IOException {
        Wire w=new Wire("/v1/access").body(ACCESS);
        PlanWire.Access a=w.access(HOST,MOCK);
        assertEquals("mock",a.source);
        assertEquals(90,a.expiresIn);
        assertEquals(2,a.remaining);
        assertEquals("POST",w.c.getRequestMethod());
        assertEquals("Bearer "+MOCK,w.c.getRequestProperty("Authorization"));
        assertEquals("{}",w.c.out.toString(StandardCharsets.UTF_8));
        assertTrue(w.c.closed);
        assertFalse(w.c.getInstanceFollowRedirects());
        assertThrows(IOException.class,()->w.request(HOST,MOCK,QUERY,EMPTY,"NONE"));
        assertEquals(1,w.opened);
        Wire live=new Wire("/v1/access").body(ACCESS.replace("mock","deepseek"));
        assertEquals("deepseek",live.access(HOST,CODE).source);
    }

    @Test public void campusInvitesMustMatchEveryResponseAndNeverCrossProviders() throws IOException {
        Wire probe=new Wire("/v1/access").body(ACCESS.replace("mock","whu"));
        assertEquals("whu",probe.access(HOST,CAMPUS).source);
        assertEquals("{}",probe.c.out.toString(StandardCharsets.UTF_8));
        Wire live=new Wire().body(BODY.replace("deepseek","whu"));
        assertEquals("whu",live.request(HOST,CAMPUS,QUERY,EMPTY,"NONE").source);
        for (String other:new String[]{CODE,MOCK}) {
            String otherSource=PlanWire.invitationMode(other);
            for (String token:new String[]{CAMPUS,other}) {
                String wrong=token.equals(CAMPUS) ? otherSource : "whu";
                Wire check=new Wire("/v1/access").body(ACCESS.replace("mock",wrong));
                assertThrows(IOException.class,()->check.access(HOST,token));
                assertEquals(PlanWire.Failure.MODE,check.failure());
                Wire plan=new Wire().body(BODY.replace("deepseek",wrong));
                assertThrows(IOException.class,()->plan.request(HOST,token,QUERY,EMPTY,"NONE"));
                assertEquals(PlanWire.Failure.MODE,plan.failure());
            }
        }
    }

    @Test public void accessRejectsMalformedLimitsAndChangedModes() throws IOException {
        for (String value:new String[]{ACCESS+ACCESS, "{}", ACCESS.replace("mock","deepseek"),
                ACCESS.replace("2,","0.1,"), ACCESS.replace("2,","10001,"),
                ACCESS.replace("90","-1"), ACCESS.replace("90","604801"),
                ACCESS.replace("90","\"90\""), ACCESS.replace("90","90,\"expiresIn\":90"),
                ACCESS.replace("90","90,\"text\":\"secret\"")}) {
            Wire w=new Wire("/v1/access").body(value);
            assertThrows(IOException.class,()->w.access(HOST,MOCK));
            assertTrue(w.c.closed);
        }
        for (String value:new String[]{null,"EXAMPLE_RELAY_CODE",MOCK+"a",MOCK.substring(1),
                CODE.replace("sj_l","sj_x"),CAMPUS.substring(1),CAMPUS+"x",CAMPUS.replace("sj_w","sj_W")}) {
            Wire w=new Wire("/v1/access");
            assertThrows(IOException.class,()->w.access(HOST,value));
            assertEquals(0,w.opened);
            Wire draft=new Wire();
            assertThrows(IOException.class,()->draft.request(HOST,value,QUERY,EMPTY,"NONE"));
            assertEquals(0,draft.opened);
        }
        Wire mismatch=new Wire();
        assertThrows(IOException.class,()->mismatch.request(HOST,MOCK,QUERY,EMPTY,"NONE"));
        assertEquals(PlanWire.Failure.MODE,mismatch.failure());
    }

    @Test public void failuresExposeOnlyMappedStatus() throws IOException {
        int[] codes={401,403,404,429,503,504,301};
        String[] reasons={"CODE","EXPIRED","VERSION","LIMIT","BUSY","TIMEOUT","UNKNOWN"};
        for (int i=0;i<codes.length;i++) {
            Wire w=new Wire("/v1/access").body("untrusted response");
            w.c.status=codes[i];
            IOException error=assertThrows(IOException.class,()->w.access(HOST,MOCK));
            assertEquals("Plan unavailable",error.getMessage());
            assertEquals(reasons[i],w.failure().name());
            assertFalse(w.c.read);
            assertTrue(w.c.closed);
        }
    }

    @Test public void exactApprovedFieldsAndFixedEndpointOnly() throws IOException {
        Wire w = new Wire().body(plan(FAMILY + "," + BELL));
        var reply = w.request(HOST, CODE, QUERY, Collections.singletonList(Goal.DELIVERY), "BOTH");
        Connection c = w.c;
        assertEquals(1, w.opened);
        assertTrue(c.closed);
        assertFalse(c.getInstanceFollowRedirects());
        assertFalse(c.getUseCaches());
        assertEquals(2500, c.getConnectTimeout());
        assertEquals(11000, c.getReadTimeout());
        assertEquals("POST", c.getRequestMethod());
        assertEquals("Bearer " + CODE, c.getRequestProperty("Authorization"));
        assertEquals("application/json; charset=utf-8", c.getRequestProperty("Content-Type"));
        assertEquals("{\"text\":\"" + QUERY + "\",\"active\":[\"DELIVERY\"],\"scene\":\"BOTH\"}",
                new String(c.out.toByteArray(), StandardCharsets.UTF_8));
        assertEquals("deepseek", reply.source);
        assertEquals("PLAN", reply.status);
        assertEquals(2, reply.items.size());
        var a = reply.items.get(0);
        assertEquals(Goal.FAMILY, a.goal);
        assertFalse(a.specifiedDuration);
        assertEquals(30, a.minutes);
        assertEquals(Mode.AUTO, a.mode);
        var b = reply.items.get(1);
        assertTrue(b.specifiedDuration);
        assertEquals(120, b.minutes);
        assertEquals(Goal.CLOCK, b.goal);
        w.reject();
        assertEquals(1, w.opened);
    }

    @Test public void mockAndNonActionStatuses() throws IOException {
        for (String name : new String[]{"CLARIFY", "UNSUPPORTED"}) {
            var r = new Wire().body("{\"items\":[],\"source\":\"mock\",\"status\":\"" + name + "\"}")
                    .request(HOST,MOCK,QUERY,EMPTY,"NONE");
            assertEquals("mock", r.source);
            assertEquals(name, r.status);
            assertTrue(r.items.isEmpty());
        }
        var once = new Wire().body(plan(FAMILY.replace("AUTO","ONCE").replace(":0",":1"))).send();
        assertEquals(Mode.ONCE, once.items.get(0).mode);
        assertEquals(1, once.items.get(0).minutes);
    }

    @Test public void rejectPairCodesAndDomainInText() {
        assertFalse(PlanWire.validText("等家人，example.top"));
        assertFalse(PlanWire.validText("等家人，sj_" + "a".repeat(32)));
        assertTrue(PlanWire.validEndpoint("https://example.top"));
    }

    @Test public void noOutboundRequestForInvalidOriginCredentialsOrContext() throws IOException {
        assertTrue(PlanWire.validEndpoint(HOST));
        assertTrue(PlanWire.validEndpoint("https://relay.example.invalid"));
        for (String s : new String[]{null, "", "http://localhost", "https://", "https://a@host",
                "https://a:0", "https://a:65536", HOST + "/", HOST + "#a", HOST + "?a", HOST + "\r\n",
                HOST + "/v1/plan", "https://a%2fb", "https://a\\b", "https://a:123:a", " https://a"}) {
            assertFalse(PlanWire.validEndpoint(s));
        }
        for (String s : new String[]{null, "", "short", CODE+" ", CODE+"\n", CODE+"+", "sk-"+CODE, "SK-"+CODE}) {
            assertFalse(PlanWire.validToken(s));
        }
        for (String s : new String[]{null, "", " \u3000", "全角＠提醒", "https://a", "example.com", "a.cn",
                "１ ２ ３ (４５６)-7", "sk-"+CODE, "a\u200bb", "a\nb", "x\ud800",
                new String(new char[161]).replace('\0','a')}) {
            assertFalse(PlanWire.validText(s));
        }
        assertTrue(PlanWire.validText("请等外卖15分钟，留意闹钟120分钟"));
        Wire a = new Wire(), b = new Wire(), c = new Wire(), d = new Wire();
        assertThrows(IOException.class, () -> a.request(HOST, CODE, CODE, EMPTY, "NONE"));
        assertThrows(IOException.class, () -> b.request(HOST, CODE, QUERY, EMPTY, "SOMETHING"));
        assertThrows(IOException.class, () -> c.request(HOST, CODE, QUERY,
                Arrays.asList(Goal.CLOCK, Goal.CLOCK), "BOTH"));
        assertThrows(IOException.class, () -> d.request(HOST, CODE, QUERY,
                Arrays.asList(Goal.FAMILY, Goal.VISIT), "DOOR"));
        assertEquals(0, a.opened + b.opened + c.opened + d.opened);
    }

    @Test public void rejectsMalformedCoercedOrExtraActionsAsOneBundle() throws IOException {
        for (String n : new String[]{"-1", "121", "1.5", "1e1", "\"15\"", "true", "null", "01"}) {
            new Wire().body(BODY.replace(":0", ":"+n)).reject();
        }
        for (String s : new String[]{"", "[]", "{}", BODY+"{}", BODY.substring(1), plan(""),
                BODY.replace("deepseek","elsewhere"), BODY.replace("PLAN","CLARIFY"),
                BODY.replace("PLAN","EXECUTE"), BODY.replace("FAMILY","SEND"),
                BODY.replace("\"AUTO\"","true"), BODY.replace("\"mode\":","\"mode\":\"AUTO\",\"mode\":"),
                BODY.replace("\"status\":","\"source\":\"mock\",\"status\":"),
                BODY.replace("\"items\":","\"items\":[],\"items\":"),
                BODY.replace("\"items\":","\"message\":\"x\",\"items\":"),
                BODY.replace("\"goal\":","\"execute\":1,\"goal\":"),
                BODY.replace("\"minutes\":0,",""), plan(BELL.replace("AUTO","ONCE")),
                plan(FAMILY+","+FAMILY), plan(FAMILY+","+FAMILY.replace("FAMILY","VISIT")),
                plan(FAMILY+","+BELL+","+FAMILY.replace("FAMILY","GUEST")+","+FAMILY.replace("FAMILY","DELIVERY"))}) {
            new Wire().body(s).reject();
        }
        Wire w = new Wire();
        assertThrows(IOException.class, () -> w.request(HOST,CODE,QUERY,Collections.singletonList(Goal.FAMILY),"DOOR"));
        assertTrue(w.c.closed);
    }

    @Test public void cancellationBeforeStartBeforeWritingAndAtResponse() throws IOException {
        Wire early = new Wire();
        early.cancel();
        early.reject();
        assertEquals(0, early.opened);
        Wire sending = new Wire();
        sending.c.onOutput = sending::cancel;
        sending.reject();
        assertEquals(0, sending.c.out.size());
        Wire receiving = new Wire();
        receiving.c.onRead = receiving::cancel;
        receiving.reject();
        assertTrue(receiving.c.read);
    }

    @Test public void refusesRedirectsUnexpectedMediaOrLargeBodies() throws IOException {
        for (int code : new int[]{201, 301, 307, 401, 429, 500}) {
            Wire w = new Wire();
            w.c.status = code;
            w.reject();
            assertFalse(w.c.read);
        }
        Wire size = new Wire(), chunked = new Wire(), format = new Wire(), coding = new Wire();
        size.c.announced = 4097;
        size.reject();
        assertFalse(size.c.read);
        chunked.body(BODY + new String(new char[4096]).replace('\0',' ')).reject();
        assertTrue(chunked.c.read);
        format.c.type = "text/plain";
        format.reject();
        coding.c.encoding = "gzip";
        coding.reject();
    }
}
