package com.Brafurries.API.user;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Carries a stable code next to the user-facing message, so scheduled work can
 * decide what to do. 4xx: nothing happened in Discord. 503: outcome unknown.
 */
public class GuildOperationException extends ResponseStatusException {
    private final String code;

    public GuildOperationException(HttpStatus status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    public boolean rejected() {
        return getStatusCode().is4xxClientError();
    }
}
