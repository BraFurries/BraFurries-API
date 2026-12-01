package com.Brafurries.API.platform.drive;

import com.Brafurries.API.platform.PlatformAuthorizationService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GoogleDriveAuditService {
    private final PlatformAuthorizationService authorization;
    private final GoogleDriveConnectionService connection;
    private final GoogleDriveAuditRepository repository;
    private final boolean enabled;
    private final Semaphore slots=new Semaphore(2);
    public GoogleDriveAuditService(PlatformAuthorizationService authorization,GoogleDriveConnectionService connection,
            GoogleDriveAuditRepository repository,@Value("${GOOGLE_DRIVE_AUDIT_ENABLED:false}") boolean enabled){
        this.authorization=authorization;this.connection=connection;this.repository=repository;this.enabled=enabled;
    }
    public record Page(List<GoogleDriveAuditRepository.Entry> items,Integer nextOffset,Instant asOf){}
    public boolean available(Authentication auth){authorization.requireOwner(auth);return enabled;}
    public Page list(Authentication auth,String category,int days,int offset,Instant asOf){
        int actor=authorization.requireOwner(auth).getId();
        if(!enabled)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Auditoria indisponível");
        Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        if(category==null||!GoogleDriveAuditRepository.CATEGORIES.contains(category)||
            !List.of(7,30,90).contains(days)||offset<0||offset>1000||offset%50!=0||
            (offset>0&&asOf==null)||(asOf!=null&&(asOf.isAfter(now)||asOf.isBefore(now.minusSeconds(3600)))))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Filtros inválidos ou consulta expirada");
        Instant end=asOf==null?now:asOf;
        var scope=connection.folderScope();
        if(!slots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Auditoria ocupada");
        try{
            var rows=repository.list(scope,category,LocalDateTime.ofInstant(end.minus(days,ChronoUnit.DAYS),ZoneOffset.UTC),
                LocalDateTime.ofInstant(end,ZoneOffset.UTC),offset);
            if(actor!=authorization.requireOwner(auth).getId()||!scope.equals(connection.folderScope()))
                throw GoogleDriveBrowserService.inaccessible();
            return new Page(rows.stream().limit(50).toList(),rows.size()>50&&offset<1000?offset+50:null,end);
        }finally{slots.release();}
    }
}
