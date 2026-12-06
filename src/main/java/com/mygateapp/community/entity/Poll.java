package com.mygateapp.community.entity;

import com.mygateapp.common.VersionedEntity;
import com.mygateapp.users.entity.User;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** A society poll. Each resident has one vote ({@code poll_votes}), which they can change until the poll closes. */
@Entity
@Table(name = "polls")
@Getter
@Setter
public class Poll extends VersionedEntity {

    @Column(name = "society_id", nullable = false)
    private UUID societyId;

    @Column(name = "question", nullable = false, length = 200)
    private String question;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @Column(name = "closes_at", nullable = false)
    private Instant closesAt;

    @Column(name = "closed_early_at")
    private Instant closedEarlyAt;

    /** The creator, or someone from the office who closed it. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "closed_early_by")
    private User closedEarlyBy;

    @OneToMany(mappedBy = "poll", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position")
    private List<PollOption> options = new ArrayList<>();

    public boolean isOpenAt(Instant now) {
        return closedEarlyAt == null && now.isBefore(closesAt);
    }

    public void addOption(String text) {
        PollOption option = new PollOption();
        option.setPoll(this);
        option.setPosition(options.size());
        option.setText(text);
        options.add(option);
    }
}
