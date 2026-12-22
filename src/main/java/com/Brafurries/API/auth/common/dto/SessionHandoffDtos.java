package com.Brafurries.API.auth.common.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;

public final class SessionHandoffDtos {

    private SessionHandoffDtos() {
    }

    public record IssueRequest(
        @JsonProperty("target_origin") @NotBlank String targetOrigin,
        @JsonProperty("code_challenge") @NotBlank String codeChallenge,
        @JsonProperty("code_challenge_method") @NotBlank String codeChallengeMethod,
        Boolean persistent
    ) {
    }

    public record IssueResponse(
        String code,
        @JsonProperty("expires_in") int expiresIn
    ) {
    }

    public record ExchangeRequest(
        @NotBlank String code,
        @JsonProperty("code_verifier") @NotBlank String codeVerifier
    ) {
    }
}
