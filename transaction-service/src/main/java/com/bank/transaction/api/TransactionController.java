package com.bank.transaction.api;

import com.bank.transaction.api.TransactionDtos.*;
import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionStatus;
import com.bank.transaction.service.TransactionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/transactions")
public class TransactionController {

    private final TransactionService service;

    public TransactionController(TransactionService service) {
        this.service = service;
    }

    /**
     * Asynchronous since Stage 2: answers 202 Accepted + Location as soon as the transfer is durably
     * queued. Poll GET /api/transactions/{id} for the outcome (or listen to the events).
     * Idempotency-Key is mandatory: a retried POST returns the same transaction, never a second one.
     */
    @PostMapping("/transfers")
    public ResponseEntity<TransactionResponse> transfer(@RequestHeader("Idempotency-Key") String key,
                                                        @Valid @RequestBody TransferRequest request) {
        Transaction tx = service.requestTransfer(key, request.fromAccountId(), request.toAccountId(),
                request.amount(), request.currency());
        return ResponseEntity.status(tx.isFinished() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .location(URI.create("/api/transactions/" + tx.getId()))
                .body(TransactionResponse.from(tx));
    }

    @PostMapping("/deposits")
    public ResponseEntity<TransactionResponse> deposit(@RequestHeader("Idempotency-Key") String key,
                                                       @Valid @RequestBody SingleLegRequest request) {
        return respond(service.deposit(key, request.accountId(), request.amount()));
    }

    @PostMapping("/withdrawals")
    public ResponseEntity<TransactionResponse> withdraw(@RequestHeader("Idempotency-Key") String key,
                                                        @Valid @RequestBody SingleLegRequest request) {
        return respond(service.withdraw(key, request.accountId(), request.amount()));
    }

    /** 202 Accepted when the outcome is still in doubt: "we have it, check back", not "done". */
    private static ResponseEntity<TransactionResponse> respond(Transaction tx) {
        HttpStatus status = tx.getStatus() == TransactionStatus.PENDING ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(TransactionResponse.from(tx));
    }

    @GetMapping("/{id}")
    public TransactionResponse get(@PathVariable UUID id) {
        return TransactionResponse.from(service.get(id));
    }

    @GetMapping
    public List<TransactionResponse> history(@RequestParam UUID accountId) {
        return service.history(accountId).stream().map(TransactionResponse::from).toList();
    }
}
