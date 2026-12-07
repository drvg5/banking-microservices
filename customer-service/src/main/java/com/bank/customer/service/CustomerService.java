package com.bank.customer.service;

import com.bank.customer.api.CustomerDtos.CreateCustomerRequest;
import com.bank.customer.domain.Customer;
import com.bank.customer.domain.CustomerRepository;
import com.bank.customer.domain.KycStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class CustomerService {

    private final CustomerRepository repository;

    public CustomerService(CustomerRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public Customer create(CreateCustomerRequest request) {
        String email = request.email().toLowerCase();
        if (repository.existsByEmail(email)) {
            throw new DuplicateCustomerException(email);
        }
        return repository.save(new Customer(request.firstName(), request.lastName(), email, request.phone()));
    }

    @Transactional(readOnly = true)
    public Customer get(UUID id) {
        return repository.findById(id).orElseThrow(() -> new CustomerNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public List<Customer> list() {
        return repository.findAll();
    }

    @Transactional
    public Customer updateKyc(UUID id, KycStatus status) {
        Customer customer = get(id);
        customer.updateKyc(status);
        return customer;
    }
}
