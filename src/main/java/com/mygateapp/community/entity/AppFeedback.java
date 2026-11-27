package com.mygateapp.community.entity;

import com.mygateapp.common.IdentifiedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** Feedback about the app, sent from Help & Support. Read by the app team, not the society office. */
@Entity
@Table(name = "app_feedback")
@Getter
@Setter
public class AppFeedback extends IdentifiedEntity {

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "society_id")
    private UUID societyId;

    @Column(name = "message", nullable = false, length = 1000)
    private String message;

    @Column(name = "app_version", length = 20)
    private String appVersion;

    @Column(name = "platform", length = 20)
    private String platform;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
