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
            @Value("${issuer.identity.put-enabled:false}") boolean identityPutEnabled) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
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
        var protectedRoutes = new OrRequestMatcher(readIdentity, writeIdentity, openAccount, listAccounts,
                myAccounts, account, balance, blockAccount, unblockAccount, deposit, operations);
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
                            errors.write(response, HttpStatus.FORBIDDEN);
                        }))
                .authorizeHttpRequests(routes -> {
                    if (environment.matchesProfiles("swagger")) {
                        routes.requestMatchers(
                                paths.matcher(HttpMethod.GET, "/swagger-ui.html"),
                                paths.matcher(HttpMethod.GET, "/swagger-ui/**"),
                                paths.matcher(HttpMethod.GET, "/v3/api-docs"),
                                paths.matcher(HttpMethod.GET, "/v3/api-docs.yaml"),
                                paths.matcher(HttpMethod.GET, "/v3/api-docs/swagger-config")).permitAll();
                    }
                    routes.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                            .requestMatchers(paths.matcher(HttpMethod.GET, "/actuator/health")).permitAll()
                            .requestMatchers(readIdentity).hasRole("AGENT")
                            .requestMatchers(writeIdentity).access(writeAuthorization)
                            .requestMatchers(openAccount, listAccounts, blockAccount, unblockAccount, deposit).hasRole("AGENT")
                            .requestMatchers(myAccounts).hasRole("CLIENT")
                            .requestMatchers(account, balance, operations).hasAnyRole("AGENT", "CLIENT")
                            .anyRequest().denyAll();
                })
                .addFilterBefore(new DelegatedBearerFilter(protectedRoutes, users, errors), AnonymousAuthenticationFilter.class)
                .build();
    }
}
