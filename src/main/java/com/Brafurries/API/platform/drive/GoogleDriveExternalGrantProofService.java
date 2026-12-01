package com.Brafurries.API.platform.drive;

import com.Brafurries.API.platform.PlatformAuthorizationService;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GoogleDriveExternalGrantProofService {
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final int MAX_CHALLENGES=1024;
    private final GoogleDriveExternalGrantService grants;
    private final PlatformAuthorizationService authorization;
    private final String clientId;
    private final boolean editorEnabled;
    private final JwtDecoder decoder;
    // Short-lived, single-use challenge; no credentials are retained.
    // On restart or another instance the user simply starts again.
    private final LinkedHashMap<String,Attempt> pending=new LinkedHashMap<>();
    record Attempt(GoogleDriveExternalGrantService.Target target,Instant created,Instant expires){}
    public record Challenge(String nonce,String clientId,String googleEmail,Instant expires){}

    @Autowired
    public GoogleDriveExternalGrantProofService(GoogleDriveExternalGrantService grants,PlatformAuthorizationService authorization,
            @Value("${GOOGLE_CLIENT_ID:}") String clientId,
            @Value("${GOOGLE_DRIVE_EXTERNAL_EDITOR_ENABLED:false}") boolean editorEnabled){
        this(grants,authorization,clientId,editorEnabled,googleDecoder());
    }
    GoogleDriveExternalGrantProofService(GoogleDriveExternalGrantService grants,PlatformAuthorizationService authorization,
            String clientId,boolean editorEnabled,JwtDecoder decoder){
        this.grants=grants;this.authorization=authorization;this.clientId=clientId.trim();
        this.editorEnabled=editorEnabled;this.decoder=decoder;
    }
    private static JwtDecoder googleDecoder(){
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);factory.setReadTimeout(5000);
        var decoder=NimbusJwtDecoder.withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs")
            .jwsAlgorithm(SignatureAlgorithm.RS256).restOperations(new RestTemplate(factory)).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("https://accounts.google.com"));
        return decoder;
    }
    boolean available(){
        return editorEnabled&&grants.available()&&clientId.matches("[A-Za-z0-9._-]+\\.apps\\.googleusercontent\\.com");
    }
    public Challenge start(Authentication auth,String anchor,String parent,String file,String mode){
        requireEnabled();
        var target=grants.prepare(auth,anchor,parent,file,mode);
        Instant now=Instant.now();
        var bytes=new byte[32];RANDOM.nextBytes(bytes);
        String nonce=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var attempt=new Attempt(target,now,now.plusSeconds(300));
        synchronized(pending){
            pending.values().removeIf(a->!a.expires().isAfter(now)||a.target().actor()==target.actor());
            if(pending.size()>=MAX_CHALLENGES)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Muitas confirmações em andamento");
            pending.put(nonce,attempt);
        }
        return new Challenge(nonce,clientId,target.recipient().email(),attempt.expires());
    }
    public GoogleDriveExternalGrantService.Lease complete(Authentication auth,String nonce,String idToken){
        requireEnabled();
        if(nonce==null||!nonce.matches("[A-Za-z0-9_-]{43}")||idToken==null||idToken.length()>12000||idToken.isBlank())throw invalid();
        int actor=authorization.currentUser(auth).getId();
        Attempt attempt;
        synchronized(pending){
            attempt=pending.get(nonce);
            if(attempt==null||attempt.target().actor()!=actor||!attempt.expires().isAfter(Instant.now()))throw invalid();
            pending.remove(nonce);
        }
        Jwt jwt;
        try{jwt=decoder.decode(idToken);}
        catch(RuntimeException ex){throw invalid();}
        var recipient=verifiedRecipient(jwt,nonce,attempt,clientId,Instant.now());
        return grants.grant(auth,attempt.target(),recipient);
    }
    static GoogleDriveExternalGrantService.Recipient verifiedRecipient(Jwt jwt,String nonce,Attempt attempt,String clientId,Instant now){
        if(jwt==null||!List.of(clientId).equals(jwt.getAudience())||
            !"https://accounts.google.com".equals(jwt.getClaimAsString("iss"))||
            !nonce.equals(jwt.getClaimAsString("nonce"))||
            (jwt.hasClaim("azp")&&!clientId.equals(jwt.getClaimAsString("azp")))||
            !Boolean.TRUE.equals(jwt.getClaims().get("email_verified"))||
            jwt.getIssuedAt()==null||jwt.getExpiresAt()==null||
            jwt.getIssuedAt().isBefore(attempt.created().minusSeconds(30))||
            jwt.getIssuedAt().isAfter(now.plusSeconds(30))||!jwt.getExpiresAt().isAfter(now)||
            !attempt.expires().isAfter(now))throw invalid();
        String email=jwt.getClaimAsString("email"),subject=jwt.getSubject();
        if(email==null||subject==null)throw invalid();
        var result=new GoogleDriveExternalGrantService.Recipient(subject,email.toLowerCase(Locale.ROOT));
        if(!attempt.target().recipient().equals(result))throw invalid();
        return result;
    }
    private void requireEnabled(){
        if(!available())throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Concessões externas indisponíveis");
    }
    private static ResponseStatusException invalid(){return new ResponseStatusException(HttpStatus.FORBIDDEN,"Confirmação Google inválida ou expirada");}
}
