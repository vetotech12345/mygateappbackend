package com.mygateapp.safety.service;

import com.mygateapp.safety.repository.GatePassRepository;
import com.mygateapp.safety.repository.KidExitPassRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Gate passes and kid exit passes whose window ended unused become EXPIRED. Each pass is handled in its own
 * transaction under a row lock, so several instances can run the job at once.
 */
@Component
public class PassExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(PassExpiryJob.class);

    private final GatePassRepository gatePasses;
    private final KidExitPassRepository kidPasses;
    private final GatePassService gatePassService;
    private final KidPassService kidPassService;
    private final Clock clock;

    public PassExpiryJob(GatePassRepository gatePasses, KidExitPassRepository kidPasses, GatePassService gatePassService,
                         KidPassService kidPassService, Clock clock) {
        this.gatePasses = gatePasses;
        this.kidPasses = kidPasses;
        this.gatePassService = gatePassService;
        this.kidPassService = kidPassService;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.jobs.pass-expiry-delay:PT1M}", initialDelayString = "PT45S")
    public int expirePasses() {
        Instant now = clock.instant();
        int expired = 0;
        for (UUID id : gatePasses.findExpiredIds(now)) {
            if (safely(() -> gatePassService.expire(id, now))) {
                expired++;
            }
        }
        for (UUID id : kidPasses.findExpiredIds(now)) {
            if (safely(() -> kidPassService.expire(id, now))) {
                expired++;
            }
        }
        if (expired > 0) {
            log.info("Expired {} unused gate / kid exit passes", expired);
        }
        return expired;
    }

    private static boolean safely(Supplier<Boolean> action) {
        try {
            return Boolean.TRUE.equals(action.get());
        } catch (RuntimeException e) {
            log.warn("Pass expiry failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }
}
