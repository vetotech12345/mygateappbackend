package com.mygateapp.community.repository;

import com.mygateapp.community.entity.AppFeedback;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppFeedbackRepository extends JpaRepository<AppFeedback, UUID> {

    long countByUserIdAndCreatedAtAfter(UUID userId, Instant after);
}
