package com.bank.customer.service;

import com.bank.customer.api.CustomerDtos.CreateCustomerRequest;
import com.bank.customer.domain.Customer;
import com.bank.customer.domain.CustomerRepository;
import com.bank.customer.domain.KycStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CustomerServiceTest {

    private final CustomerRepository repository = mock(CustomerRepository.class);
    private final CustomerService service = new CustomerService(repository);

    @Test
    void createsCustomerWithPendingKycAndLowercaseEmail() {
        when(repository.existsByEmail("jane@bank.com")).thenReturn(false);
        when(repository.save(any(Customer.class))).thenAnswer(inv -> inv.getArgument(0));

        Customer c = service.create(new CreateCustomerRequest("Jane", "Doe", "Jane@Bank.com", null));

        assertThat(c.getEmail()).isEqualTo("jane@bank.com");
        assertThat(c.getKycStatus()).isEqualTo(KycStatus.PENDING);
    }

    @Test
    void rejectsDuplicateEmail() {
        when(repository.existsByEmail("jane@bank.com")).thenReturn(true);

        assertThatThrownBy(() -> service.create(new CreateCustomerRequest("Jane", "Doe", "jane@bank.com", null)))
                .isInstanceOf(DuplicateCustomerException.class);
        verify(repository, never()).save(any());
    }
}
