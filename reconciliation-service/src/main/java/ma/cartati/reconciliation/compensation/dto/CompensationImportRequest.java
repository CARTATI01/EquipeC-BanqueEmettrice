package ma.cartati.reconciliation.compensation.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;

public record CompensationImportRequest(
        @NotBlank @JsonDeserialize(using = StrictString.class) String fileId,
        @NotNull @JsonDeserialize(using = StrictDate.class) LocalDate businessDate,
        @NotNull List<@NotNull @Valid Entry> entries) {

    public record Entry(
            @NotBlank @JsonDeserialize(using = StrictString.class) String operationId,
            @NotBlank @JsonDeserialize(using = StrictString.class) String transactionId,
            @NotNull @PositiveOrZero @JsonDeserialize(using = StrictLong.class) Long amount,
            @NotNull @Size(min = 3, max = 3) @JsonDeserialize(using = StrictString.class) String currency,
            @NotNull @JsonDeserialize(using = StrictEntryType.class) CompensationEntryType type) {}

    public static final class StrictString extends StdDeserializer<String> {
        public StrictString() { super(String.class); }
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return (String) context.handleUnexpectedToken(String.class, parser);
            }
            return parser.getText();
        }
    }

    public static final class StrictDate extends StdDeserializer<LocalDate> {
        public StrictDate() { super(LocalDate.class); }
        @Override
        public LocalDate deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            String date = new StrictString().deserialize(parser, context);
            if (!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                return context.reportInputMismatch(LocalDate.class, "Invalid ISO business date");
            }
            try {
                return LocalDate.parse(date);
            } catch (java.time.format.DateTimeParseException failure) {
                return context.reportInputMismatch(LocalDate.class, "Invalid ISO business date");
            }
        }
    }

    public static final class StrictLong extends StdDeserializer<Long> {
        public StrictLong() { super(Long.class); }
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return (Long) context.handleUnexpectedToken(Long.class, parser);
            }
            return parser.getLongValue();
        }
    }

    public static final class StrictEntryType extends StdDeserializer<CompensationEntryType> {
        public StrictEntryType() { super(CompensationEntryType.class); }

        @Override
        public CompensationEntryType deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            String value = new StrictString().deserialize(parser, context);
            try {
                return CompensationEntryType.valueOf(value);
            } catch (IllegalArgumentException failure) {
                return context.reportInputMismatch(CompensationEntryType.class, "Invalid compensation operation type");
            }
        }
    }
}
