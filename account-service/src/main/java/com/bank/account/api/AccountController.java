package com.bank.account.api;

import com.bank.account.api.AccountDtos.*;
import com.bank.account.service.AccountService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/accounts")
public class AccountController {

    private final AccountService service;

    public AccountController(AccountService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<AccountResponse> open(@Valid @RequestBody OpenAccountRequest request) {
        AccountResponse body = AccountResponse.from(service.open(request));
        return ResponseEntity.created(URI.create("/api/accounts/" + body.id())).body(body);
    }

    @GetMapping("/{id}")
    public AccountResponse get(@PathVariable UUID id) {
        return AccountResponse.from(service.get(id));
    }

    @GetMapping
    public List<AccountResponse> byCustomer(@RequestParam UUID customerId) {
        return service.byCustomer(customerId).stream().map(AccountResponse::from).toList();
    }

    @PatchMapping("/{id}/status")
    public AccountResponse changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        return AccountResponse.from(service.changeStatus(id, request.status()));
    }

    /**
     * Internal endpoints used by transaction-service. Blocked at the gateway.
     * Idempotency-Key is required so the caller can safely retry after a timeout.
     */
    @PostMapping("/{id}/debit")
    public AccountResponse debit(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String operationId,
                                 @Valid @RequestBody AmountRequest request) {
        return AccountResponse.from(service.debit(id, request.amount(), operationId));
    }

    @PostMapping("/{id}/credit")
    public AccountResponse credit(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String operationId,
                                  @Valid @RequestBody AmountRequest request) {
        return AccountResponse.from(service.credit(id, request.amount(), operationId));
    }
}
