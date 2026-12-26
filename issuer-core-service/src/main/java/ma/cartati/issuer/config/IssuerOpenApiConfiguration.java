package ma.cartati.issuer.config;

import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import ma.cartati.issuer.common.HttpInputs;
import ma.cartati.issuer.exception.ApiError;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("swagger")
class IssuerOpenApiConfiguration {

    @Bean
    OpenAPI issuerOpenApi() {
        var components = new Components().addSecuritySchemes("bearerAuth",
                new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"));
        return new OpenAPI().components(components)
                .info(new Info().title("CARTATI — Banque émettrice").version("0.2.0-draft"))
                .addServersItem(new Server().url("/"))
                .addTagsItem(new Tag().name("Identity Verification"))
                .addTagsItem(new Tag().name("Bank Accounts"))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }

    @Bean
    OpenApiCustomizer issuerOperations(@Value("${issuer.identity.put-enabled:false}") boolean identityPutEnabled) {
        return api -> {
            ModelConverters.getInstance().read(ApiError.class).forEach(api.getComponents()::addSchemas);
            var paths = api.getPaths();
            var identityPath = paths.get("/api/clients/{id}/identity");
            var identity = identityPath.getGet();
            identity.setOperationId("get_api_clients__id__identity");
            describe(identity, "Identity Verification", "Consulter la vérification d'identité",
                    "AGENT. Renvoie UNVERIFIED si le client existe et n'a pas de décision.");
            error(identity, "404", "CLIENT_NOT_FOUND");
            error(identity, "500", "INTERNAL_ERROR, IDENTITY_PERSISTENCE_ERROR");
            if (identityPutEnabled) {
                documentIdentityDecision(identityPath.getPut());
            } else {
                identityPath.setPut(null);
            }

            var accounts = paths.get("/api/accounts");
            var open = accounts.getPost();
            bankOperation(open, "Ouvrir un compte", "AGENT. Client actif et identité vérifiée. "
                    + "Le solde initial est nul. La clé est propre à l'agent et à l'ouverture de compte. "
                    + "Un rejeu pour le même client restitue la réponse initiale. "
                    + "Réutiliser la clé pour un autre client entraîne un conflit.");
            error(open, "404", "CLIENT_NOT_FOUND");
            error(open, "409", "CLIENT_NOT_ACTIVE, IDENTITY_NOT_VERIFIED, IDEMPOTENCY_CONFLICT");
            error(open, "415", "UNSUPPORTED_MEDIA_TYPE");

            bankOperation(accounts.getGet(), "Lister les comptes d'un client", "AGENT.");
            error(accounts.getGet(), "404", "CLIENT_NOT_FOUND");
            bankOperation(paths.get("/api/accounts/me").getGet(), "Lister mes comptes",
                    "CLIENT. La liste peut être vide.");
            var account = paths.get("/api/accounts/{id}").getGet();
            var balance = paths.get("/api/accounts/{id}/balance").getGet();
            bankOperation(account, "Consulter un compte", "AGENT ou CLIENT propriétaire.");
            bankOperation(balance, "Consulter le solde d'un compte", "AGENT ou CLIENT propriétaire.");
            for (var operation : List.of(account, balance)) {
                error(operation, "404", "ACCOUNT_NOT_FOUND (compte absent ou hors périmètre)");
            }
            for (var operation : List.of(account, balance, accounts.getGet(), paths.get("/api/accounts/me").getGet())) {
                error(operation, "503", "USER_SERVICE_UNAVAILABLE, ACCOUNT_READ_UNAVAILABLE, ACCOUNT_OPERATION_UNAVAILABLE");
            }

            var operations = paths.get("/api/accounts/{id}/operations").getGet();
            bankOperation(operations, "Consulter l'historique des opérations",
                    "AGENT ou CLIENT propriétaire. Mouvements définitifs, de la date la plus récente à la plus ancienne. "
                    + "À date égale, ordre décroissant des identifiants internes. Les dates sont en UTC.");
            error(operations, "404", "ACCOUNT_NOT_FOUND (compte absent ou hors périmètre)");
            error(operations, "503", "USER_SERVICE_UNAVAILABLE, ACCOUNT_READ_UNAVAILABLE");
            var deposit = paths.get("/api/accounts/{id}/deposits").getPost();
            bankOperation(deposit, "Effectuer un dépôt simulé",
                    "AGENT. Nouveau dépôt sur un compte ACTIVE. Avec le même agent, compte, operationId et montant, "
                    + "le succès historique est restitué même avec une nouvelle clé, y compris sur un compte bloqué ou clôturé.");
            deposit.getResponses().get("201").setDescription("Dépôt enregistré ou succès historique rejoué.");
            error(deposit, "404", "ACCOUNT_NOT_FOUND");
            error(deposit, "409", "ACCOUNT_BLOCKED, ACCOUNT_CLOSED, DEPOSIT_BALANCE_LIMIT_EXCEEDED, IDEMPOTENCY_CONFLICT");
            error(deposit, "415", "UNSUPPORTED_MEDIA_TYPE");
            statusChange(paths.get("/api/accounts/{id}/block").getPatch(), "Bloquer un compte",
                    "ACTIVE", "BLOCKED", "ACCOUNT_ALREADY_BLOCKED", "OPERATIONAL_REVIEW");
            statusChange(paths.get("/api/accounts/{id}/unblock").getPatch(), "Débloquer un compte",
                    "BLOCKED", "ACTIVE", "ACCOUNT_ALREADY_ACTIVE", "REVIEW_COMPLETED");
            Schema<?> statusChange = api.getComponents().getSchemas().get("AccountStatusChange");
            var status = new StringSchema();
            status.setEnum(List.of("ACTIVE", "BLOCKED"));
            status.setDescription("Statut historique du succès initial.");
            statusChange.addProperty("status", status);

            Schema<?> request = api.getComponents().getSchemas().get("OpenAccountRequest");
            uuid(request.getProperties().get("clientId"));
            currency(request.getProperties().get("currency"));
            for (String name : List.of("AccountResponse", "BalanceResponse", "IdentityResponse", "ApiError",
                    "AccountStatusChange")) {
                Schema<?> response = api.getComponents().getSchemas().get(name);
                response.setRequired(List.copyOf(response.getProperties().keySet()));
            }
            for (String name : List.of("AccountResponse", "BalanceResponse")) {
                Schema<?> response = api.getComponents().getSchemas().get(name);
                var properties = response.getProperties();
                currency(properties.get("currency"));
                cents(properties.get("balance"), "Solde comptable", 100000L);
                cents(properties.get("reservedAmount"), "Montant réservé", 70000L);
                cents(properties.get("availableBalance"), "Solde disponible", 30000L);
            }
        };
    }

    private static void documentIdentityDecision(Operation operation) {
        operation.setOperationId("put_api_clients__id__identity");
        operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
        describe(operation, "Identity Verification", "Décider de la vérification d'identité",
                "AGENT uniquement. Le client doit exister et avoir le rôle CLIENT. "
                + "UNVERIFIED permet VERIFIED ou REJECTED; REJECTED permet VERIFIED. "
                + "Même agent, client, clé et statut : le succès initial est rejoué même si le statut courant "
                + "a changé. Les erreurs ne sont pas mémorisées.");
        operation.getParameters().stream().filter(parameter -> HttpInputs.IDEMPOTENCY_KEY.equals(parameter.getName()))
                .forEach(parameter -> parameter.getSchema().example("example-identity-decision-001"));
        operation.getResponses().get("200").setDescription("Décision enregistrée ou succès historique rejoué.");
        error(operation, "400", "INVALID_REQUEST (UUID, corps, clé ou rôle de la cible invalide)");
        error(operation, "404", "CLIENT_NOT_FOUND");
        error(operation, "409", "INVALID_IDENTITY_TRANSITION, IDENTITY_DECISION_CONFLICT, IDEMPOTENCY_CONFLICT");
        error(operation, "415", "UNSUPPORTED_MEDIA_TYPE");
        error(operation, "500", "INTERNAL_ERROR, IDENTITY_PERSISTENCE_ERROR");
    }

    private static void statusChange(Operation operation, String summary, String from, String to,
                                     String already, String reasonExample) {
        describe(operation, "Bank Accounts", summary, "AGENT. Transition " + from + " vers " + to
                + ". Les soldes, réservations, statut du titulaire et cartes restent inchangés. Déblocage manuel. "
                + "Même agent, opération, compte, clé et motif : restitue le résultat initial, même si le statut "
                + "a changé depuis, sans nouvelle transition ni nouvel audit de succès. Un motif différent sous "
                + "la même clé donne IDEMPOTENCY_CONFLICT. Les erreurs ne sont pas mémorisées.");
        operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
        operation.getParameters().stream().filter(parameter -> HttpInputs.IDEMPOTENCY_KEY.equals(parameter.getName()))
                .forEach(parameter -> parameter.getSchema().example("example-account-status-001"));
        operation.getRequestBody().getContent().get("application/json").setExample(Map.of("reason", reasonExample));
        var success = operation.getResponses().get("200");
        success.setDescription("Transition réussie ou rejeu du résultat initial.");
        success.getContent().get("application/json").setExample(Map.of(
                "accountId", "00000000-0000-4000-8000-000000000001", "status", to));
        error(operation, "404", "ACCOUNT_NOT_FOUND");
        error(operation, "409", already + ", ACCOUNT_CLOSED, IDEMPOTENCY_CONFLICT");
        error(operation, "415", "UNSUPPORTED_MEDIA_TYPE");
    }

    private static void bankOperation(Operation operation, String summary, String description) {
        describe(operation, "Bank Accounts", summary, description + " Devise MAD. Montants en centimes.");
    }

    private static void describe(Operation operation, String tag, String summary, String description) {
        operation.setTags(List.of(tag));
        operation.setSummary(summary);
        operation.setDescription(description);
        if (operation.getParameters() != null) {
            operation.getParameters().forEach(parameter -> {
                switch (parameter.getName()) {
                    case "id", "clientId" -> uuid(parameter.getSchema());
                    case HttpInputs.IDEMPOTENCY_KEY -> {
                        parameter.setDescription("Obligatoire, une seule occurrence. Réutiliser la même valeur pour rejouer la demande.");
                        parameter.getSchema().minLength(16).maxLength(128).example("example-open-account-001");
                    }
                    default -> { }
                }
            });
        }
        error(operation, "400", "INVALID_REQUEST");
        error(operation, "401", "AUTHENTICATION_REQUIRED");
        error(operation, "403", "ACCESS_DENIED");
        error(operation, "406", "NOT_ACCEPTABLE");
        error(operation, "500", "INTERNAL_ERROR");
        error(operation, "503", "USER_SERVICE_UNAVAILABLE, ACCOUNT_OPERATION_UNAVAILABLE");
    }

    private static void uuid(Schema<?> schema) {
        schema.format("uuid").pattern(HttpInputs.UUID_FORMAT).example("00000000-0000-4000-8000-000000000001");
    }

    private static void currency(Schema<?> schema) {
        schema.pattern("^MAD$").example("MAD");
    }

    private static void cents(Schema<?> schema, String description, long example) {
        schema.description(description + " en centimes.").minimum(BigDecimal.ZERO).example(example);
    }

    private static void error(Operation operation, String status, String codes) {
        var json = new MediaType().schema(new Schema<>().$ref("#/components/schemas/ApiError"));
        operation.getResponses().addApiResponse(status, new ApiResponse().description(codes)
                .content(new Content().addMediaType("application/json", json)));
    }
}
