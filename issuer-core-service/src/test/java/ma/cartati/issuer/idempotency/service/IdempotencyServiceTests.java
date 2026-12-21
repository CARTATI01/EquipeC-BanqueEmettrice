package ma.cartati.issuer.idempotency.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.IsolatedH2IntegrationTest;
import ma.cartati.issuer.common.UniqueConstraint;
import ma.cartati.issuer.idempotency.entity.IdempotencyRecord;
import java.util.concurrent.atomic.AtomicInteger;
import ma.cartati.issuer.idempotency.repository.IdempotencyRecordRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest(properties = "logging.level.ma.cartati.issuer.common.UniqueConstraint=DEBUG")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import(IdempotencyService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ExtendWith(OutputCaptureExtension.class)
class IdempotencyServiceTests extends IsolatedH2IntegrationTest {

    private static final String KEY = "idempotency-test-key";
    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private final String actor = UUID.randomUUID().toString();
    private final String resource = UUID.randomUUID().toString();

    @Autowired
    private IdempotencyService service;

    @Autowired
    private IdempotencyRecordRepository repository;

    @Test
    void storesTheInitialSuccessAndItsSha256Fingerprint() {
        Request request = new Request(actor, "DECISION", resource, KEY, "abc", NOW);
        Response initial = new Response(201, "approved");

        assertThat(service.execute(request, () -> initial)).isEqualTo(initial);
        assertThat(repository.findByActorIdAndOperationTypeAndResourceKeyAndIdempotencyKey(
                actor, "DECISION", resource, KEY).orElseThrow().getRequestHash())
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(service.execute(request, () -> {
            throw new AssertionError("A replay must not invoke the operation");
        })).isEqualTo(initial);
    }

    @Test
    void rejectsReusingTheKeyWithDifferentBusinessData() {
        service.execute(request(actor, "DECISION", resource, "approve"), () -> new Response(200, "approved"));

        assertThatThrownBy(() -> service.execute(request(actor, "DECISION", resource, "reject"), () -> {
            throw new AssertionError("A conflicting request must not invoke the operation");
        })).isInstanceOf(IdempotencyConflictException.class).hasMessage("IDEMPOTENCY_CONFLICT");
    }

    @Test
    void isolatesActorResourceAndOperation() {
        AtomicInteger calls = new AtomicInteger();
        var operation = (java.util.function.Supplier<Response>) () -> new Response(200, "" + calls.incrementAndGet());
        service.execute(request(actor, "DECISION", resource, "approve"), operation);
        service.execute(request(actor + "-other", "DECISION", resource, "approve"), operation);
        service.execute(request(actor, "DECISION", resource + "-other", "approve"), operation);
        service.execute(request(actor, "OTHER", resource, "approve"), operation);

        assertThat(calls.get()).isEqualTo(4);
    }

    @Test
    void enforcesTheContractKeyLengths() {
        for (String invalid : new String[] {null, "x".repeat(15), "x".repeat(129)}) {
            assertThatThrownBy(() -> new Request(actor, "DECISION", resource, invalid, "approve", NOW))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (int valid : new int[] {16, 128}) {
            var request = new Request(actor, "DECISION", resource, "x".repeat(valid), "approve", NOW);
            assertThat(service.execute(request, () -> new Response(200, "approved")).status()).isEqualTo(200);
        }
    }

    @Test
    void doesNotPersistAnOperationThatFails() {
        var request = request(actor, "DECISION", resource, "approve");
        assertThatThrownBy(() -> service.execute(request, () -> new Response(409, "conflict")))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(service.replay(request)).isEmpty();
    }

    @Test
    void recognizesH2ScopeCollisionWithoutLoggingItsValues(CapturedOutput output) {
        String key = "sensitive-h2-log-marker";
        Request request = new Request(actor, "DECISION", resource, key, "approve", NOW);
        service.execute(request, () -> new Response(200, "approved"));

        assertThatThrownBy(() -> repository.saveAndFlush(new IdempotencyRecord(
                actor, "DECISION", resource, key, "a".repeat(64), 200, "approved", NOW)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(failure -> {
                    assertThat(UniqueConstraint.IDEMPOTENCY_SCOPE.matches(failure)).isTrue();
                    assertThat(UniqueConstraint.IDENTITY_CLIENT.matches(failure)).isFalse();
                });

        assertThat(output.getAll()).contains("constraint=IDEMPOTENCY_SCOPE, SQLState=23505")
                .doesNotContain(key, actor, resource, "Unique index or primary key violation");
    }

    private Request request(String actorId, String operation, String resourceId, String canonicalRequest) {
        return new Request(actorId, operation, resourceId, KEY, canonicalRequest, NOW);
    }
}
