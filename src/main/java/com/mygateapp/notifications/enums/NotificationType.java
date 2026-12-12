package com.mygateapp.notifications.enums;

/** Notification types. Values match the Flutter {@code NotificationType} enum (wire form UPPER_SNAKE_CASE). */
public enum NotificationType {
    VISITOR_APPROVAL_REQUEST(true),
    VISITOR_APPROVED(false),
    VISITOR_REJECTED(false),
    VISITOR_CHECKED_IN(false),
    DELIVERY_ARRIVAL(false),
    DOMESTIC_HELP_ARRIVAL(false),
    COMPLAINT_UPDATE(false),
    ANNOUNCEMENT(false),
    GENERAL(false),
    /** Vehicle registration, parking requests, visitor vehicles, sessions, permits and payments. */
    PARKING_UPDATE(false),
    /** A resident raised an SOS: sent to every guard of the society and the flat's other residents. */
    EMERGENCY_ALERT(true),
    /** An SOS was acknowledged, responded to, resolved or cancelled. */
    EMERGENCY_ALERT_UPDATE(true),
    /** A child left or came back on a kid exit pass. */
    KID_EXIT_UPDATE(false),
    /** Security let the items of a gate pass out, or stopped them. */
    GATE_PASS_UPDATE(false),
    /** A resident started a society poll. */
    POLL(false),
    /** A society event was announced or cancelled. */
    EVENT(false),
    /** The society office confirmed or rejected an amenity booking. */
    AMENITY_BOOKING(false),
    /** A maintenance bill was issued to the flat. */
    MAINTENANCE_BILL(false),
    /** The society office approved or rejected domestic help a resident registered (V18). */
    DOMESTIC_HELP_UPDATE(false),
    /** A parcel for the flat is at the security desk, was collected or was returned to the courier (V26). */
    PARCEL_UPDATE(false);

    /** Mandatory types are always pushed: gate entry and safety depend on them. */
    private final boolean mandatory;

    NotificationType(boolean mandatory) {
        this.mandatory = mandatory;
    }

    public boolean mandatory() {
        return mandatory;
    }
}
