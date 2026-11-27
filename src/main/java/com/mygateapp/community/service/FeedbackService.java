package com.mygateapp.community.service;

import com.mygateapp.common.Strings;
import com.mygateapp.community.dto.CommunityDtos;
import com.mygateapp.community.entity.AppFeedback;
import com.mygateapp.community.repository.AppFeedbackRepository;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.security.AccessService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** App feedback from Help & Support ({@code POST /feedback}). Stored for the app team. */
@Service
public class FeedbackService {

    static final int MAX_PER_HOUR = 10;

    private final AppFeedbackRepository feedback;
    private final AccessService access;
    private final Clock clock;

    public FeedbackService(AppFeedbackRepository feedback, AccessService access, Clock clock) {
        this.feedback = feedback;
        this.access = access;
        this.clock = clock;
    }

    @Transactional
    public CommunityDtos.FeedbackResponse send(CommunityDtos.FeedbackRequest request) {
        UUID userId = access.currentUserId();
        Instant now = clock.instant();
        if (feedback.countByUserIdAndCreatedAtAfter(userId, now.minus(Duration.ofHours(1))) >= MAX_PER_HOUR) {
            throw new ApiException(ErrorCode.RATE_LIMITED, "You have sent a lot of feedback. Please try again later.");
        }
        String message = request.message().trim();
        if (message.length() < 10) {
            throw ApiException.field("message", "Feedback must be 10-1000 characters");
        }
        AppFeedback entry = new AppFeedback();
        entry.setUserId(userId);
        entry.setSocietyId(currentSocietyOrNull());
        entry.setMessage(message);
        entry.setAppVersion(Strings.trimToNull(request.appVersion()));
        entry.setPlatform(Strings.trimToNull(request.platform()));
        entry.setCreatedAt(now);
        feedback.save(entry);
        return new CommunityDtos.FeedbackResponse(entry.getId(), entry.getCreatedAt());
    }

    private UUID currentSocietyOrNull() {
        try {
            return access.currentSocietyId();
        } catch (ApiException e) {
            return null;
        }
    }
}
