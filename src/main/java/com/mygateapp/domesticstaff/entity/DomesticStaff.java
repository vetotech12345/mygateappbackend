package com.mygateapp.domesticstaff.entity;

import com.mygateapp.common.ActiveStatus;
import com.mygateapp.common.VersionedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "domestic_staff")
@Getter
@Setter
public class DomesticStaff extends VersionedEntity {

    public enum Category {
        MAID("Maid"), DRIVER("Driver"), COOK("Cook"), CLEANER("Cleaner"), BABYSITTER("Babysitter"),
        CARETAKER("Caretaker"), OTHER("Other");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum Presence { INSIDE, OUTSIDE }

    /**
     * The society's decision on someone a resident registered (V18). Staff the office registers are APPROVED. Only
     * APPROVED people can be ACTIVE, so the gate never checks in a registration nobody approved.
     */
    public enum Approval {
        /** Waiting for the society office. */
        PENDING,
        APPROVED,
        /** Not approved; the reason is in {@code decisionNote}. Residents of the flat may correct and resubmit. */
        REJECTED,
        /** Withdrawn: residents removed the person from every flat before a decision. */
        CANCELLED
    }

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @Column(name = "name", nullable = false, length = 60)
    private String name;

    @Column(name = "mobile", nullable = false, length = 15)
    private String mobile;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 20)
    private Category category;

    @Column(name = "photo_file_id")
    private UUID photoFileId;

    @Column(name = "pass_number", length = 30)
    private String passNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ActiveStatus status = ActiveStatus.ACTIVE;

    @Column(name = "working_since")
    private LocalDate workingSince;

    @Column(name = "inside", nullable = false)
    private boolean inside;

    @Column(name = "last_check_in_at")
    private Instant lastCheckInAt;

    @Column(name = "last_check_out_at")
    private Instant lastCheckOutAt;

    @Column(name = "created_by")
    private UUID createdBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "approval_status", nullable = false, length = 20)
    private Approval approvalStatus = Approval.APPROVED;

    /** The flat a resident registered this person for (null: registered by the office). */
    @Column(name = "registered_flat_id")
    private UUID registeredFlatId;

    @Column(name = "registered_by")
    private UUID registeredBy;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    /** Reason of a rejection, or the office's note on an approval. */
    @Column(name = "decision_note", length = 200)
    private String decisionNote;

    public boolean isApproved() {
        return approvalStatus == Approval.APPROVED;
    }

    /** A resident's registration the office has not approved yet (pending or rejected). */
    public boolean isOpenRegistration() {
        return approvalStatus == Approval.PENDING || approvalStatus == Approval.REJECTED;
    }
}
