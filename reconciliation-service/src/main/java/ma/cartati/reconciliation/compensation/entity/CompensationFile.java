package ma.cartati.reconciliation.compensation.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;

@Entity
@Table(name = "compensation_files")
public class CompensationFile {
    @Id
    private UUID id;
    @Column(nullable = false, updatable = false, unique = true, columnDefinition = "text")
    private String fileId;
    @Column(nullable = false, updatable = false)
    private LocalDate businessDate;
    @Column(nullable = false, updatable = false)
    private Instant receivedAt;
    @Column(nullable = false, updatable = false)
    private int entryCount;
    @OneToMany(mappedBy = "file", cascade = CascadeType.PERSIST)
    @OrderBy("position ASC")
    private List<CompensationEntry> entries = new ArrayList<>();
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CompensationFileStatus status;
    @Version
    private Long version;

    protected CompensationFile() {}

    public CompensationFile(String fileId, LocalDate businessDate, List<CompensationEntry.Input> inputs, Instant receivedAt) {
        id = UUID.randomUUID();
        this.fileId = CompensationEntry.reference(fileId);
        this.businessDate = Objects.requireNonNull(businessDate);
        this.receivedAt = Objects.requireNonNull(receivedAt);
        this.status = CompensationFileStatus.RECEIVED;
        var snapshot = List.copyOf(inputs);
        entryCount = snapshot.size();
        for (int position = 0; position < entryCount; position++) {
            entries.add(new CompensationEntry(this, position, snapshot.get(position)));
        }
    }

    public void validate() { decide(CompensationFileStatus.VALIDATED); }
    public void reject() { decide(CompensationFileStatus.REJECTED); }

    private void decide(CompensationFileStatus decision) {
        if (status != CompensationFileStatus.RECEIVED) {
            throw new IllegalStateException("Compensation file already decided");
        }
        status = decision;
    }

    public UUID getId() { return id; }
    public String getFileId() { return fileId; }
    public LocalDate getBusinessDate() { return businessDate; }
    public Instant getReceivedAt() { return receivedAt; }
    public CompensationFileStatus getStatus() { return status; }
    public List<CompensationEntry> getEntries() { return List.copyOf(entries); }
}
