package com.medislot.patient.service;

import java.util.List;

import com.medislot.patient.entity.Role;
import com.medislot.patient.entity.UserAccount;
import com.medislot.patient.repository.UserAccountRepository;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminBootstrapTests {
    private static final String EMAIL = "admin@example.test";
    private static final String PASSWORD = "fictional-admin-password";
    private final UserAccountRepository accounts = mock(UserAccountRepository.class);
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(4);

    @Test
    void bootstrapsAdminWithBcryptHash() {
        runBootstrap();
        var capture = ArgumentCaptor.forClass(UserAccount.class);
        verify(accounts).saveAndFlush(capture.capture());
        assertEquals(Role.ADMIN, capture.getValue().getRole());
        assertTrue(passwords.matches(PASSWORD, capture.getValue().getPasswordHash()));
    }

    @Test
    void refusesToPromoteExistingAccount() {
        when(accounts.existsByEmail(EMAIL)).thenReturn(true);
        assertThrows(IllegalStateException.class, this::runBootstrap);
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void existingAdminIsLeftUntouched() {
        when(accounts.lockAccountsWithRole(Role.ADMIN))
                .thenReturn(List.of(new UserAccount(EMAIL, passwords.encode(PASSWORD), Role.ADMIN)));
        runBootstrap();
        verify(accounts, never()).saveAndFlush(any());
    }

    private void runBootstrap() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var bootstrap = new AdminBootstrap(accounts, passwords, factory.getValidator(), EMAIL, PASSWORD);
            bootstrap.run(new DefaultApplicationArguments(new String[0]));
        }
    }
}
