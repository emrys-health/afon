package health.emrys.afon.spark.audit;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import health.emrys.afon.spark.guard.TokenVerifier;
import org.apache.spark.sql.Encoders;
import org.apache.spark.sql.Row;
import org.apache.spark.sql.SparkSession;
import org.apache.spark.sql.api.java.UDF1;
import org.apache.spark.sql.types.DataTypes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static health.emrys.afon.spark.Constants.*;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class AuditQueryListenerTest {

    private static final String ISSUER = "https://oidc.example/realms/polaris";

    private static RSAKey        key;
    private static TokenVerifier verifier;

    /**
     * Registered by class name, as on the cluster, so it shares what it logs statically. Spark constructs it with the
     * no-arg constructor, so the verifier is injected through a static field rather than through a constructor.
     */
    public static class RecordingListener extends AuditQueryListener {
        static final    Queue<String>           records = new ConcurrentLinkedQueue<>();
        static volatile Optional<TokenVerifier> injected;

        @Override
        protected Optional<TokenVerifier> verifier() {
            return injected;
        }

        @Override
        protected void log(String record) {
            records.add(record);
        }
    }

    private static SparkSession spark;
    private static final String audience = "audience";
    private static final String acr      = "acr";
    private static final String azp      = "azp";
    private static final String project  = "project";

    @BeforeAll
    static void startSpark() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("realm").generate();

        verifier                   = new TokenVerifier(
            ISSUER,
            audience,
            acr,
            azp,
            project,
            new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK())));
        RecordingListener.injected = Optional.of(verifier);

        spark = SparkSession.builder()
                            .master("local[1]")
                            .config("spark.ui.enabled", "false")
                            .config("spark.sql.queryExecutionListeners", RecordingListener.class.getName())
                            .config("spark.sql.extensions", "org.apache.iceberg.spark.extensions.IcebergSparkSessionExtensions")
                            .config("spark.sql.catalog.polaris", AuditQueryListener.ICEBERG_CATALOG)
                            .config("spark.sql.catalog.polaris.type", "hadoop")
                            .config("spark.sql.catalog.polaris.warehouse", Files.createTempDirectory("audit").toString())
                            .config("spark.sql.catalog.polaris.token", signed("alice"))
            .config(AUDIENCE_CONF, audience)
            .config(ACR_CONF, acr)
            .config(AZP_CONF, azp)
            .config(PROJECT_CONF, project)
                            .getOrCreate();
        spark.sql("CREATE TABLE polaris.ns.patients (id INT, name STRING) USING iceberg");
    }

    @AfterAll
    static void stopSpark() {
        spark.stop();
    }

    @BeforeEach
    void forgetRecords() throws Exception {
        spark.sparkContext().listenerBus().waitUntilEmpty();
        RecordingListener.records.clear();
        RecordingListener.injected = Optional.of(verifier);
        spark.conf().set("spark.sql.catalog.polaris.token", signed("alice"));
    }

    @Test
    void sqlIsLoggedWithTheUserOfTheToken() {
        spark.sql("SELECT name\nFROM polaris.ns.patients WHERE id = 1").collect();

        assertThat(awaitRecord())
            .contains("user=alice")
            .contains("tables=polaris.ns.patients")
            .contains("status=SUCCEEDED")
            .endsWith("sql=SELECT name FROM polaris.ns.patients WHERE id = 1");
    }

    @Test
    void dataFrameWriteIsLoggedWithoutItsData() throws Exception {
        spark.createDataset(List.of("secret"), Encoders.STRING())
             .selectExpr("42 AS id", "value AS name")
             .writeTo("polaris.ns.patients")
             .append();

        assertThat(awaitRecord())
            .contains("user=alice")
            .contains("tables=polaris.ns.patients")
            .contains("operation=AppendData")
            .doesNotContain("sql=")
            .doesNotContain("secret");
    }

    @Test
    void sqlCallingAUdfIsLoggedWithoutWhatTheUdfReturned() throws Exception {
        spark.udf().register("shout", (UDF1<String, String>) String::toUpperCase, DataTypes.StringType);
        spark.sql("INSERT INTO polaris.ns.patients VALUES (7, 'quiet')").collect();
        forgetRecords();

        List<Row> rows = spark.sql("SELECT shout(name) FROM polaris.ns.patients WHERE id = 7").collectAsList();

        assertThat(rows).extracting(row -> row.getString(0)).containsExactly("QUIET");
        assertThat(awaitRecord())
            .contains("user=alice")
            .contains("tables=polaris.ns.patients")
            .contains("status=SUCCEEDED")
            .endsWith("sql=SELECT shout(name) FROM polaris.ns.patients WHERE id = 7")
            .doesNotContain("QUIET");
    }

    @Test
    void queriesOfNoIcebergTableAreNotLogged() {
        spark.sql("SELECT 1").collect();
        spark.sql("SELECT * FROM polaris.ns.patients").collect();

        assertThat(awaitRecord()).contains("sql=SELECT * FROM polaris.ns.patients");
        assertThat(RecordingListener.records).isEmpty();
    }

    @Test
    void aForgedUnsignedTokenInTheSessionConfigIsRecordedAsUnverified() {
        // The finding's attack input: an alg=none JWT claiming someone else as preferred_username, as the project's
        // own helper builds (jwt() below, matching AuditQueryListenerTest.jwt() in the finding).
        String forged = jwt("{\"sub\":\"1234\",\"preferred_username\":\"victim\"}");
        spark.conf().set("spark.sql.catalog.polaris.token", forged);

        spark.sql("SELECT name FROM polaris.ns.patients WHERE id = 1").collect();

        String record = awaitRecord();
        assertThat(record)
            .contains("user=unverified")
            .contains("tables=polaris.ns.patients")
            .doesNotContain("user=victim")
            .doesNotContain("victim");
    }

    @Test
    void aTokenSignedByAnotherKeyIsRecordedAsUnverified() throws Exception {
        RSAKey foreign = new RSAKeyGenerator(2048).keyID("foreign").generate();
        spark.conf().set("spark.sql.catalog.polaris.token", signedBy("alice", foreign));

        spark.sql("SELECT name FROM polaris.ns.patients WHERE id = 1").collect();

        assertThat(awaitRecord()).contains("user=unverified").doesNotContain("user=alice");
    }

    @Test
    void usernameOfAVerifiedTokenReadsPreferredUsernameElseSubject() throws Exception {
        assertThat(AuditQueryListener.username(signed("alice"), Optional.of(verifier))).isEqualTo("alice");
        assertThat(AuditQueryListener.username(signedWithoutPreferredUsername(), Optional.of(verifier)))
            .isEqualTo("sub-only");
        assertThat(AuditQueryListener.username("not a jwt", Optional.of(verifier))).isEqualTo("unverified");
        assertThat(AuditQueryListener.username(signed("alice"), Optional.empty())).isEqualTo("unverified");
    }

    private static String awaitRecord() {
        await().atMost(10, SECONDS).until(() -> !RecordingListener.records.isEmpty());
        return RecordingListener.records.poll();
    }

    /**
     * An unsigned alg=none JWT, exactly the shape the finding's PoC - and this test's original jwt() helper - builds.
     */
    private static String jwt(String claims) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8)) + "."
               + encoder.encodeToString(claims.getBytes(StandardCharsets.UTF_8)) + ".signature";
    }

    private static String signed(String preferredUsername) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .subject("1234")
            .claim("preferred_username", preferredUsername)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plus(Duration.ofHours(1))))
            .audience(audience)
            .claim("acr", acr)
            .claim("azp", azp)
            .claim("typ", "Bearer")
            .claim("project", List.of(project))
            .build();
        return signedBy(claims, key);
    }

    private static String signedWithoutPreferredUsername() {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .subject("sub-only")
            .issueTime(Date.from(now))
            .audience(audience)
            .claim("acr", acr)
            .claim("azp", azp)
            .claim("typ", "Bearer")
            .claim("project", List.of(project))
            .expirationTime(Date.from(now.plus(Duration.ofHours(1))))
            .build();
        return signedBy(claims, key);
    }

    private static String signedBy(String preferredUsername, RSAKey with) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .subject("1234")
            .claim("preferred_username", preferredUsername)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plus(Duration.ofHours(1))))
            .audience(audience)
            .claim("acr", acr)
            .claim("azp", azp)
            .claim("typ", "Bearer")
            .claim("project", List.of(project))
            .build();
        return signedBy(claims, with);
    }

    private static String signedBy(JWTClaimsSet claims, RSAKey with) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(with.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(with));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
