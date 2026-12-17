package com.bank.transaction.api;

import com.bank.transaction.client.AccountOperationException;
import com.bank.transaction.service.TransactionNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(TransactionNotFoundException.class)
    public ProblemDetail notFound(TransactionNotFoundException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(AccountOperationException.class)
    public ProblemDetail accountRejected(AccountOperationException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail badRequest(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    /**
     * account-service unreachable, too slow, its breaker is open, or our bulkhead is full.
     * Fast 503 + Retry-After tells well-behaved clients to back off instead of hammering.
     */
    @ExceptionHandler({ResourceAccessException.class, HttpServerErrorException.class,
            CallNotPermittedException.class, BulkheadFullException.class})
    public ResponseEntity<ProblemDetail> downstreamUnavailable(RuntimeException ex) {
        String detail = ex instanceof CallNotPermittedException
                ? "account-service unavailable (circuit open), try again shortly"
                : ex instanceof BulkheadFullException
                ? "too many concurrent requests to account-service, try again shortly"
                : "account-service unavailable";
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header("Retry-After", "10")
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, detail));
    }
}
