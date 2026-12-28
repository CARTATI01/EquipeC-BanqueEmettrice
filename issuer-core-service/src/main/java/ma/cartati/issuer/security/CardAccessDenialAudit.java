package ma.cartati.issuer.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.common.HttpInputs;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;

record CardAccessDenialAudit(AuditEventWriter audit, RequestMatcher personal, RequestMatcher listing,
                             RequestMatcher card, RequestMatcher balance) {
    void record(HttpServletRequest request) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserProfile actor)) {
            return;
        }
        if (personal.matches(request)) {
            audit.recordConsultation(AuditAction.CARD_LIST_VIEW, actor.id(), false);
        } else if (listing.matches(request)) {
            audit.recordConsultation(AuditAction.CARD_LIST_VIEW, target(request.getParameter("clientId"), actor.id()), false);
        } else {
            var detail = card.matcher(request);
            var prepaid = balance.matcher(request);
            if (detail.isMatch()) {
                audit.recordConsultation(AuditAction.CARD_VIEW, target(detail.getVariables().get("id"), actor.id()), false);
            } else if (prepaid.isMatch()) {
                audit.recordConsultation(AuditAction.CARD_PREPAID_BALANCE_VIEW,
                        target(prepaid.getVariables().get("id"), actor.id()), false);
            }
        }
    }

    private static UUID target(String value, UUID actor) {
        return value != null && value.matches(HttpInputs.UUID_FORMAT) ? HttpInputs.uuid(value) : actor;
    }
}
