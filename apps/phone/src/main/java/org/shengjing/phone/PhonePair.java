package org.shengjing.phone;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** A short-lived trust anchor and separate credential provisioned through authorized USB. */
final class PhonePair {
    private static final String FILE = "phone-session.json";
    private static final int LIMIT = 4096;
    // A provisioned file is never a trust anchor in a distribution or offline build.
    static boolean enabled() { return BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG; }
    String expectedSource() { return provider.source; }
    final PlanProvider provider;
    final String origin, token, mode;
    final long expires;
    private final X509Certificate leaf;
    private final byte[] snapshot;

    private PhonePair(String origin, String token, PlanProvider provider, long expires,
                      X509Certificate leaf, byte[] raw) {
        this.origin=origin;
        this.token=token;
        this.provider=provider;
        this.mode=provider.mode;
        this.expires=expires;
        this.leaf=leaf;
        snapshot=raw.clone();
    }

    private static long now() { return System.currentTimeMillis()/1000L; }
    private static IOException invalid() { return new IOException("Invalid phone session"); }

    private static Path file(Context ctx) { return ctx.getFilesDir().toPath().resolve(FILE); }
    private static byte[] bytes(Context ctx) throws IOException {
        Path path=file(ctx);
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) throw invalid();
        try (InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer=new byte[LIMIT+1];
            int count=0;
            while (count<=LIMIT) {
                int n=in.read(buffer,count,buffer.length-count);
                if (n<0) return Arrays.copyOf(buffer,count);
                if (n==0) break;
                count+=n;
            }
            throw invalid();
        }
    }

    static PhonePair read(Context ctx) {
        if (!enabled()) return null;
        try { return parse(bytes(ctx),now()); }
        catch (IOException | RuntimeException ignored) { return null; }
    }

    boolean current(Context ctx) {
        if (!enabled()) return false;
        try { return validNow() && MessageDigest.isEqual(snapshot,bytes(ctx)); }
        catch (IOException | RuntimeException ignored) { return false; }
    }

    static void forget(Context ctx) {
        if (!enabled()) return;
        try { Files.deleteIfExists(file(ctx)); }
        catch (IOException | RuntimeException ignored) { /* No credentials in diagnostics. */ }
    }

    private static boolean validTime(long expires,long now) {
        return now>=0 && expires>now && expires-now<=65*60;
    }

    boolean validNow() {
        long at=now();
        return validTime(expires,at) && at>=leaf.getNotBefore().getTime()/1000L;
    }

    private static String readValue(JsonReader reader,JsonToken type) throws IOException {
        if (reader.peek()!=type) throw invalid();
        return reader.nextString();
    }

    static PhonePair parse(byte[] raw,long nowEpochSeconds) throws IOException {
        if (raw==null || raw.length==0 || raw.length>LIMIT) throw invalid();
        try {
            String body=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            String origin=null, token=null, mode=null, cert=null;
            boolean version=false;
            long expires=-1;
            try (JsonReader reader=new JsonReader(new StringReader(body))) {
                reader.beginObject();
                while (reader.hasNext()) {
                    String key=reader.nextName();
                    if ("version".equals(key) && !version) {
                        if (!"1".equals(readValue(reader,JsonToken.NUMBER))) throw invalid();
                        version=true;
                    } else if ("expires".equals(key) && expires<0) {
                        String seconds=readValue(reader,JsonToken.NUMBER);
                        if (!seconds.matches("[1-9][0-9]{0,10}")) throw invalid();
                        expires=Long.parseLong(seconds);
                    } else if ("origin".equals(key) && origin==null) origin=readValue(reader,JsonToken.STRING);
                    else if ("token".equals(key) && token==null) token=readValue(reader,JsonToken.STRING);
                    else if ("mode".equals(key) && mode==null) mode=readValue(reader,JsonToken.STRING);
                    else if ("cert".equals(key) && cert==null) cert=readValue(reader,JsonToken.STRING);
                    else throw invalid();
                }
                reader.endObject();
                if (reader.peek()!=JsonToken.END_DOCUMENT) throw invalid();
            }
            PlanProvider provider=PlanProvider.paired(mode);
            if (!version || !validTime(expires,nowEpochSeconds) || provider==null
                    || token==null || !token.matches("sj_[a-zA-Z0-9_-]{32}") || cert==null)
                throw invalid();
            String ip=privateHost(origin);
            X509Certificate leaf=certificate(cert,ip,nowEpochSeconds,expires);
            return new PhonePair(origin,token,provider,expires,leaf,raw);
        } catch (GeneralSecurityException | IOException | RuntimeException rejected) {
            throw invalid();
        }
    }

    private static String privateHost(String origin) throws IOException {
        if (!PlanWire.validEndpoint(origin)) throw invalid();
        URI uri=URI.create(origin);
        String ip=uri.getHost();
        if (uri.getPort()<1024 || !origin.equals("https://"+ip+":"+uri.getPort())) throw invalid();
        String[] fields=ip.split("\\.",-1);
        if (fields.length!=4) throw invalid();
        int[] octet=new int[4];
        for (int i=0;i<fields.length;i++) {
            if (!fields[i].matches("0|[1-9][0-9]{0,2}")) throw invalid();
            octet[i]=Integer.parseInt(fields[i]);
            if (octet[i]>255) throw invalid();
        }
        if ("127.0.0.1".equals(ip) || octet[0]==10 ||
                (octet[0]==192 && octet[1]==168) ||
                (octet[0]==172 && octet[1]>=16 && octet[1]<=31)) return ip;
        throw invalid();
    }

    private static X509Certificate certificate(String encoded,String ip,long now,long expires)
            throws IOException,GeneralSecurityException {
        byte[] der=Base64.getDecoder().decode(encoded);
        if (!Base64.getEncoder().encodeToString(der).equals(encoded)) throw invalid();
        X509Certificate leaf=(X509Certificate)CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
        if (!Arrays.equals(leaf.getEncoded(),der) || leaf.getBasicConstraints()!=-1 ||
                !leaf.getSubjectX500Principal().equals(leaf.getIssuerX500Principal()) ||
                !(leaf.getPublicKey() instanceof ECPublicKey key)) throw invalid();
        AlgorithmParameters ec=AlgorithmParameters.getInstance("EC");
        ec.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec target=ec.getParameterSpec(ECParameterSpec.class), actual=key.getParams();
        if (!target.getCurve().equals(actual.getCurve()) || !target.getOrder().equals(actual.getOrder()) ||
                !target.getGenerator().equals(actual.getGenerator()) || target.getCofactor()!=actual.getCofactor())
            throw invalid();
        boolean[] usage=leaf.getKeyUsage();
        if (usage==null || usage.length<6 || !usage[0] || usage[5] ||
                !Collections.singletonList("1.3.6.1.5.5.7.3.1").equals(leaf.getExtendedKeyUsage()))
            throw invalid();
        var names=leaf.getSubjectAlternativeNames();
        if (names==null || names.size()!=1) throw invalid();
        List<?> name=names.iterator().next();
        if (name.size()!=2 || !Integer.valueOf(7).equals(name.get(0)) || !ip.equals(name.get(1)))
            throw invalid();
        leaf.checkValidity(new Date(now*1000L));
        leaf.checkValidity(new Date(expires*1000L));
        leaf.verify(key);
        return leaf;
    }

    /** Scope trust to one connection. Leave the platform HTTPS hostname verifier untouched. */
    void configure(HttpsURLConnection connection) throws IOException {
        if (!enabled() || !validNow() || !connection.getURL().toString().equals(origin+"/v1/plan")) throw invalid();
        try {
            KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());
            trust.load(null,null);
            trust.setCertificateEntry("phone-session",leaf);
            TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            managers.init(trust);
            SSLContext tls=SSLContext.getInstance("TLS");
            tls.init(null,managers.getTrustManagers(),null);
            connection.setSSLSocketFactory(tls.getSocketFactory());
        } catch (GeneralSecurityException error) {
            throw invalid();
        }
    }
}
