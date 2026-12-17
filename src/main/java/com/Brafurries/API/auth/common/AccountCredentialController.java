package com.Brafurries.API.auth.common;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public class AccountCredentialController {
    private final AccountCredentialService service;
    public AccountCredentialController(AccountCredentialService service) { this.service = service; }

    public record VerifyPassword(@NotBlank @Size(max=256) String password) {}
    public record ChangePassword(@NotBlank @Size(max=128) String ticket, @NotBlank @Size(max=72) String password,
                                 @NotBlank @Size(max=72) String confirmation) {}
    public record ChangeEmail(@NotBlank @Email @Size(max=255) String email, @NotBlank @Size(max=256) String password) {}
    public record ConfirmEmail(@NotBlank @Size(max=128) String token) {}

    @PostMapping("/user/me/credentials/password/verify")
    public AccountCredentialService.Proof verify(Authentication auth, @Valid @RequestBody VerifyPassword input) {
        return service.verifyPassword(auth, input.password());
    }

    @PostMapping("/user/me/credentials/password")
    public AccountCredentialService.Result password(Authentication auth, @Valid @RequestBody ChangePassword input) {
        return service.changePassword(auth, input.ticket(), input.password(), input.confirmation());
    }

    @PostMapping("/user/me/credentials/email")
    public AccountCredentialService.Result email(Authentication auth, @Valid @RequestBody ChangeEmail input) {
        return service.requestEmail(auth, input.email(), input.password());
    }

    @PostMapping("/auth/confirm-email-change")
    public AccountCredentialService.Result confirm(@Valid @RequestBody ConfirmEmail input) {
        return service.confirmEmail(input.token());
    }
}
