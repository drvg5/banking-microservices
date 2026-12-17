package com.bank.transaction.domain;

/**
 * PENDING     -> in progress, or in doubt: a remote step timed out and its outcome is unknown.
 *               Never compensated blindly; a recovery process retries the step with the same key (Stage 3).
 * COMPLETED   -> all legs succeeded
 * FAILED      -> nothing moved (first leg rejected)
 * COMPENSATED -> debit succeeded, credit failed, debit was reversed
 * NEEDS_REVIEW -> debit succeeded, credit failed AND the reversal failed: money is stuck
 */
public enum TransactionStatus { PENDING, COMPLETED, FAILED, COMPENSATED, NEEDS_REVIEW }
