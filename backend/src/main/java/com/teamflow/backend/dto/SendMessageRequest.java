package com.teamflow.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record SendMessageRequest(
        @NotBlank @Size(max = 64) @JsonAlias("clientId") String clientMessageId,
        @NotNull @Size(max = 2000) String content,
        @JsonAlias("recruitmentId") Long sourceRecruitmentId,
        @Size(max = 9) List<@NotNull @Positive Long> attachmentIds
) {
}
