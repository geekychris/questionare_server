package com.example.questionnaire.repository;

import com.example.questionnaire.model.EmailSuppression;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EmailSuppressionRepository extends JpaRepository<EmailSuppression, Long> {
    Optional<EmailSuppression> findByEmail(String email);

    List<EmailSuppression> findByEmailIn(Collection<String> emails);

    List<EmailSuppression> findAllByOrderByEmailAsc();
}
