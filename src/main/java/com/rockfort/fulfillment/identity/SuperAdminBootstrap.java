package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.security.Role;
import com.rockfort.fulfillment.security.SecurityProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Creates the first SUPER_ADMIN from environment variables if none exists yet,
 * so a fresh installation can be logged into. Several API replicas may start at
 * once: the UNIQUE(email) constraint guarantees only one insert wins.
 */
@Slf4j
@Component
@Profile("api")
public class SuperAdminBootstrap implements ApplicationRunner {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final SecurityProperties props;

    public SuperAdminBootstrap(UserRepository users, PasswordEncoder passwordEncoder, SecurityProperties props) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (props.superAdminEmail() == null || props.superAdminEmail().isBlank()
                || props.superAdminPassword() == null || props.superAdminPassword().isBlank()) {
            log.warn("SUPERADMIN_EMAIL / SUPERADMIN_PASSWORD not set – skipping super admin bootstrap");
            return;
        }
        if (users.existsByRole(Role.SUPER_ADMIN)) {
            return;
        }
        User admin = new User();
        admin.setEmail(props.superAdminEmail().trim().toLowerCase());
        admin.setPasswordHash(passwordEncoder.encode(props.superAdminPassword()));
        admin.setRole(Role.SUPER_ADMIN);
        try {
            users.saveAndFlush(admin);
            log.info("Bootstrapped super admin {}", admin.getEmail());
        } catch (DataIntegrityViolationException e) {
            log.info("Super admin was created concurrently by another instance");
        }
    }
}
