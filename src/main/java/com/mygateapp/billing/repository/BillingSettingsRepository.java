package com.mygateapp.billing.repository;

import com.mygateapp.billing.entity.BillingSettings;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface BillingSettingsRepository extends JpaRepository<BillingSettings, UUID> {

    /** Societies with a late fee policy in force (the billing job's starting point). */
    @Query("""
            SELECT s FROM BillingSettings s
            WHERE s.lateFeeType <> com.mygateapp.billing.entity.BillingSettings.LateFeeType.NONE
              AND s.lateFeeEffectiveFrom IS NOT NULL
            """)
    List<BillingSettings> findChargingLateFees();
}
