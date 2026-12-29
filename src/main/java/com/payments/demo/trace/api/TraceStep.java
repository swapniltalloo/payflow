package com.payments.demo.trace.api;

import java.time.Instant;

/**
 * One thing that happened to a payment, in whichever part of the system recorded it.
 */
public record TraceStep(Instant at, Kind kind, String title, String detail, String status) {

    public enum Kind {
        AUDIT,
        WEBHOOK,
        LEDGER,
        EVENT
    }
}
