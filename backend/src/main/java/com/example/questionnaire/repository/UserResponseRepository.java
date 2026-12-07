package com.example.questionnaire.repository;

import com.example.questionnaire.model.UserResponse;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface UserResponseRepository extends JpaRepository<UserResponse, Long> {
    List<UserResponse> findByUserId(String userId);

    List<UserResponse> findByCampaign_Id(Long campaignId);

    List<UserResponse> findByUserIdAndCampaign_Id(String userId, Long campaignId);

    List<UserResponse> findBySubmissionId(String submissionId);

    boolean existsByUserIdAndCampaign_Id(String userId, Long campaignId);

    boolean existsByCampaign_Id(Long campaignId);

    boolean existsBySurveyVersion_Id(Long versionId);

    @Query("select count(distinct r.submissionId) from UserResponse r where r.campaign.id = :campaignId")
    long countSubmissions(@Param("campaignId") Long campaignId);

    @Query("select count(distinct r.submissionId) from UserResponse r where r.surveyVersion.survey.id = :surveyId")
    long countSubmissionsForSurvey(@Param("surveyId") Long surveyId);

    List<UserResponse> findBySubmissionIdInOrderById(java.util.Collection<String> submissionIds);

    @Query("select r2.submissionId from UserResponse r2 where r2.campaign.id = :campaignId "
            + "group by r2.submissionId having min(r2.id) > :after order by min(r2.id)")
    List<String> submissionIdsAfter(@Param("campaignId") Long campaignId, @Param("after") long after,
                                    org.springframework.data.domain.Pageable page);

    @Modifying
    @Query("delete from UserResponse r where r.campaign.id = :campaignId")
    int deleteByCampaignId(@Param("campaignId") Long campaignId);

    @Modifying
    @Query("delete from UserResponse r where r.surveyVersion.survey.id = :surveyId")
    int deleteBySurveyId(@Param("surveyId") Long surveyId);

    @Modifying
    @Query("delete from UserResponse r where r.submissionId = :submissionId")
    int deleteBySubmissionId(@Param("submissionId") String submissionId);

    @Query("select count(distinct r.submissionId) from UserResponse r where r.campaign.id = :campaignId and r.recipientId is not null")
    long countPersonalSubmissions(@Param("campaignId") Long campaignId);
}
