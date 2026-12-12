package com.santhula.rms.customers.api;

import com.santhula.rms.api.generated.api.CustomersApi;
import com.santhula.rms.api.generated.model.CreateCustomerRequest;
import com.santhula.rms.api.generated.model.CreditStatus;
import com.santhula.rms.api.generated.model.Customer;
import com.santhula.rms.api.generated.model.CustomerPage;
import com.santhula.rms.api.generated.model.UpdateCustomerRequest;
import com.santhula.rms.customers.service.CustomerService;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

/** Customers API (docs/api/paths/customers.yaml, P1-CRD-01, P1-ORD-08). Not x-terminal. */
@RestController
public class CustomersController implements CustomersApi {

    private final CustomerService customers;

    public CustomersController(CustomerService customers) {
        this.customers = customers;
    }

    @Override
    @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
    public ResponseEntity<CustomerPage> findCustomers(String phone, String q, CreditStatus creditStatus, Integer page, Integer size) {
        Page<com.santhula.rms.customers.domain.Customer> result = customers.find(
                new CustomerService.Filter(phone, q, creditStatus == null ? null : creditStatus.getValue()),
                page == null ? 0 : page, size == null ? 50 : size);
        return ResponseEntity.ok(new CustomerPage(result.getNumber(), result.getSize(), result.getTotalElements(),
                result.getContent().stream().map(CustomerMapper::customer).toList()));
    }

    @Override
    @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
    public ResponseEntity<Customer> createCustomer(CreateCustomerRequest req) {
        var created = customers.create(new CustomerService.CustomerData(req.getName(), req.getPhone(), req.getAddress(),
                req.getCompany(), req.getNic(), req.getNotes(), req.getCreditStatus() == null ? null : req.getCreditStatus().getValue()));
        return ResponseEntity.status(HttpStatus.CREATED).body(CustomerMapper.customer(created));
    }

    @Override
    @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
    public ResponseEntity<Customer> getCustomer(UUID customerId) {
        return ResponseEntity.ok(CustomerMapper.customer(customers.get(customerId)));
    }

    @Override
    @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
    public ResponseEntity<Customer> updateCustomer(UUID customerId, UpdateCustomerRequest req) {
        var updated = customers.update(customerId, new CustomerService.CustomerData(req.getName(), req.getPhone(), req.getAddress(),
                req.getCompany(), req.getNic(), req.getNotes(), req.getCreditStatus().getValue()), req.getVersion());
        return ResponseEntity.ok(CustomerMapper.customer(updated));
    }
}
