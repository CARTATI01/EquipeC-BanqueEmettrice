package ma.cartati.reconciliation.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ma.cartati.reconciliation.compensation.controller.CompensationImportController;
import ma.cartati.reconciliation.compensation.dto.FileReceipt;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;
import ma.cartati.reconciliation.compensation.service.CompensationImportService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = CompensationImportController.class,
        properties = {"reconciliation.switch-jwt.enabled=true", "reconciliation.compensation.integrity.http-enabled=true"})
@Import({CompensationSecurityConfiguration.class, SwitchJwtConfiguration.class})
class SwitchJwtAuthenticationTests {
    private static final String ISSUER = "fictitious-switch";
    private static final String SUBJECT = "fictitious-clearing-service";
    private static final byte[] KEY = new SecureRandom().generateSeed(64);
    private static final String IDEMPOTENCY_KEY = "fictional-import-key";

    @Autowired MockMvc mvc;
    @MockitoBean CompensationImportService imports;
    @MockitoBean ma.cartati.reconciliation.compensation.service.CompensationIntegrityService integrity;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry properties) {
        properties.add("reconciliation.switch-jwt.issuer", () -> ISSUER);
        properties.add("reconciliation.switch-jwt.subject", () -> SUBJECT);
        properties.add("reconciliation.switch-jwt.secret-base64", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Test
    void admitsOnlyAValidTechnicalTokenForTheConfiguredService() throws Exception {
        when(imports.receive(eq(IDEMPOTENCY_KEY), any()))
                .thenReturn(new FileReceipt("fixture", CompensationFileStatus.RECEIVED));
        for (Object audience : List.of("reconciliation-service", List.of("reconciliation-service"))) {
            var claims = validClaims();
            claims.put("aud", audience);
            mvc.perform(request(sign(claims, JWSAlgorithm.HS256, KEY))).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status").value("RECEIVED"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"iss", "sub", "aud", "role", "token_type", "exp"})
    void rejectsTokensMissingARequiredClaim(String claim) throws Exception {
        var claims = validClaims();
        claims.remove(claim);
        mvc.perform(request(sign(claims, JWSAlgorithm.HS256, KEY))).andExpect(status().isUnauthorized());
        verifyNoInteractions(imports);
    }

    @Test
    void rejectsUserTokensWrongAudienceAndWrongSwitchIdentity() throws Exception {
        for (var change : List.of(
                Map.entry("iss", "other-issuer"), Map.entry("sub", "other-subject"),
                Map.entry("role", "ROLE_ADMIN"), Map.entry("token_type", "USER"),
                Map.<String, Object>entry("aud", List.of("issuer-core-service")),
                Map.<String, Object>entry("aud", List.of("reconciliation-service", "issuer-core-service")))) {
            var claims = validClaims();
            claims.put(change.getKey(), change.getValue());
            mvc.perform(request(sign(claims, JWSAlgorithm.HS256, KEY))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(imports);
    }

    @Test
    void rejectsExpiredWronglySignedAndNonHs256TokensWithoutEchoingThem() throws Exception {
        var expired = validClaims();
        expired.put("exp", Date.from(Instant.now().minusSeconds(1)));
        var future = validClaims();
        future.put("nbf", Date.from(Instant.now().plusSeconds(60)));
        for (String token : List.of(sign(expired, JWSAlgorithm.HS256, KEY),
                sign(future, JWSAlgorithm.HS256, KEY),
                sign(validClaims(), JWSAlgorithm.HS256, new SecureRandom().generateSeed(64)),
                sign(validClaims(), JWSAlgorithm.HS384, KEY))) {
            var response = mvc.perform(request(token)).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED")).andReturn().getResponse();
            assertThat(response.getContentAsString().contains(token)).isFalse();
        }
        verifyNoInteractions(imports);
    }

    @Test
    void staysDisabledByDefaultAndRejectsIncompleteOrWeakConfigurationAtStartup() {
        var context = new ApplicationContextRunner().withUserConfiguration(SwitchJwtConfiguration.class);
        context.run(result -> assertThat(result).doesNotHaveBean(CompensationSwitchAuthenticator.class));
        var enabled = context.withPropertyValues("reconciliation.switch-jwt.enabled=true");
        enabled.run(result -> assertThat(result.getStartupFailure())
                .hasRootCauseMessage("Incomplete or invalid Switch JWT configuration"));
        enabled.withPropertyValues("reconciliation.switch-jwt.issuer=" + ISSUER,
                "reconciliation.switch-jwt.subject=" + SUBJECT,
                "reconciliation.switch-jwt.secret-base64=AA==")
                .run(result -> assertThat(result.getStartupFailure())
                        .hasRootCauseMessage("Incomplete or invalid Switch JWT configuration"));
    }

    private static Map<String, Object> validClaims() {
        var claims = new LinkedHashMap<String, Object>();
        claims.put("iss", ISSUER);
        claims.put("sub", SUBJECT);
        claims.put("aud", List.of("reconciliation-service"));
        claims.put("role", "ROLE_SWITCH");
        claims.put("token_type", "SERVICE");
        claims.put("exp", Date.from(Instant.now().plusSeconds(300)));
        return claims;
    }

    private static String sign(Map<String, Object> claims, JWSAlgorithm algorithm, byte[] key) throws JOSEException {
        var builder = new JWTClaimsSet.Builder();
        claims.forEach(builder::claim);
        var jwt = new SignedJWT(new JWSHeader(algorithm), builder.build());
        jwt.sign(new MACSigner(key));
        return jwt.serialize();
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String token) {
        return post("/api/compensation/files").contentType("application/json")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", IDEMPOTENCY_KEY)
                .header("X-Correlation-ID", "fictional-correlation")
                .header("X-Switch-Timestamp", "2026-12-30T12:00:00Z")
                .header("X-Switch-Checksum", "fictional-checksum")
                .header("X-Switch-Signature", "fictional-signature")
                .content("{\"fileId\":\"fixture\",\"businessDate\":\"2026-12-30\",\"entries\":[]}");
    }
}
