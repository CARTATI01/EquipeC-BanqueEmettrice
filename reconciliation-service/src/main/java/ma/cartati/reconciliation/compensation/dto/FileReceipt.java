package ma.cartati.reconciliation.compensation.dto;

import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;

public record FileReceipt(String fileId, CompensationFileStatus status) {}
