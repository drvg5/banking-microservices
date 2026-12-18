package com.bank.transaction.events;

/**
 * Topic names are part of the public contract, like URLs. Naming: <domain>.<entity>.<event-ish>.
 */
public final class Topics {
    private Topics() { }

    /** Internal work queue: "please execute this transfer". Keyed by source account. */
    public static final String TRANSFER_REQUESTED = "banking.transfers.requested";

    /** Public domain events: the final outcome of every transaction. Keyed by transaction id. */
    public static final String TRANSACTION_EVENTS = "banking.transactions.events";
}
