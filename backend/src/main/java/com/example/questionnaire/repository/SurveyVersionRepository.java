package com.example.questionnaire.repository;

import com.example.questionnaire.model.SurveyVersion;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SurveyVersionRepository extends JpaRepository<SurveyVersion, Long> {
}
