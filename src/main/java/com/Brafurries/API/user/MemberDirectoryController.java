package com.Brafurries.API.user;

import static com.Brafurries.API.user.dto.MemberDirectoryDtos.*;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/user/me/communities/{communityId}/directory")
public class MemberDirectoryController {
    private final MemberDirectoryService service;

    public MemberDirectoryController(MemberDirectoryService service) {
        this.service = service;
    }

    @Operation(summary = "Pesquisa membros por nome global ou local, usuário ou ID")
    @GetMapping
    public DirectoryResponse list(Authentication auth, @PathVariable Integer communityId,
        @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String search, @RequestParam(required = false) String filter) {
        return service.list(auth, communityId, page, pageSize, search, filter);
    }

    @Operation(summary = "Ficha do membro, limitada às permissões de quem consulta")
    @GetMapping("/{userId}")
    public MemberDossier dossier(Authentication auth, @PathVariable Integer communityId,
        @PathVariable Integer userId) {
        return service.dossier(auth, communityId, userId);
    }
}
