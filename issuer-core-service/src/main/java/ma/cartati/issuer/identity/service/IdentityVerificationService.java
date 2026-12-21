package ma.cartati.issuer.identity.service;

import java.time.Clock;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.common.UniqueConstraint;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import ma.cartati.issuer.identity.enums.IdentityStatus;
import ma.cartati.issuer.identity.repository.IdentityVerificationRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

/**
 * Internal service. Runtime wiring requires trusted adapters for both identity ports.
 */
public class IdentityVerificationService {

    private final AuthenticatedIdentityContext authentication;
    private final IdentityUserDirectory users;
    private final IdentityVerificationRepository repository;
    private final IdentityVerificationDecisionWriter writer;
    private final IdempotencyService idempotency;
    private final Clock clock;

    IdentityVerificationService(
            AuthenticatedIdentityContext authentication, IdentityUserDirectory users,
            IdentityVerificationRepository repository, IdentityVerificationDecisionWriter writer,
            IdempotencyService idempotency, Clock clock) {
        this.authentication = Objects.requireNonNull(authentication);
        this.users = Objects.requireNonNull(users);
        this.repository = Objects.requireNonNull(repository);
        this.writer = Objects.requireNonNull(writer);
        this.idempotency = Objects.requireNonNull(idempotency);
        this.clock = Objects.requireNonNull(clock);
    }

    public Result consult(UUID clientId) {
        requireAgent();
        requireClient(clientId);
        IdentityStatus status = repository.findByClientId(clientId)
                .map(IdentityVerification::getStatus)
                .orElse(IdentityStatus.UNVERIFIED);
        return new Result(clientId, status);
    }

    public Result decide(UUID clientId, IdentityStatus decision, String idempotencyKey) {
        UUID agentId = requireAgent();
        Objects.requireNonNull(decision, "decision");
        if (decision == IdentityStatus.UNVERIFIED) {
            throw new IllegalArgumentException("UNVERIFIED is not a decision");
        }
        requireClient(clientId);
        Request request = new Request(agentId.toString(), "IDENTITY_VERIFICATION_DECISION",
                clientId.toString(), idempotencyKey, "status=" + decision.name(), clock.instant());
        Response response;
        try {
            response = idempotency.execute(request, () -> {
                writer.record(clientId, decision, agentId, request.createdAt());
                return new Response(200, decision.name());
            });
        } catch (InvalidTransitionException failure) {
            response = idempotency.replay(request).orElseThrow(() -> failure);
        } catch (OptimisticLockingFailureException conflict) {
            response = idempotency.replay(request).orElseThrow(() -> new DecisionConflictException(clientId, conflict));
        } catch (DataIntegrityViolationException failure) {
            if (!UniqueConstraint.IDENTITY_CLIENT.matches(failure)) {
                throw failure;
            }
            response = idempotency.replay(request).orElseThrow(() -> new DecisionConflictException(clientId, failure));
        }
        return new Result(clientId, IdentityStatus.valueOf(response.snapshot()));
    }

    private UUID requireAgent() {
        return authentication.currentActor()
                .filter(actor -> "AGENT".equals(actor.role()))
                .map(AuthenticatedIdentityContext.Actor::id)
                .orElseThrow(() -> new SecurityException("An authenticated AGENT is required"));
    }

    private void requireClient(UUID clientId) {
        Objects.requireNonNull(clientId, "clientId");
        String role = users.findRoleById(clientId)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + clientId));
        if (!"CLIENT".equals(role)) {
            throw new IllegalArgumentException("Identity verification requires a CLIENT");
        }
    }

    public record Result(UUID clientId, IdentityStatus status) {
    }

    public static final class InvalidTransitionException extends IllegalStateException {
        InvalidTransitionException(IllegalStateException cause) {
            super(cause.getMessage(), cause);
        }
    }

    public static final class DecisionConflictException extends RuntimeException {
        private DecisionConflictException(UUID clientId, RuntimeException cause) {
            super("Concurrent identity verification decision for client " + clientId, cause);
        }
    }
}
