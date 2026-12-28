package ma.cartati.issuer.card.dto;

import jakarta.validation.constraints.NotBlank;

public record ClassicIssue(@NotBlank String accountId) {}
