package com.example.flowstate.waiting;

/** An event arrived that a run was waiting for. Published inside the transaction that stored it. */
public record WaitArrived(long runEventId) {
}
