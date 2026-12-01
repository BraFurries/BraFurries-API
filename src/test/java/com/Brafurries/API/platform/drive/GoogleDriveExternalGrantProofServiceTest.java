package com.Brafurries.API.platform.drive;

import com.Brafurries.API.entity.user.User;
import com.Brafurries.API.platform.PlatformAuthorizationService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleDriveExternalGrantProofServiceTest {
    private final GoogleDriveExternalGrantService grants=mock(GoogleDriveExternalGrantService.class);
    private final PlatformAuthorizationService authorization=mock(PlatformAuthorizationService.class);
    private final JwtDecoder decoder=mock(JwtDecoder.class);
    private final Authentication auth=mock(Authentication.class);
    private final String client="test.apps.googleusercontent.com";
    private final GoogleDriveExternalGrantService.Recipient recipient=
        new GoogleDriveExternalGrantService.Recipient("google_member","member@gmail.com");
    private final GoogleDriveExternalGrantService.Target target=new GoogleDriveExternalGrantService.Target(8,
        new GoogleDriveConnectionService.FolderScope("institution","root_folder"),
        "anchor_folder","child_folder","file_123","EDIT",recipient);
    private final GoogleDriveExternalGrantProofService proof=new GoogleDriveExternalGrantProofService(grants,authorization,client,true,decoder);
    private void setup(){
        when(grants.available()).thenReturn(true);
        var user=new User();user.setId(8);when(authorization.currentUser(auth)).thenReturn(user);
        when(grants.prepare(auth,"anchor_folder","child_folder","file_123","EDIT")).thenReturn(target);
    }
    private GoogleDriveExternalGrantProofService.Challenge start(){
        return proof.start(auth,"anchor_folder","child_folder","file_123","EDIT");
    }
    private Jwt jwt(String nonce,String subject,String audience,boolean verified,Instant issued){
        return Jwt.withTokenValue("test").header("alg","RS256").issuer("https://accounts.google.com")
            .subject(subject).audience(List.of(audience)).issuedAt(issued).expiresAt(Instant.now().plusSeconds(300))
            .claim("nonce",nonce).claim("email","member@gmail.com").claim("email_verified",verified).build();
    }
    @Test void consumesProofOnceForExactTarget(){
        setup();var c=start();
        when(decoder.decode("signed-token")).thenReturn(jwt(c.nonce(),"google_member",client,true,Instant.now()));
        var lease=new GoogleDriveExternalGrantService.Lease("operation",Instant.now().plusSeconds(1800),
            "https://docs.google.com/document/d/file_123/edit","member@gmail.com","EDIT");
        when(grants.grant(auth,target,recipient)).thenReturn(lease);
        assertEquals(lease,proof.complete(auth,c.nonce(),"signed-token"));
        assertThrows(ResponseStatusException.class,()->proof.complete(auth,c.nonce(),"signed-token"));
        verify(grants,times(1)).grant(auth,target,recipient);
    }
    @Test void rejectsWrongAccountAudienceNonceAndOldToken(){
        setup();
        for(int i=0;i<5;i++){
            var c=start();
            var token=jwt(i==0?"different":c.nonce(),i==1?"other":"google_member",
                i==2?"other.apps.googleusercontent.com":client,i!=3,
                i==4?Instant.now().minusSeconds(600):Instant.now());
            when(decoder.decode("signed-token")).thenReturn(token);
            assertThrows(ResponseStatusException.class,()->proof.complete(auth,c.nonce(),"signed-token"));
        }
        verify(grants,never()).grant(any(),any(),any());
    }
    @Test void challengeCannotCrossSiteAccountsOrSurviveNewAttempt(){
        setup();var old=start();var current=start();
        assertThrows(ResponseStatusException.class,()->proof.complete(auth,old.nonce(),"token"));
        var other=new User();other.setId(9);when(authorization.currentUser(auth)).thenReturn(other);
        assertThrows(ResponseStatusException.class,()->proof.complete(auth,current.nonce(),"token"));
        verifyNoInteractions(decoder);
    }
    @Test void disabledPilotCannotStart(){
        setup();when(grants.available()).thenReturn(false);
        assertThrows(ResponseStatusException.class,this::start);
        verify(grants,never()).prepare(any(),anyString(),anyString(),anyString(),anyString());
    }
}
