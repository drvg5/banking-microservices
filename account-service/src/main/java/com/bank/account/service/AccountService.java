package com.bank.account.service;

import com.bank.account.api.AccountDtos.OpenAccountRequest;
import com.bank.account.client.CustomerClient;
import com.bank.account.domain.Account;
import com.bank.account.domain.AccountRepository;
import com.bank.account.domain.AccountStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.List;
import java.util.UUID;

@Service
public class AccountService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final AccountRepository repository;
    private final CustomerClient customerClient;

    public AccountService(AccountRepository repository, CustomerClient customerClient) {
        this.repository = repository;
        this.customerClient = customerClient;
    }

    @Transactional
    public Account open(OpenAccountRequest request) {
        // Cross-service validation: the customer must exist in customer-service.
        customerClient.getCustomer(request.customerId());
        return repository.save(new Account(nextAccountNumber(), request.customerId(),
                request.type(), request.currency()));
    }

    @Transactional(readOnly = true)
    public Account get(UUID id) {
        return repository.findById(id).orElseThrow(() -> new AccountNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public List<Account> byCustomer(UUID customerId) {
        return repository.findByCustomerId(customerId);
    }

    @Transactional
    public Account debit(UUID id, BigDecimal amount) {
        Account account = get(id);
        account.debit(amount);
        return repository.saveAndFlush(account);
    }

    @Transactional
    public Account credit(UUID id, BigDecimal amount) {
        Account account = get(id);
        account.credit(amount);
        return repository.saveAndFlush(account);
    }

    @Transactional
    public Account changeStatus(UUID id, AccountStatus status) {
        Account account = get(id);
        account.changeStatus(status);
        return account;
    }

    private String nextAccountNumber() {
        String number;
        do {
            number = String.format("%010d", RANDOM.nextLong(10_000_000_000L));
        } while (repository.existsByAccountNumber(number));
        return number;
    }
}
