package ma.cartati.issuer.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.ledger.controller.InternalLedgerController;
import ma.cartati.issuer.ledger.dto.ReconciliationLedgerEntry;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.ledger.repository.ReconciliationLedgerReader;
import ma.cartati.issuer.ledger.service.LedgerBusinessDay;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InternalLedgerControllerTests {
    private static final String PATH = "/api/internal/ledger";
    private final ReconciliationLedgerReader reader = mock(ReconciliationLedgerReader.class);
    private final Instant start = Instant.parse("2026-12-29T22:00:00Z");
    private final Instant end = Instant.parse("2026-12-30T22:00:00Z");

    @Test
    void validatesRequiredDateAndHeaderAndFailsClosedWithoutCalendar() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new InternalLedgerController(reader, Optional.empty())).build();
        mvc.perform(get(PATH).param("businessDate","2026-12-30")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).header("X-Correlation-ID","abc")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("businessDate","2026-02-30").header("X-Correlation-ID","abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("businessDate","2026-12-30").header("X-Correlation-ID","abc"))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(reader);
    }

    @Test
    void serializedLedgerMatchesInternalContract() throws Exception {
        var module = Path.of(System.getProperty("basedir", ".")).toAbsolutePath();
        var root = Files.isDirectory(module.resolve("contracts")) ? module : module.getParent();
        var spec = new YAMLMapper().readTree(root.resolve("contracts/equipe-c-internal-openapi.yaml").toFile());
        var operation = spec.path("paths").path(PATH).path("get");
        assertThat(operation.at("/responses/200/content/application~1json/schema/items/$ref").asText())
                .isEqualTo("#/components/schemas/ReconciliationLedgerEntry");
        var schema = spec.at("/components/schemas/ReconciliationLedgerEntry");
        LedgerBusinessDay calendar = day -> new LedgerBusinessDay.Window(start, end);
        var mvc = MockMvcBuilders.standaloneSetup(new InternalLedgerController(reader, Optional.of(calendar))).build();
        when(reader.read(start, end)).thenReturn(List.of(new ReconciliationLedgerEntry("refund-1",
                LedgerEntryType.REFUND, LedgerDirection.CREDIT, 123L, "MAD", start, "TX-1", UUID.randomUUID(),
                ReconciliationLedgerEntry.TransactionStatus.CAPTUREE)));
        var response = mvc.perform(get(PATH).param("businessDate","2026-12-30").header("X-Correlation-ID","abc"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].amount").value(123)).andExpect(jsonPath("$[0].operationId").value("refund-1"))
                .andExpect(jsonPath("$[0].createdAt").value(start.toString())).andReturn().getResponse();
        var row = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getContentAsByteArray()).get(0);
        schema.path("required").forEach(name -> assertThat(row.hasNonNull(name.asText())).isTrue());
        row.fieldNames().forEachRemaining(name -> assertThat(schema.path("properties").has(name)).isTrue());
    }
}
