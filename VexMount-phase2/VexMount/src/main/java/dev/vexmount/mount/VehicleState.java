package dev.vexmount.mount;

/**
 * Vehicle-side states from the spec. Phase 1 only ever sets UNASSIGNED, IDLE and PILOT_TRANSFER;
 * the rest are reserved for the navigation controllers and are not driven yet.
 */
public enum VehicleState {
    UNASSIGNED, IDLE, CONTROLLED, TRANSPORTING, REPOSITIONING, WAITING_FOR_PASSENGERS,
    PASSENGER_DROPOFF, RECOVERING, SAFE_STOP,
    // Happy Ghast additions
    PILOTING, PILOT_TRANSFER, HOVERING, FLIGHT_NAVIGATION, SAFE_DESCENT
}
