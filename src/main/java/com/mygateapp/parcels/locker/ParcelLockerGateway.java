package com.mygateapp.parcels.locker;

import java.util.UUID;

/**
 * Connection to a parcel locker system, for later: no locker vendor is chosen and none is connected
 * ({@link NoParcelLocker} is used). How a vendor adapter fits in:
 * <ul>
 *   <li>The vendor tells the backend that a courier put a parcel into a compartment: the adapter calls
 *       {@code ParcelService.lockerDeposit}, which records the parcel with storage {@code LOCKER}, tells the flat and
 *       calls {@link #codeIssued} so the locker accepts the parcel's collection code.</li>
 *   <li>A resident who asks for a new code in the app makes the backend call {@link #codeIssued} again; the old code
 *       must stop opening the compartment.</li>
 *   <li>The vendor tells the backend that the compartment was opened with the code: the adapter calls
 *       {@code ParcelService.lockerPickup}, which marks the parcel collected and tells the flat.</li>
 *   <li>The adapter authenticates the vendor's calls (for example a signed webhook, like the Razorpay one); the
 *       backend never opens a compartment on its own.</li>
 * </ul>
 */
public interface ParcelLockerGateway {

    /** From now on the compartment {@code lockerRef} opens with {@code code} only. */
    void codeIssued(UUID societyId, UUID parcelId, String lockerRef, String code);

    /** The parcel is no longer the locker's: collected or taken out by the society. */
    void released(UUID societyId, UUID parcelId, String lockerRef);
}
