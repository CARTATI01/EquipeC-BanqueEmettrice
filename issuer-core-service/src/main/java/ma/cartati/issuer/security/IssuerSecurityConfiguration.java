package ma.cartati.issuer.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.integration.UserServiceClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

@Configuration(proxyBeanMethods = false)
class IssuerSecurityConfiguration {

    @Bean
    SecurityFilterChain issuerSecurity(HttpSecurity http, UserServiceClient users, ObjectMapper mapper,
            AuditEventWriter audit, Environment environment,
            @Value("${issuer.identity.put-enabled:false}") boolean identityPutEnabled,
            @Value("${issuer.card.reveal.enabled:false}") boolean revealEnabled,
            @Value("${issuer.card.reveal.allow-isolated-http:false}") boolean revealHttp) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
        var switchRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.POST, "/api/authorizations"),
                paths.matcher(HttpMethod.POST, "/api/authorizations/{transactionId}/otp"),
                paths.matcher(HttpMethod.GET, "/api/card-encryption-keys/current"),
                paths.matcher(HttpMethod.POST, "/api/transactions/{transactionId}/capture"),
                paths.matcher(HttpMethod.POST, "/api/transactions/{transactionId}/reversal"),
                paths.matcher(HttpMethod.POST, "/api/transactions/{transactionId}/refunds"));
        var switchTokens = new SwitchJwtTokenValidator(environment.getProperty("JWT_SECRET"),
                environment.getProperty("issuer.switch.jwt.encoding", "UTF-8"), java.time.Clock.systemUTC());
        var readIdentity = paths.matcher(HttpMethod.GET, "/api/clients/{id}/identity");
        var writeIdentity = paths.matcher(HttpMethod.PUT, "/api/clients/{id}/identity");
        var openAccount = paths.matcher(HttpMethod.POST, "/api/accounts");
        var listAccounts = paths.matcher(HttpMethod.GET, "/api/accounts");
        var myAccounts = paths.matcher(HttpMethod.GET, "/api/accounts/me");
        var account = paths.matcher(HttpMethod.GET, "/api/accounts/{id}");
        var balance = paths.matcher(HttpMethod.GET, "/api/accounts/{id}/balance");
        var operations = paths.matcher(HttpMethod.GET, "/api/accounts/{id}/operations");
        var blockAccount = paths.matcher(HttpMethod.PATCH, "/api/accounts/{id}/block");
        var unblockAccount = paths.matcher(HttpMethod.PATCH, "/api/accounts/{id}/unblock");
        var deposit = paths.matcher(HttpMethod.POST, "/api/accounts/{id}/deposits");
        var issueClassic = paths.matcher(HttpMethod.POST, "/api/cards/classic");
        var issuePrepaid = paths.matcher(HttpMethod.POST, "/api/cards/prepaid");
        var issueVirtual = paths.matcher(HttpMethod.POST, "/api/cards/virtual");
        var myCards = paths.matcher(HttpMethod.GET, "/api/cards/me");
        var listCards = paths.matcher(HttpMethod.GET, "/api/cards");
        var card = paths.matcher(HttpMethod.GET, "/api/cards/{id}");
        var prepaidBalance = paths.matcher(HttpMethod.GET, "/api/cards/{id}/prepaid-balance");
        var recharge = paths.matcher(HttpMethod.POST, "/api/cards/{id}/recharges");
        var opposeCard = paths.matcher(HttpMethod.POST, "/api/cards/{id}/block");
        var closeCard = paths.matcher(HttpMethod.POST, "/api/cards/{id}/closure");
        var revealRequest = paths.matcher(HttpMethod.POST, "/api/cards/{id}/sensitive-details/requests");
        var revealConsume = paths.matcher(HttpMethod.POST, "/api/cards/{id}/sensitive-details/requests/{requestId}/consume");
        var revealRoutes = new OrRequestMatcher(revealRequest, revealConsume);
        var auditList = paths.matcher(HttpMethod.GET, "/api/audit/events");
        var auditDetail = paths.matcher(HttpMethod.GET, "/api/audit/events/{id}");
        var protectedRoutes = new OrRequestMatcher(auditList, auditDetail, readIdentity, writeIdentity, openAccount, listAccounts,
                myAccounts, account, balance, blockAccount, unblockAccount, deposit, operations, issueClassic, issuePrepaid,
                recharge, issueVirtual, myCards, listCards, card, prepaidBalance, opposeCard, closeCard);
        var deniedCards = new CardAccessDenialAudit(audit, myCards, listCards, card, prepaidBalance);
        var deniedAccounts = new AccountAccessDenialAudit(audit, openAccount, listAccounts, myAccounts, account, balance,
                blockAccount, unblockAccount, operations);
        AuthorizationManager<RequestAuthorizationContext> writeAuthorization = identityPutEnabled
                ? AuthorityAuthorizationManager.hasRole("AGENT")
                : (authentication, request) -> new AuthorizationDecision(false);
        var errors = new SecurityErrorResponse(mapper);

        return http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, failure) ->
                                errors.write(response, HttpStatus.UNAUTHORIZED))
                        .accessDeniedHandler((request, response, failure) -> {
                            deniedAccounts.record(request);
                            deniedCards.record(request);
                            errors.write(response, HttpStatus.FORBIDDEN);
                        }))
                .authorizeHttpRequests(routes -> {
                    var clientOnly = AuthorityAuthorizationManager.<RequestAuthorizationContext>hasRole("CLIENT");
                    routes.requestMatchers(revealRoutes).access((authentication, context) ->
                            new AuthorizationDecision(revealEnabled && (context.getRequest().isSecure() || revealHttp)
                                    && clientOnly.authorize(authentication, context).isGranted()));
                    if (environment.matchesProfiles("swagger")) {
                        routes.requestMatchers(
                                paths.matcher(HttpMethod.GET, "/swagger-ui.html"),
                                paths.matcher(HttpMethod.GET, "/swagger-ui/**"),
                                paths.matcher(HttpMethod.GET, "/v3/api-docs"),
                                paths.matcher(HttpMethod.GET, "/v3/api-docs.yaml"),
                                paths.matcher(HttpMethod.GET, "/v3/api-docs/swagger-config")).permitAll();
                    }
                    routes.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                            .requestMatchers(switchRoutes).hasAuthority(SwitchJwtTokenValidator.ROLE)
                            .requestMatchers(paths.matcher(HttpMethod.GET, "/actuator/health")).permitAll()
                            .requestMatchers(auditList, auditDetail).hasRole("ADMIN")
                            .requestMatchers(readIdentity).hasRole("AGENT")
                            .requestMatchers(writeIdentity).access(writeAuthorization)
                            .requestMatchers(openAccount, listAccounts, blockAccount, unblockAccount, deposit,
                                    issueClassic, issuePrepaid, recharge, listCards, closeCard)
                            .hasRole("AGENT")
                            .requestMatchers(myAccounts, issueVirtual, myCards).hasRole("CLIENT")
                            .requestMatchers(account, balance, operations, card, prepaidBalance, opposeCard)
                            .hasAnyRole("AGENT", "CLIENT")
                            .anyRequest().denyAll();
                })
                .addFilterBefore(new SwitchJwtAuthenticationFilter(switchRoutes, switchTokens, errors),
                        AnonymousAuthenticationFilter.class)
                .addFilterBefore(new DelegatedBearerFilter(request -> protectedRoutes.matches(request)
                        || (revealEnabled && (request.isSecure() || revealHttp) && revealRoutes.matches(request)),
                        users, errors), AnonymousAuthenticationFilter.class)
                .build();
    }
}
