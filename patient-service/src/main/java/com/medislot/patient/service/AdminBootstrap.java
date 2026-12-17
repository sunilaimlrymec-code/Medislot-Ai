package com.medislot.patient.service;

import com.medislot.patient.entity.Role;
import com.medislot.patient.entity.UserAccount;
import com.medislot.patient.repository.UserAccountRepository;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "MEDISLOT_BOOTSTRAP_ADMIN_ENABLED", havingValue = "true")
public class AdminBootstrap implements ApplicationRunner {
    private final UserAccountRepository accounts;
    private final PasswordEncoder passwords;
    private final Validator validator;
    private final Credentials credentials;

    public AdminBootstrap(UserAccountRepository accounts, PasswordEncoder passwords, Validator validator,
                          @Value("${MEDISLOT_BOOTSTRAP_ADMIN_EMAIL:}") String email,
                          @Value("${MEDISLOT_BOOTSTRAP_ADMIN_PASSWORD:}") String password) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.validator = validator;
        this.credentials = new Credentials(email, password);
    }

    @Override
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public void run(ApplicationArguments arguments) {
        if (!validator.validate(credentials).isEmpty()) {
            throw new IllegalStateException("Admin bootstrap requires a valid email and password of at least 12 characters.");
        }
        IdentityService.bcryptInput(credentials.password());
        String email = IdentityService.normalizeEmail(credentials.email());

        // The locking query takes the ADMIN index range in MySQL while checking for an existing admin.
        if (!accounts.lockAccountsWithRole(Role.ADMIN).isEmpty()) {
            return;
        }
        if (accounts.existsByEmail(email)) {
            throw new IllegalStateException("Admin bootstrap email is already registered. Use an unused email.");
        }
        accounts.saveAndFlush(new UserAccount(email, passwords.encode(credentials.password()), Role.ADMIN));
    }

    private record Credentials(
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(min = 12, max = 72) String password
    ) {
        @Override
        public String toString() {
            return "AdminBootstrapCredentials";
        }
    }
}
