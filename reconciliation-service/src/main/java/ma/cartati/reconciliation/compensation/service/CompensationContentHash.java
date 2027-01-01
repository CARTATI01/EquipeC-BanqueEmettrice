package ma.cartati.reconciliation.compensation.service;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;

final class CompensationContentHash {
    private CompensationContentHash() {}

    static String key(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(("CARTATI/COMPENSATION/KEY/1\n" + value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Compensation fingerprint unavailable");
        }
    }

    static String of(CompensationFile file) {
        return of(contentOf(file));
    }

    static CompensationImportRequest contentOf(CompensationFile file) {
        return new CompensationImportRequest(file.getFileId(), file.getBusinessDate(),
                file.getEntries().stream().map(entry -> new CompensationImportRequest.Entry(entry.getOperationId(),
                        entry.getTransactionId(), entry.getAmount().movePointRight(2).longValueExact(),
                        entry.getCurrency(), entry.getType())).toList());
    }

    static String of(CompensationImportRequest request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                write(out, "CARTATI/COMPENSATION/1");
                write(out, request.fileId());
                out.writeLong(request.businessDate().toEpochDay());
                out.writeInt(request.entries().size());
                for (var entry : request.entries()) {
                    write(out, entry.operationId());
                    write(out, entry.transactionId());
                    out.writeLong(entry.amount());
                    write(out, entry.currency());
                    write(out, entry.type().name());
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException | IOException failure) {
            throw new IllegalStateException("Compensation fingerprint unavailable");
        }
    }

    private static void write(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }
}
