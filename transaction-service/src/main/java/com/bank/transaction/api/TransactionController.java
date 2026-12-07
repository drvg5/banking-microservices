package com.bank.transaction.api;

import com.bank.transaction.api.TransactionDtos.*;
import com.bank.transaction.service.TransactionService;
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
    public TransactionResponse transfer(@RequestHeader("Idempotency-Key") String key,
                                        @Valid @RequestBody TransferRequest request) {
        return TransactionResponse.from(service.transfer(key, request.fromAccountId(),
                request.toAccountId(), request.amount()));
    }

    @PostMapping("/deposits")
    public TransactionResponse deposit(@RequestHeader("Idempotency-Key") String key,
                                       @Valid @RequestBody SingleLegRequest request) {
        return TransactionResponse.from(service.deposit(key, request.accountId(), request.amount()));
    }

    @PostMapping("/withdrawals")
    public TransactionResponse withdraw(@RequestHeader("Idempotency-Key") String key,
                                        @Valid @RequestBody SingleLegRequest request) {
        return TransactionResponse.from(service.withdraw(key, request.accountId(), request.amount()));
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
