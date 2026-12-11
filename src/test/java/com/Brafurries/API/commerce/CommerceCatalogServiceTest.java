package com.Brafurries.API.commerce;

import com.Brafurries.API.platform.PlatformAuthorizationService;
import com.Brafurries.API.platform.PlatformAccessService;
import com.Brafurries.API.platform.PlatformPermission;

import static com.Brafurries.API.commerce.CommerceCatalogDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.Brafurries.API.entity.user.User;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class CommerceCatalogServiceTest {
    @Mock PlatformAuthorizationService authorization;
    @Mock CommercePrivateDocumentStorage documents;
    @Mock JdbcTemplate jdbc;
    @Mock Authentication auth;
    @Mock MultipartFile pdf;

    private CommerceCatalogService catalog;

    @BeforeEach
    void setup() {
        catalog = new CommerceCatalogService(authorization,documents,jdbc);
        User owner = new User();
        owner.setId(7);
        lenient().when(authorization.require(eq(auth),any())).thenReturn(
            new PlatformAuthorizationService.Actor(owner,
                new PlatformAuthorizationService.Access(true,true,java.util.Set.of()))
        );
    }

    @Test
    void productPreviewsAreBatchedAndOnlyExposeSelectedPrivateArtworkMetadata() {
        when(jdbc.queryForList(contains("FROM commerce_products product")))
            .thenReturn(List.of(Map.of("id",3L),Map.of("id",4L)));
        when(jdbc.queryForList(contains("FROM commerce_product_variants v JOIN"),eq(3L),eq(4L)))
            .thenReturn(List.of());
        when(jdbc.queryForList(contains("first_art.id AS primaryArtworkId"),eq(3L),eq(4L)))
            .thenReturn(List.of(Map.of("productId",3L,"primaryArtworkId",12L,
                "primaryArtworkTitle","Arte A","primaryArtworkPreviewFileId",51L)));
        var products=catalog.products(auth);
        assertEquals(51L,products.get(0).get("primaryArtworkPreviewFileId"));
        assertEquals(12L,products.get(0).get("primaryArtworkId"));
        assertFalse(products.get(1).containsKey("primaryArtworkPreviewFileId"));
        verify(jdbc).queryForList(argThat(sql->sql.contains("ORDER BY art.title,art.id LIMIT 1")
            && sql.contains("f.preview_artwork_id=first_art.id")
            && !sql.contains("storage_key")),eq(3L),eq(4L));
    }

    @Test
    void productManagerWithoutArtworkGrantDoesNotQueryPrivatePreviewMetadata() {
        when(authorization.require(auth,PlatformPermission.PRODUCTS_MANAGE)).thenReturn(
            new PlatformAuthorizationService.Actor(new User(),
                new PlatformAuthorizationService.Access(false,true,java.util.Set.of(PlatformPermission.PRODUCTS_MANAGE))));
        when(jdbc.queryForList(contains("FROM commerce_products product"))).thenReturn(List.of(Map.of("id",3L)));
        when(jdbc.queryForList(contains("FROM commerce_product_variants v JOIN"),eq(3L))).thenReturn(List.of());
        var products=catalog.products(auth);
        assertFalse(products.get(0).containsKey("primaryArtworkId"));
        verify(jdbc,never()).queryForList(contains("primaryArtworkId"),any(Object[].class));
    }

    @Test
    void blocksArtistListWithoutPrivateArtworkPermission() {
        when(authorization.resolve(auth)).thenReturn(
            new PlatformAuthorizationService.Actor(new User(),
                new PlatformAuthorizationService.Access(false,true,java.util.Set.of()))
        );
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->catalog.artworks(auth)).getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    void allContractListsRequireExplicitContractsPermissionAndHideDocumentKeys() {
        when(jdbc.queryForObject(contains("commerce_artworks"),eq(Integer.class),eq(25L)))
            .thenReturn(1);
        catalog.contracts(auth,25L);
        verify(authorization).require(auth,PlatformPermission.CONTRACTS_MANAGE);
        verify(jdbc).queryForList(argThat(sql ->
            sql.contains("commerce_artwork_contracts") &&
            !sql.contains("SELECT *") && !sql.contains("signed_storage_key")),
            eq(25L));
    }

    @Test
    void listsExistingContractTemplatesWithNullFullTextUsingSafeMariaDbAlias() {
        // MariaDB reserves FULLTEXT (case-insensitive); an unquoted 'AS fullText'
        // breaks the entire listing after the additive migration.
        Map<String,Object> legacy = new java.util.HashMap<>();
        legacy.put("id",1L);
        legacy.put("name","Modelo legado");
        legacy.put("fullText",null);
        when(jdbc.queryForList(anyString())).thenReturn(List.of(legacy));

        var templates = catalog.templates(auth);

        assertEquals(1,templates.size());
        assertEquals("Modelo legado",templates.get(0).get("name"));
        assertNull(templates.get(0).get("fullText"));
        verify(authorization).require(auth,PlatformPermission.CONTRACTS_MANAGE);
        verify(jdbc).queryForList(argThat(sql ->
            sql.contains("full_text AS `fullText`") &&
            sql.contains("commerce_contract_templates") &&
            !sql.contains("WHERE full_text IS NOT NULL")));
    }

    @Test
    void aRoyaltyTemplateMustSpecifyMatchingRateOrFixedAmount() {
        assertEquals(HttpStatus.BAD_REQUEST,assertThrows(ResponseStatusException.class,
            ()->catalog.createTemplate(auth,new CreateTemplate(
                "Royalties","", "ROYALTY","PERCENT_GROSS",null,null))
        ).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,assertThrows(ResponseStatusException.class,
            ()->catalog.createTemplate(auth,new CreateTemplate(
                "Royalties","", "ROYALTY","FIXED_UNIT",new BigDecimal("1.25"),null))
        ).getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    void moneyRejectsFractionalCentsInsteadOfSilentlyRounding() {
        when(jdbc.queryForObject(contains("users"),eq(Integer.class),eq(12)))
            .thenReturn(1);
        assertEquals(HttpStatus.BAD_REQUEST,assertThrows(ResponseStatusException.class,
            ()->catalog.createArtwork(auth,new CreateArtwork(
                "Art","",12,new BigDecimal("150.125")))
        ).getStatusCode());
        verify(jdbc,never()).update(any(org.springframework.jdbc.core.PreparedStatementCreator.class),
            any(org.springframework.jdbc.support.KeyHolder.class));
    }

    @Test
    void mixedLotAllocatesSharedCostsExactlyAcrossQuantities() {
        var lines=List.of(
            new ProductionLotLine(1L,1,BigDecimal.ZERO),
            new ProductionLotLine(2L,1,BigDecimal.ZERO),
            new ProductionLotLine(3L,1,BigDecimal.ZERO));
        var shares=CommerceCatalogService.allocateProductionExtra(new BigDecimal("10.00"),lines);
        assertEquals(List.of(new BigDecimal("3.33"),new BigDecimal("3.34"),new BigDecimal("3.33")),shares);
        assertEquals(new BigDecimal("10.00"),shares.stream().reduce(BigDecimal.ZERO,BigDecimal::add));
    }

    @Test
    void mixedLotRejectsDuplicateVariantsBeforeCreatingAnyRows() {
        doReturn(List.of(2L)).when(jdbc).queryForList(
            eq("SELECT id FROM commerce_products WHERE id=? AND active=1 FOR UPDATE"),eq(Long.class),eq(2L));
        when(jdbc.queryForObject("SELECT COUNT(*) FROM commerce_suppliers WHERE id=? AND active=1",Integer.class,3L)).thenReturn(1);
        doReturn(List.of(Map.of("label","Tamanho: G"))).when(jdbc).queryForList(
            eq("SELECT label FROM commerce_product_variants WHERE product_id=? AND id=? AND active=1 FOR UPDATE"),eq(2L),eq(7L));
        var line=new ProductionLotLine(7L,2,new BigDecimal("3.00"));
        var input=new CreateProductionLot(2L,3L,LocalDate.of(2026,11,3),null,BigDecimal.ZERO,List.of(line,line));
        assertEquals(HttpStatus.BAD_REQUEST,assertThrows(ResponseStatusException.class,
            ()->catalog.createProductionLot(auth,input)).getStatusCode());
        verify(jdbc,never()).update(any(org.springframework.jdbc.core.PreparedStatementCreator.class),
            any(org.springframework.jdbc.support.KeyHolder.class));
    }

    @Test
    void listsStockWithoutSupplierWithoutHidingIt() {
        catalog.productionBatches(auth);
        verify(jdbc).queryForList(argThat(sql->sql.contains("LEFT JOIN commerce_suppliers supplier")
            && sql.contains("batch.supplier_id AS supplierId")));
        verify(authorization).require(auth,PlatformPermission.PRODUCTS_MANAGE);
        verify(authorization).require(auth,PlatformPermission.SUPPLIERS_MANAGE);
    }

    @Test
    void createsSingleBatchWithoutSupplier() {
        doReturn(List.of(2L)).when(jdbc).queryForList(
            eq("SELECT id FROM commerce_products WHERE id=? AND active=1 FOR UPDATE"),eq(Long.class),eq(2L));
        when(jdbc.update(any(org.springframework.jdbc.core.PreparedStatementCreator.class),
            any(org.springframework.jdbc.support.KeyHolder.class))).thenAnswer(invocation->{
                org.springframework.jdbc.support.KeyHolder holder=invocation.getArgument(1);
                holder.getKeyList().add(Map.of("id",8L));
                return 1;
            });
        var created=catalog.createProductionBatch(auth,new CreateProductionBatch(
            2L,null,10,new BigDecimal("3.00"),BigDecimal.ZERO,LocalDate.of(2026,11,3),null));
        assertEquals(8L,created.id());
        verify(jdbc,never()).queryForObject(contains("commerce_suppliers"),eq(Integer.class),any());
        verify(authorization).require(auth,PlatformPermission.SUPPLIERS_MANAGE);
    }

    @Test
    void createsMixedLotWithoutSupplier() {
        doReturn(List.of(2L)).when(jdbc).queryForList(
            eq("SELECT id FROM commerce_products WHERE id=? AND active=1 FOR UPDATE"),eq(Long.class),eq(2L));
        when(jdbc.queryForList(eq("SELECT label FROM commerce_product_variants WHERE product_id=? AND id=? AND active=1 FOR UPDATE"),
            eq(2L),eq(7L))).thenReturn(List.of(Map.of("label","Tamanho: G")));
        var next=new java.util.concurrent.atomic.AtomicLong(8);
        when(jdbc.update(any(org.springframework.jdbc.core.PreparedStatementCreator.class),
            any(org.springframework.jdbc.support.KeyHolder.class))).thenAnswer(invocation->{
                org.springframework.jdbc.support.KeyHolder holder=invocation.getArgument(1);
                holder.getKeyList().add(Map.of("id",next.getAndIncrement()));
                return 1;
            });
        var created=catalog.createProductionLot(auth,new CreateProductionLot(
            2L,null,LocalDate.of(2026,11,3),null,BigDecimal.ZERO,
            List.of(new ProductionLotLine(7L,2,new BigDecimal("3.00")))));
        assertEquals(8L,created.lotGroupId());
        assertEquals(List.of(9L),created.batchIds());
        verify(jdbc,never()).queryForObject(contains("commerce_suppliers"),eq(Integer.class),any());
    }

    @Test
    void mixedLotRequiresBothPermissionsBeforeAccessingStock() {
        when(authorization.require(auth,PlatformPermission.SUPPLIERS_MANAGE))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->catalog.createProductionLot(auth,new CreateProductionLot(2L,3L,
                LocalDate.of(2026,11,3),null,BigDecimal.ZERO,
                List.of(new ProductionLotLine(7L,2,new BigDecimal("3.00")))))).getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    void batchRequiresBothProductAndSupplierAuthorization() {
        when(authorization.require(auth,PlatformPermission.SUPPLIERS_MANAGE))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->catalog.createProductionBatch(auth,new CreateProductionBatch(
                2L,3L,10,new BigDecimal("3.00"),BigDecimal.ZERO,
                LocalDate.of(2026,11,3),""))
        ).getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    void productArtworkRoyaltyAllocationRejectsMoreThanFullShare() {
        when(jdbc.queryForList(contains("SELECT id FROM commerce_products"),
            eq(Long.class),eq(12L))).thenReturn(List.of(12L));
        when(jdbc.queryForObject(contains("commerce_artworks"),eq(Integer.class),eq(11L)))
            .thenReturn(1);
        when(jdbc.queryForObject(contains("SELECT status FROM commerce_artworks"),
            eq(String.class),eq(11L))).thenReturn("ACTIVE");
        when(jdbc.queryForObject(contains("SUM(royalty_allocation_percent)"),
            eq(BigDecimal.class),eq(12L),eq(11L))).thenReturn(new BigDecimal("80.0000"));

        assertEquals(HttpStatus.BAD_REQUEST,assertThrows(ResponseStatusException.class,
            ()->catalog.linkArtwork(auth,12L,11L,new LinkArtwork(new BigDecimal("30.0000"))))
            .getStatusCode());
        verify(authorization).require(auth,PlatformPermission.PRODUCTS_MANAGE);
        verify(authorization).require(auth,PlatformPermission.CONTRACTS_MANAGE);
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }

    @Test
    void doesNotDownloadPrivateContractWithoutExplicitPermission() {
        when(authorization.require(auth,PlatformPermission.CONTRACTS_MANAGE))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
            ()->catalog.downloadContract(auth,10L,11L)).getStatusCode());
        verifyNoInteractions(documents);
        verifyNoInteractions(jdbc);
    }
}
