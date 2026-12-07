package com.example.questionnaire.repository;

import com.example.questionnaire.model.Survey;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SurveyRepository extends JpaRepository<Survey, Long> {
    List<Survey> findByOwnerSubOrderByIdDesc(String ownerSub);

    List<Survey> findAllByOrderByIdDesc();

    boolean existsByKey(String key);
}
