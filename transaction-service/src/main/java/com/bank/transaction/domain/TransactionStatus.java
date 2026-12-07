package com.bank.transaction.domain;

/**
 * PENDING     -> created, money not moved yet
 * COMPLETED   -> all legs succeeded
 * FAILED      -> nothing moved (first leg rejected)
 * COMPENSATED -> debit succeeded, credit failed, debit was reversed
 * NEEDS_REVIEW -> debit succeeded, credit failed AND the reversal failed: money is stuck
 */
public enum TransactionStatus { PENDING, COMPLETED, FAILED, COMPENSATED, NEEDS_REVIEW }
