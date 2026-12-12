package com.mygateapp.parcels.locker;

import java.util.UUID;
import org.springframework.stereotype.Component;

/** No locker system is connected: nothing to tell. Replace this bean with a vendor adapter when one is chosen. */
@Component
public class NoParcelLocker implements ParcelLockerGateway {

    @Override
    public void codeIssued(UUID societyId, UUID parcelId, String lockerRef, String code) {
        // No locker connected.
    }

    @Override
    public void released(UUID societyId, UUID parcelId, String lockerRef) {
        // No locker connected.
    }
}
