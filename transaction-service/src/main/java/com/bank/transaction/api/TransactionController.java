package com.bank.transaction.api;

import com.bank.transaction.api.TransactionDtos.*;
import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionStatus;
import com.bank.transaction.service.TransactionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/transactions")
public class TransactionController {

    private final TransactionService service;

    public TransactionController(TransactionService service) {
        this.service = service;
    }

    /** Idempotency-Key is mandatory: a retried POST must never move money twice. */
    @PostMapping("/transfers")
    public ResponseEntity<TransactionResponse> transfer(@RequestHeader("Idempotency-Key") String key,
                                                        @Valid @RequestBody TransferRequest request) {
        return respond(service.transfer(key, request.fromAccountId(), request.toAccountId(), request.amount()));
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
