package dev.vexmount.mount;

/**
 * Per-bot riding states from the spec. Phase 1 derives only IDLE and RIDING (for inspect output);
 * the full per-bot state machine arrives with the riding AI.
 */
public enum RidingState {
    IDLE, SEARCHING_FOR_MOUNT, APPROACHING_MOUNT, MOUNTING, RIDING, TRAVELING, APPROACHING_TARGET,
    POSITIONING, WAITING, DISMOUNTING, COMBAT_ON_FOOT, REMOUNTING, RECOVERING, STUCK
}
