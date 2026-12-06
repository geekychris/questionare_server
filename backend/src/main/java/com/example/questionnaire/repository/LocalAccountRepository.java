package com.example.questionnaire.repository;

import com.example.questionnaire.model.LocalAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface LocalAccountRepository extends JpaRepository<LocalAccount, String> {
    /** {@code username} must already be lower-case. */
    Optional<LocalAccount> findByUsername(String username);
}
