package org.shengjing.phone;

import static org.junit.Assert.*;

import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class PhonePairTest {
    private static final String ORIGIN="https://127.0.0.1:18443";
    private static final String CODE="sj_"+UUID.randomUUID().toString().replace("-","");
    private static String cert;
    private static long now;
    private static byte[] data(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    // One disposable certificate per suite, never a checked-in key. Use the JDK hosting the tests.
    private static void tool(Path directory,String pass,String... options) throws Exception {
        String exe=System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        String keytool=Path.of(System.getProperty("java.home"),"bin",exe).toString();
        ArrayList<String> command=new ArrayList<>();
        command.add(keytool);
        command.addAll(Arrays.asList(options));
        Collections.addAll(command,"-alias","pair","-storetype","PKCS12","-keystore","fixture.p12",
                "-storepass:env","TEST_STORE_PASS");
        ProcessBuilder builder=new ProcessBuilder(command).directory(directory.toFile());
        builder.environment().keySet().removeIf(k ->
                !k.toUpperCase(java.util.Locale.ROOT).matches("SYSTEMROOT|WINDIR|TEMP|TMP|TMPDIR|LANG|LC_ALL"));
        builder.environment().put("TEST_STORE_PASS",pass);
        builder.redirectErrorStream(true).redirectOutput(directory.resolve("output.txt").toFile());
        Process task=builder.start();
        if (!task.waitFor(30,TimeUnit.SECONDS)) {
            task.destroyForcibly();
            fail("Test certificate generation timed out");
        }
        assertEquals("Test certificate generation failed",0,task.exitValue());
    }

    @BeforeClass public static void fixture() throws Exception {
        Path folder=Files.createTempDirectory("pair-test-");
        String pass=UUID.randomUUID().toString();
        try {
            tool(folder,pass,"-genkeypair","-keyalg","EC","-groupname","secp256r1",
                    "-dname","CN=Test Pair","-startdate","-2M","-validity","1",
                    "-ext","SAN=IP:127.0.0.1","-ext","BC:c=ca:false",
                    "-ext","KU:c=digitalSignature","-ext","EKU=serverAuth");
            tool(folder,pass,"-exportcert","-file","leaf.der");
            cert=Base64.getEncoder().encodeToString(Files.readAllBytes(folder.resolve("leaf.der")));
            now=System.currentTimeMillis()/1000L;
        } finally {
            Files.deleteIfExists(folder.resolve("output.txt"));
            Files.deleteIfExists(folder.resolve("fixture.p12"));
            Files.deleteIfExists(folder.resolve("leaf.der"));
            Files.deleteIfExists(folder);
        }
    }

    private static String sample() {
        return "{\"version\":1,\"mode\":\"mock\",\"expires\":"+(now+1800)+",\"origin\":\""+ORIGIN+
                "\",\"token\":\""+CODE+"\",\"cert\":\""+cert+"\"}";
    }
    private static void reject(String s) {
        IOException err=assertThrows(IOException.class,()->PhonePair.parse(data(s),now));
        assertEquals("Invalid phone session",err.getMessage());
        assertNull(err.getCause());
    }

    @Test public void validateExactShapeTimeAndPrivateOrigin() throws Exception {
        String json=sample(), expiration=Long.toString(now+1800);
        PhonePair session=PhonePair.parse(data(json),now);
        assertTrue(session.validNow());
        assertEquals(now+1800,session.expires);
        assertEquals("mock",session.mode);
        assertEquals("mock",session.expectedSource());
        assertEquals("deepseek",PhonePair.parse(data(json.replace("\"mock\"","\"live\"")),now).expectedSource());
        assertEquals("live",PhonePair.parse(data(json.replace("\"mock\"","\"live\"")),now).mode);
        assertEquals("whu",PhonePair.parse(data(json.replace("\"mock\"","\"whu\"")),now).expectedSource());
        reject(json.replace("\"mock\"","\"WHU\""));
        reject(json.replace("\"mock\"","\"deepseek\""));
        PhonePair.parse(data(json.replace(expiration,Long.toString(now+3900))),now);
        for (String input:new String[]{json+json,"{}",json.replace("1,","1.0,"),
                json.replace("\"version\":1","\"version\":\"1\""),json.replace("\"mock\"","false"),
                json.replace("\"mock\"","\"live\",\"mode\":\"mock\""),
                json.replace("\"mock\"","\"mock\",\"other\":2"),
                json.replace(expiration,"\""+expiration+"\""),json.replace(expiration,Long.toString(now)),
                json.replace(expiration,Long.toString(now+3901)),json.replace(CODE,CODE+"A"),
                json.replace(CODE,CODE.substring(3)),json.replace(CODE,"sk-"+CODE.substring(3)),
                json.replace(cert,cert.substring(4)),json.replace(cert,cert+"A")}) reject(input);
        assertThrows(IOException.class,()->PhonePair.parse(new byte[4097],now));
        assertThrows(IOException.class,()->PhonePair.parse(new byte[]{(byte)0xf0},now));
        for (String invalid:new String[]{"http://127.0.0.1:18443","https://localhost:18443",
                "https://127.0.0.1:443",ORIGIN+"/",ORIGIN+"?key=x","https://127.0.0.1:01844",
                "https://example.org:18443","https://0.0.0.0:18443","https://127.1:18443",
                "https://127.0.0.01:18443","https://192.168.1.8:18443","https://10.0.0.1:18443"})
            reject(json.replace(ORIGIN,invalid));
    }

    @Test public void privateFileIsReadFreshAndForgettingAffectsOnlyIt() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        Path dir=context.getFilesDir().toPath();
        Path target=dir.resolve("phone-session.json"), other=dir.resolve("session-test-control");
        try {
            Files.write(other,data("unchanged"));
            assertNull(PhonePair.read(context));
            Files.write(target,data(sample()));
            PhonePair pair=PhonePair.read(context);
            if (!(BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG)) {
                assertNull(pair);
                assertFalse(PhonePair.parse(data(sample()),now).current(context));
                PhonePair.forget(context);
                assertArrayEquals(data(sample()),Files.readAllBytes(target));
                return;
            }
            assertNotNull(pair);
            assertTrue(pair.current(context));
            Files.write(target,data(sample().replace("\"mock\"","\"live\"")));
            assertFalse(pair.current(context));
            assertNotNull(PhonePair.read(context));
            Files.write(target,new byte[4097]);
            assertNull(PhonePair.read(context));
            assertFalse(pair.current(context));
            PhonePair.forget(context);
            assertFalse(Files.exists(target));
            assertFalse(pair.current(context));
            assertArrayEquals(data("unchanged"),Files.readAllBytes(other));
        } finally {
            Files.deleteIfExists(target);
            Files.deleteIfExists(other);
        }
    }

    @Test public void campusPairShowsRecipientAndChangingItRevokesPendingConsent() throws Exception {
        org.junit.Assume.assumeTrue(PhonePair.enabled());
        AppFilingTest.preset(false);
        Context context=RuntimeEnvironment.getApplication();
        Path target=context.getFilesDir().toPath().resolve("phone-session.json");
        Files.write(target,data(sample().replace("\"mock\"","\"whu\"")));
        try (var page=org.robolectric.Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity home=page.get();
            home.plannerExecutor=job->{throw new AssertionError("unexpected request");};
            assertTrue(PlanPanelTest.shows(home.layout,"校内模型服务"));
            HomeActivityTest.input(home.layout).setText("等家人半小时");
            HomeActivityTest.click(home,"试试云端规划");
            assertTrue(PlanPanelTest.shows(home.layout,"电脑转交校内模型服务"));
            assertFalse(PlanPanelTest.shows(home.layout,"DeepSeek"));
            assertFalse(PlanPanelTest.shows(home.layout,"按量计费"));
            assertFalse(PlanPanelTest.shows(home.layout,CODE));
            Files.write(target,data(sample().replace("\"mock\"","\"live\"")));
            HomeActivityTest.click(home,"同意并发送这一次");
            assertFalse(PlanPanelTest.shows(home.layout,"同意并发送这一次"));
        } finally { Files.deleteIfExists(target); }
    }

    @Test public void installedServiceIgnoresAStillValidLegacyPair() throws Exception {
        org.junit.Assume.assumeTrue(PhonePair.enabled());
        AppFilingTest.preset(true);
        Context context=RuntimeEnvironment.getApplication();
        Path target=context.getFilesDir().toPath().resolve("phone-session.json");
        Files.write(target,data(sample()));
        try (var page=org.robolectric.Robolectric.buildActivity(HomeActivity.class).setup()) {
            assertNotNull(PhonePair.read(context));
            HomeActivity home=page.get();
            assertFalse(PlanPanelTest.shows(home.layout,"电脑"));
            boolean[] requested={false};
            home.plannerExecutor=Runnable::run;
            home.wireFactory=()->new PlanWire() {
                @Override Reply direct(AppFiling service,String text,
                                       java.util.List<org.shengjing.core.HomeRequest.Goal> active,
                                       String scene) throws IOException {
                    requested[0]=true;
                    assertTrue(service.direct());
                    assertNotEquals(ORIGIN,service.teamOrigin());
                    throw new IOException();
                }
            };
            HomeActivityTest.input(home.layout).setText("等家人半小时");
            HomeActivityTest.click(home,"发送给 DeepSeek 规划");
            assertTrue(requested[0]);
            assertFalse(PlanPanelTest.shows(home.layout,"电脑"));
        } finally { Files.deleteIfExists(target); }
    }

    private static final class Connection extends HttpsURLConnection {
        final String source;
        Connection(URL url,String source) { super(url); this.source=source; }
        @Override public void connect() {}
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return null; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
        @Override public int getResponseCode() { return 200; }
        @Override public String getContentType() { return "application/json"; }
        @Override public long getContentLengthLong() { return -1; }
        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(data("{\"status\":\"CLARIFY\",\"items\":[],\"source\":\""+source+"\"}"));
        }
    }
    private static final class Wire extends PlanWire {
        private final String source;
        private Connection connection;
        Wire(PhonePair pair,String source) { super(pair); this.source=source; }
        @Override HttpsURLConnection open(URL url) { return connection=new Connection(url,source); }
        Reply send(String endpoint,String token) throws IOException {
            return request(endpoint,token,"等家人",Collections.emptyList(),"NONE");
        }
    }

    @Test public void sessionTrustScopedToOneRequestAndOriginAndModeBound() throws Exception {
        PhonePair pair=PhonePair.parse(data(sample()),now);
        var system=HttpsURLConnection.getDefaultSSLSocketFactory();
        var verifier=HttpsURLConnection.getDefaultHostnameVerifier();
        if (!(BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG)) {
            Wire blocked=new Wire(pair,"mock");
            assertThrows(IOException.class,()->blocked.send(ORIGIN,CODE));
            assertNull(blocked.connection);
            Connection direct=new Connection(new URL(ORIGIN+"/v1/plan"),"mock");
            assertThrows(IOException.class,()->pair.configure(direct));
            assertSame(system,direct.getSSLSocketFactory());
            assertSame(verifier,direct.getHostnameVerifier());
            return;
        }
        Wire invalid=new Wire(pair,"mock");
        assertThrows(IOException.class,()->invalid.send(ORIGIN+"0",CODE));
        assertNull(invalid.connection);
        Wire mismatch=new Wire(pair,"mock");
        assertThrows(IOException.class,()->mismatch.send(ORIGIN,CODE+"A"));
        assertNull(mismatch.connection);
        Wire wire=new Wire(pair,"mock");
        assertEquals("mock",wire.send(ORIGIN,CODE).source);
        assertFalse(wire.connection.getInstanceFollowRedirects());
        assertNotSame(system,wire.connection.getSSLSocketFactory());
        assertSame(system,HttpsURLConnection.getDefaultSSLSocketFactory());
        assertSame(verifier,wire.connection.getHostnameVerifier());
        assertSame(verifier,HttpsURLConnection.getDefaultHostnameVerifier());
        assertThrows(IOException.class,()->new Wire(pair,"deepseek").send(ORIGIN,CODE));
        PhonePair live=PhonePair.parse(data(sample().replace("\"mock\"","\"live\"")),now);
        assertThrows(IOException.class,()->new Wire(live,"mock").send(ORIGIN,CODE));
        assertEquals("deepseek",new Wire(live,"deepseek").send(ORIGIN,CODE).source);
        PhonePair campus=PhonePair.parse(data(sample().replace("\"mock\"","\"whu\"")),now);
        assertEquals("whu",new Wire(campus,"whu").send(ORIGIN,CODE).source);
        for (PhonePair old:new PhonePair[]{pair,live}) {
            assertThrows(IOException.class,()->new Wire(old,"whu").send(ORIGIN,CODE));
            assertThrows(IOException.class,()->new Wire(campus,old.expectedSource()).send(ORIGIN,CODE));
        }
    }
}
