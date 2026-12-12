package org.shengjing.phone;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Proxy;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.VisitIntent.Mode;

/** Real loopback HTTPS via evaluation.phone_link. Never install a global trust manager. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class TeamLinkTest {
    private static PlanWire wire(String endpoint, SSLContext context) {
        return new PlanWire() {
            @Override HttpsURLConnection open(URL url) throws IOException {
                if (!(endpoint + "/v1/access").equals(url.toString())
                        && !(endpoint + "/v1/plan").equals(url.toString())) {
                    throw new IOException("Unexpected test endpoint");
                }
                HttpsURLConnection c = (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY);
                c.setSSLSocketFactory(context.getSocketFactory());
                return c;
            }
        };
    }

    @Test public void onlyTheMockPlanConsumesAnInvitationUse() throws Exception {
        String path = System.getenv("SHENGJING_TEST_TEAM");
        Assume.assumeTrue(BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG && path != null);
        List<String> fields = Files.readAllLines(Path.of(path));
        assertEquals(3, fields.size());
        int port = Integer.parseInt(fields.get(0));
        assertTrue(port >= 1024 && port <= 65535);
        String endpoint = "https://127.0.0.1:" + port;
        String token = fields.get(2);
        assertTrue(token.matches("sj_m_[A-Za-z0-9_-]{32}"));

        X509Certificate leaf = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(fields.get(1))));
        leaf.checkValidity();
        assertEquals(-1, leaf.getBasicConstraints());
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        trust.setCertificateEntry("team-test", leaf);
        TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, managers.getTrustManagers(), null);

        PlanWire.Access before = wire(endpoint, context).access(endpoint, token);
        assertEquals("mock", before.source);
        assertEquals(1, before.remaining);
        assertTrue(before.expiresIn > 0 && before.expiresIn <= 3600);
        PlanWire.Reply plan = wire(endpoint, context).request(endpoint, token,
                "等家人半小时，快递来了只提醒一次", Collections.emptyList(), "NONE");
        assertEquals("mock", plan.source);
        assertEquals("PLAN", plan.status);
        assertEquals(2, plan.items.size());
        assertEquals(Goal.FAMILY, plan.items.get(0).goal);
        assertEquals(30, plan.items.get(0).minutes);
        assertTrue(plan.items.get(0).specifiedDuration);
        assertEquals(Goal.DELIVERY, plan.items.get(1).goal);
        assertFalse(plan.items.get(1).specifiedDuration);
        assertEquals(Mode.ONCE, plan.items.get(1).mode);

        PlanWire.Access after = wire(endpoint, context).access(endpoint, token);
        assertEquals("mock", after.source);
        assertEquals(0, after.remaining);
    }
}
