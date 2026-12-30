package ma.cartati.issuer.card.jwe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSAEncrypter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.card.security.CardVerificationService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class JweDecryptionTests {
    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");
    private static final String ACTIVE = "a0000000-0000-4000-8000-000000000002";
    private static final String OLD = "a0000000-0000-4000-8000-000000000001";
    private static final String PAN_BODY = "950400010000000";
    private static final String PAN = PAN_BODY + ma.cartati.issuer.card.service.PanLuhn.checkDigit(PAN_BODY);
    private static final String CARD_JSON = "{\"pan\":\"" + PAN
            + "\",\"cvv\":\"007\",\"expiryMonth\":12,\"expiryYear\":2031}";
    private static KeyPair current;
    private static KeyPair previous;

    @TempDir Path directory;

    @BeforeAll
    static void generateFictitiousKeys() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        current = generator.generateKeyPair();
        previous = generator.generateKeyPair();
    }

    @Test
    void verifiesCardThroughTheExistingVerifierAndClearsBuffers() throws Exception {
        UUID card = UUID.randomUUID();
        var verifier = mock(CardVerificationService.class);
        var observed = new java.util.concurrent.atomic.AtomicReference<byte[][]>();
        when(verifier.verify(any(), eq(YearMonth.of(2031, 12)), any())).thenAnswer(invocation -> {
            byte[] pan = invocation.getArgument(0);
            byte[] cvv = invocation.getArgument(2);
            assertThat(Arrays.equals(pan, PAN.getBytes(StandardCharsets.US_ASCII))).isTrue();
            assertThat(Arrays.equals(cvv, new byte[]{'0', '0', '7'})).isTrue();
            observed.set(new byte[][]{pan, cvv});
            return Optional.of(card);
        });
        var service = service(provider(clock(NOW)), verifier);
        var envelope = encrypt(current, ACTIVE, JWEAlgorithm.RSA_OAEP_256, EncryptionMethod.A256GCM, CARD_JSON);
        assertThat(service.verifyCard(envelope, ACTIVE, "95040001", PAN.substring(12))).contains(card);
        assertThat(observed.get()[0]).containsOnly((byte) 0);
        assertThat(observed.get()[1]).containsOnly((byte) 0);
        assertRejected(() -> service.verifyCard(envelope, ACTIVE, "95040001", "9999"));
        assertRejected(() -> service.verifyCard(envelope, ACTIVE, "950400", PAN.substring(12)));
    }

    @Test
    void rejectsAlteredUnknownMismatchedAndWrongKeyEnvelopesWithoutDisclosingThem(CapturedOutput output) throws Exception {
        var service = service(provider(clock(NOW)), mock(CardVerificationService.class));
        var valid = encrypt(current, ACTIVE, JWEAlgorithm.RSA_OAEP_256, EncryptionMethod.A256GCM, CARD_JSON);
        int tagStart = valid.lastIndexOf('.') + 1;
        var altered = valid.substring(0, tagStart) + (valid.charAt(tagStart) == 'A' ? 'B' : 'A')
                + valid.substring(tagStart + 1);
        var wrong = encrypt(previous, ACTIVE, JWEAlgorithm.RSA_OAEP_256, EncryptionMethod.A256GCM, CARD_JSON);
        var unknownKid = "a0000000-0000-4000-8000-000000000003";
        var unknown = encrypt(current, unknownKid, JWEAlgorithm.RSA_OAEP_256, EncryptionMethod.A256GCM, CARD_JSON);
        assertRejected(() -> service.decrypt(altered, ACTIVE));
        assertRejected(() -> service.decrypt(wrong, ACTIVE));
        assertRejected(() -> service.decrypt(unknown, unknownKid));
        var nonUuid = encrypt(current, "unknown", JWEAlgorithm.RSA_OAEP_256, EncryptionMethod.A256GCM, CARD_JSON);
        assertRejected(() -> service.decrypt(nonUuid, "unknown"));
        assertRejected(() -> service.decrypt(valid, OLD));
        assertRejected(() -> service.decrypt("{\"ciphertext\":\"fictional\"}", ACTIVE));
        assertThat(output.getAll()).doesNotContain(PAN, CARD_JSON, valid, wrong, altered);
    }

    @Test
    void enforcesTheV150ExpiryTypesAndBounds() {
        var decoder = new DraftJweCardPayloadDecoder();
        try (var card = decoder.decode(CARD_JSON.getBytes(StandardCharsets.UTF_8))) {
            assertThat(card.expiration()).isEqualTo(YearMonth.of(2031, 12));
        }
        for (String month : new String[]{"0", "13", "\"12\"", "12.0", "null"}) {
            assertRejected(() -> decoder.decode(CARD_JSON.replace("\"expiryMonth\":12",
                    "\"expiryMonth\":" + month).getBytes(StandardCharsets.UTF_8)));
        }
        for (String year : new String[]{"31", "10000", "\"2031\"", "2031.0", "null", "2147483648"}) {
            assertRejected(() -> decoder.decode(CARD_JSON.replace("\"expiryYear\":2031",
                    "\"expiryYear\":" + year).getBytes(StandardCharsets.UTF_8)));
        }
        assertRejected(() -> decoder.decode(CARD_JSON.replace(",\"expiryYear\":2031", "").getBytes(StandardCharsets.UTF_8)));
        assertRejected(() -> decoder.decode(CARD_JSON.getBytes(StandardCharsets.UTF_16)));
        assertRejected(() -> decoder.decode(CARD_JSON.replace("\"expiryYear\":2031",
                "\"expiration\":\"2031-12\"").getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsAlternativeAlgorithmsAndAmbiguousHeaders() throws Exception {
        var service = service(provider(clock(NOW)), mock(CardVerificationService.class));
        var wrongAlg = encrypt(current, ACTIVE, JWEAlgorithm.RSA_OAEP, EncryptionMethod.A256GCM, CARD_JSON);
        var wrongEnc = encrypt(current, ACTIVE, JWEAlgorithm.RSA_OAEP_256, EncryptionMethod.A128GCM, CARD_JSON);
        var valid = encrypt(current, ACTIVE, JWEAlgorithm.RSA_OAEP_256, EncryptionMethod.A256GCM, CARD_JSON);
        String duplicate = "{\"alg\":\"RSA-OAEP-256\",\"enc\":\"A256GCM\",\"kid\":\"" + ACTIVE
                + "\",\"kid\":\"" + ACTIVE + "\"}";
        String badHeader = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(duplicate.getBytes(StandardCharsets.UTF_8));
        assertRejected(() -> service.decrypt(wrongAlg, ACTIVE));
        assertRejected(() -> service.decrypt(wrongEnc, ACTIVE));
        assertRejected(() -> service.decrypt(badHeader + valid.substring(valid.indexOf('.')), ACTIVE));
        assertRejected(() -> new DraftJweCardPayloadDecoder().decode(
                CARD_JSON.replace("\"cvv\":\"007\"", "\"cvv\":7").getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void publishesOnlyTheCurrentPublicKeyAndStopsUsingRetiredKeys() throws Exception {
        var activeClock = clock(NOW);
        var provider = provider(activeClock);
        var keys = new CardEncryptionKeyService(provider, activeClock);
        var response = keys.current();
        var json = new JsonMapper().readTree(new JsonMapper().findAndRegisterModules().writeValueAsBytes(response));
        assertThat(response.keyId()).isEqualTo(ACTIVE);
        assertThat(response.publicKey().kid()).isEqualTo(ACTIVE);
        assertThat(json.path("publicKey").properties()).extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("kty", "n", "e", "kid");
        assertThat(keys.cacheDuration(response)).isEqualTo(Duration.ofMinutes(5));
        assertThat(new CardEncryptionKeyService(provider, clock(NOW.plusSeconds(3570))).cacheDuration(response))
                .isEqualTo(Duration.ofSeconds(30));

        var oldEnvelope = encrypt(previous, OLD, JWEAlgorithm.RSA_OAEP_256, EncryptionMethod.A256GCM, CARD_JSON);
        byte[] decrypted = service(provider, mock(CardVerificationService.class)).decrypt(oldEnvelope, OLD);
        Arrays.fill(decrypted, (byte) 0);
        var afterOverlap = service(provider(clock(NOW.plusSeconds(120))), mock(CardVerificationService.class));
        assertRejected(() -> afterOverlap.decrypt(oldEnvelope, OLD));
    }

    @Test
    void rejectsUndersizedKeysWithoutExposingTheirDetails() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        var path = directory.resolve("weak.der");
        Files.write(path, generator.generateKeyPair().getPrivate().getEncoded());
        var file = new JweProperties.KeyFile(path, NOW.plusSeconds(600), NOW.plusSeconds(900));
        assertThatThrownBy(() -> new JweKeyProvider(new JweProperties(ACTIVE, Map.of(ACTIVE, file)), clock(NOW)))
                .isInstanceOf(IllegalStateException.class).hasMessage("Invalid JWE key configuration").hasNoCause();
    }

    @Test
    void bindsTheLocalKeyRingWithoutEnablingPublicationOrDraftPayload() throws Exception {
        Path key = directory.resolve("configured.der");
        Files.write(key, current.getPrivate().getEncoded());
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(JweConfiguration.class, CardEncryptionKeyController.class)
                .withBean(ma.cartati.issuer.card.config.CardPanProperties.class,
                        () -> new ma.cartati.issuer.card.config.CardPanProperties("95040001"))
                .withBean("bankAccountClock", Clock.class, () -> clock(NOW));
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(JweDecryptionService.class);
            assertThat(context).doesNotHaveBean(CardEncryptionKeyController.class);
        });
        runner.withPropertyValues(
                "issuer.card.jwe.enabled=true",
                "issuer.card.jwe.active-kid=" + ACTIVE,
                "issuer.card.jwe.keys." + ACTIVE + ".private-key-file=" + key,
                "issuer.card.jwe.keys." + ACTIVE + ".expires-at=" + NOW.plusSeconds(3600),
                "issuer.card.jwe.keys." + ACTIVE + ".decrypt-until=" + NOW.plusSeconds(7200))
                .run(context -> {
                    assertThat(context).hasSingleBean(JweDecryptionService.class);
                    assertThat(context).doesNotHaveBean(CardEncryptionKeyController.class);
                    assertThat(context).doesNotHaveBean(JweCardPayloadDecoder.class);
                    assertThat(context.getBean(CardEncryptionKeyService.class).current().keyId()).isEqualTo(ACTIVE);
                });
    }

    private JweKeyProvider provider(Clock clock) throws Exception {
        Path currentFile = directory.resolve("active.der");
        Path previousFile = directory.resolve("previous.der");
        Files.write(currentFile, current.getPrivate().getEncoded());
        Files.write(previousFile, previous.getPrivate().getEncoded());
        return new JweKeyProvider(new JweProperties(ACTIVE, Map.of(
                ACTIVE, new JweProperties.KeyFile(currentFile, NOW.plusSeconds(3600), NOW.plusSeconds(7200)),
                OLD, new JweProperties.KeyFile(previousFile, NOW.minusSeconds(60), NOW.plusSeconds(120)))), clock);
    }

    private static JweDecryptionService service(JweKeyProvider provider, CardVerificationService verifier) {
        var beans = new StaticListableBeanFactory(Map.of("decoder", new DraftJweCardPayloadDecoder(), "verifier", verifier));
        return new JweDecryptionService(provider, beans.getBeanProvider(JweCardPayloadDecoder.class),
                beans.getBeanProvider(CardVerificationService.class), "95040001");
    }

    private static String encrypt(KeyPair pair, String kid, JWEAlgorithm algorithm, EncryptionMethod enc, String body)
            throws Exception {
        var message = new JWEObject(new JWEHeader.Builder(algorithm, enc).keyID(kid).build(), new Payload(body));
        message.encrypt(new RSAEncrypter((RSAPublicKey) pair.getPublic()));
        return message.serialize();
    }

    private static Clock clock(Instant now) {
        return Clock.fixed(now, ZoneOffset.UTC);
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(JweRejectedException.class)
                .hasMessage("Invalid card encryption envelope").hasNoCause();
    }
}
