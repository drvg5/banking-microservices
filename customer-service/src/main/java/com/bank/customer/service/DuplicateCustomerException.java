package com.bank.customer.service;

public class DuplicateCustomerException extends RuntimeException {
    public DuplicateCustomerException(String email) { super("Customer with email " + email + " already exists"); }
}
