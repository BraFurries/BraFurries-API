package com.Brafurries.API.platform.drive;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class GoogleDriveExternalGrantReconciler {
    private final GoogleDriveExternalGrantLedger ledger;
    private final GoogleDriveExternalGrantService service;
    private final boolean enabled;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(GoogleDriveExternalGrantReconciler.class);
    public GoogleDriveExternalGrantReconciler(GoogleDriveExternalGrantLedger ledger,GoogleDriveExternalGrantService service,
            @Value("${GOOGLE_DRIVE_EXTERNAL_RECONCILE_ENABLED:false}") boolean enabled){
        this.ledger=ledger;this.service=service;this.enabled=enabled;
    }
    @Scheduled(fixedDelay=60000)
    public void reconcile(){
        if(!enabled)return;
        ledger.markStaleGrants();
        for(var grant:ledger.due()){
            try{if(ledger.claim(grant))service.reconcile(grant);}
            catch(RuntimeException ex){LOG.warn("Drive external access reconciliation deferred for operation {}",grant.id());}
        }
    }
}
