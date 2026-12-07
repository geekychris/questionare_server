package com.example.questionnaire.service;

import com.example.questionnaire.dto.UserResponseDTO;
import com.example.questionnaire.model.UserResponse;
import com.example.questionnaire.repository.UserResponseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Admin lookup of stored answers by respondent id. Respondents submit through {@code POST /r/{token}/responses}. */
@Service
public class UserResponseService {
    private final UserResponseRepository userResponseRepository;

    public UserResponseService(UserResponseRepository userResponseRepository) {
        this.userResponseRepository = userResponseRepository;
    }

    @Transactional(readOnly = true)
    public List<UserResponseDTO> getUserResponses(String userId) {
        return userResponseRepository.findByUserId(userId).stream().map(this::convertToDTO).toList();
    }

    private UserResponseDTO convertToDTO(UserResponse response) {
        UserResponseDTO dto = new UserResponseDTO();
        dto.setId(response.getId());
        dto.setQuestionId(response.getQuestion().getId());
        dto.setUserId(response.getUserId());
        dto.setTextResponse(response.getTextResponse());
        if (response.getSelectedOption() != null) {
            dto.setSelectedOptionId(response.getSelectedOption().getId());
        }
        dto.setSubmissionDate(response.getSubmissionDate());
        return dto;
    }
}
