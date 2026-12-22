package com.Brafurries.API.auth.common;

import com.Brafurries.API.auth.common.dto.AuthDtos.LoginResponse;
import com.Brafurries.API.auth.common.dto.SessionHandoffDtos.ExchangeRequest;
import com.Brafurries.API.auth.common.dto.SessionHandoffDtos.IssueRequest;
import com.Brafurries.API.auth.common.dto.SessionHandoffDtos.IssueResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Autenticação", description = "Sessão compartilhada entre sites BraFurries")
public class SessionHandoffController {

    private final SessionHandoffService service;

    public SessionHandoffController(SessionHandoffService service) {
        this.service = service;
    }

    @Operation(summary = "Gera um código de uso único para abrir a sessão atual em outro site BraFurries (ex.: Coddy)")
    @PostMapping("/user/me/session-handoff")
    public IssueResponse issue(Authentication auth, @Valid @RequestBody IssueRequest request) {
        return service.issue(auth, request);
    }

    @Operation(summary = "Troca um código de sessão por uma sessão própria no site de destino")
    @PostMapping("/auth/session-handoff/exchange")
    public LoginResponse exchange(
        @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
        @Valid @RequestBody ExchangeRequest request
    ) {
        return service.exchange(origin, request);
    }
}
