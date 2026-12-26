package ma.cartati.issuer.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.common.HttpInputs;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;

record AccountAccessDenialAudit(AuditEventWriter audit, RequestMatcher opening, RequestMatcher listing,
                                RequestMatcher personal, RequestMatcher account, RequestMatcher balance,
                                RequestMatcher block, RequestMatcher unblock, RequestMatcher operations) {

    void record(HttpServletRequest request) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserProfile actor)) {
            return;
        }
        if (opening.matches(request)) {
            // A pre-MVC denial must not consume or record the request body.
            audit.recordFailedAttempt(AuditAction.ACCOUNT_OPENING, actor.id(), null, AuditReasonCode.BUSINESS_RULE_REJECTED);
        } else if (personal.matches(request)) {
            audit.recordConsultation(AuditAction.ACCOUNT_LIST_VIEW, actor.id(), false);
        } else if (listing.matches(request)) {
            audit.recordConsultation(AuditAction.ACCOUNT_LIST_VIEW, target(request.getParameter("clientId"), actor.id()), false);
        } else {
            var detail = account.matcher(request);
            var funds = balance.matcher(request);
            var blocking = block.matcher(request);
            var unblocking = unblock.matcher(request);
            var history = operations.matcher(request);
            if (detail.isMatch()) {
                audit.recordConsultation(AuditAction.ACCOUNT_VIEW, target(detail.getVariables().get("id"), actor.id()), false);
            } else if (funds.isMatch()) {
                audit.recordConsultation(AuditAction.ACCOUNT_BALANCE_VIEW, target(funds.getVariables().get("id"), actor.id()), false);
            } else if (history.isMatch()) {
                audit.recordConsultation(AuditAction.ACCOUNT_OPERATIONS_VIEW, target(history.getVariables().get("id"), actor.id()), false);
            } else if (blocking.isMatch()) {
                recordStatusDenial(AuditAction.ACCOUNT_BLOCKING, blocking, actor.id());
            } else if (unblocking.isMatch()) {
                recordStatusDenial(AuditAction.ACCOUNT_UNBLOCKING, unblocking, actor.id());
            }
        }
    }

    private void recordStatusDenial(AuditAction action, RequestMatcher.MatchResult match, UUID actor) {
        audit.recordFailedAttempt(action, target(match.getVariables().get("id"), actor), null,
                AuditReasonCode.BUSINESS_RULE_REJECTED);
    }

    private static UUID target(String value, UUID actor) {
        return value != null && value.matches(HttpInputs.UUID_FORMAT) ? HttpInputs.uuid(value) : actor;
    }
}
