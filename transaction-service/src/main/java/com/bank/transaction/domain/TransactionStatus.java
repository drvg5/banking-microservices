package com.bank.transaction.domain;

/**
 * PENDING     -> accepted and queued, in progress, or in doubt (a remote step's outcome is unknown).
 *               Never compensated blindly. From Stage 2 the transfer worker retries the same steps with the
 *               same keys; if retries run out the message goes to a dead-letter topic (Stage 3 adds recovery).
 * COMPLETED   -> all legs succeeded
 * FAILED      -> nothing moved (first leg rejected)
 * COMPENSATED -> debit succeeded, credit failed, debit was reversed
 * NEEDS_REVIEW -> debit succeeded, credit failed AND the reversal failed: money is stuck
 */
public enum TransactionStatus { PENDING, COMPLETED, FAILED, COMPENSATED, NEEDS_REVIEW }
