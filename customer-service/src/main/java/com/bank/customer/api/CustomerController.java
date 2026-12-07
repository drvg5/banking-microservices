package com.bank.customer.api;

import com.bank.customer.api.CustomerDtos.*;
import com.bank.customer.service.CustomerService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/customers")
public class CustomerController {

    private final CustomerService service;

    public CustomerController(CustomerService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<CustomerResponse> create(@Valid @RequestBody CreateCustomerRequest request) {
        CustomerResponse body = CustomerResponse.from(service.create(request));
        return ResponseEntity.created(URI.create("/api/customers/" + body.id())).body(body);
    }

    @GetMapping("/{id}")
    public CustomerResponse get(@PathVariable UUID id) {
        return CustomerResponse.from(service.get(id));
    }

    @GetMapping
    public List<CustomerResponse> list() {
        return service.list().stream().map(CustomerResponse::from).toList();
    }

    @PatchMapping("/{id}/kyc")
    public CustomerResponse updateKyc(@PathVariable UUID id, @Valid @RequestBody UpdateKycRequest request) {
        return CustomerResponse.from(service.updateKyc(id, request.status()));
    }
}
