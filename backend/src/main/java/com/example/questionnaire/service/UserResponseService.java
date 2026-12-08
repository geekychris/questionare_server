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

    private final com.example.questionnaire.labelhive.ResponseLabelRepository labelRepository;

    public UserResponseService(UserResponseRepository userResponseRepository,
                               com.example.questionnaire.labelhive.ResponseLabelRepository labelRepository) {
        this.userResponseRepository = userResponseRepository;
        this.labelRepository = labelRepository;
    }

    @Transactional(readOnly = true)
    public List<UserResponseDTO> getUserResponses(String userId) {
        List<UserResponse> rows = userResponseRepository.findByUserId(userId);
        var ids = rows.stream().map(UserResponse::getSubmissionId).filter(java.util.Objects::nonNull).distinct().toList();
        var byKey = new java.util.HashMap<String, java.util.List<UserResponseDTO.Label>>();
        if (!ids.isEmpty()) {
            for (var l : labelRepository.findBySubmissionIdIn(ids)) {
                byKey.computeIfAbsent(l.getSubmissionId() + "|" + l.getQuestion(), k -> new java.util.ArrayList<>())
                        .add(new UserResponseDTO.Label(l.getRunId(), l.getQuestion(), l.getTemplateType(), l.getLabelText(),
                                l.getAgreement(), l.getJudgments(), l.getStatus().name(), l.isGold(), l.getGoldCorrect()));
            }
        }
        return rows.stream().map(r -> {
            UserResponseDTO dto = convertToDTO(r);
            dto.setLabels(byKey.getOrDefault(r.getSubmissionId() + "|" + dto.getQuestion(), java.util.List.of()));
            return dto;
        }).toList();
    }

    private UserResponseDTO convertToDTO(UserResponse response) {
        UserResponseDTO dto = new UserResponseDTO();
        dto.setId(response.getId());
        dto.setQuestionId(response.getQuestion().getId());
        dto.setUserId(response.getUserId());
        dto.setSubmissionId(response.getSubmissionId());
        dto.setQuestion(response.getQuestion().getMachineName());
        dto.setTextResponse(response.getTextResponse());
        if (response.getSelectedOption() != null) {
            dto.setSelectedOptionId(response.getSelectedOption().getId());
        }
        dto.setSubmissionDate(response.getSubmissionDate());
        return dto;
    }
}
