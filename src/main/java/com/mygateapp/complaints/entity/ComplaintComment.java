package com.mygateapp.complaints.entity;

import com.mygateapp.common.IdentifiedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Immutable;

/**
 * A message in a complaint's conversation (V6 comments, a chat since V24). Messages are numbered within their
 * complaint and never changed afterwards (the database refuses updates).
 */
@Entity
@Immutable
@Table(name = "complaint_comments")
@Getter
@Setter
public class ComplaintComment extends IdentifiedEntity {

    /** Who wrote a message: someone of the complaint's flat, or the society office. */
    public enum Side { RESIDENT, OFFICE }

    @Column(name = "complaint_id", nullable = false)
    private UUID complaintId;

    /** 1, 2, 3 ... within the complaint, given while the complaint is locked (V24). */
    @Column(name = "message_no", nullable = false)
    private int messageNo;

    @Column(name = "author_id", nullable = false)
    private UUID authorId;

    @Column(name = "author_name", length = 80)
    private String authorName;

    @Enumerated(EnumType.STRING)
    @Column(name = "author_side", nullable = false, length = 10)
    private Side authorSide;

    /** The text; empty when the message only carries attachments. */
    @Column(name = "body", nullable = false, length = 1000)
    private String body;

    /** Internal notes are visible to the society office only. */
    @Column(name = "internal", nullable = false)
    private boolean internal;

    /** Chosen by the app for each new message, so that sending it again stores it once (V24). */
    @Column(name = "client_id")
    private UUID clientId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
