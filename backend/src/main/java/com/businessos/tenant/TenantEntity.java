package com.businessos.tenant;

import jakarta.persistence.*;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tenants")
public class TenantEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "business_name_ar", nullable = false, length = 255)
    private String businessNameAr;

    @Column(name = "business_name_en", length = 255)
    private String businessNameEn;

    @Column(name = "commercial_registration_no", length = 50)
    private String commercialRegistrationNo;

    @Column(name = "tax_registration_no", length = 15)
    private String taxRegistrationNo;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "EGP";

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private TenantStatus status = TenantStatus.ACTIVE;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Transient
    private boolean isNewEntity = false;

    public static TenantEntity createNew(UUID id,
                                         String businessNameAr,
                                         String businessNameEn,
                                         String commercialRegistrationNo,
                                         String taxRegistrationNo) {
        TenantEntity entity = new TenantEntity();
        entity.id = id;
        entity.businessNameAr = businessNameAr;
        entity.businessNameEn = businessNameEn;
        entity.commercialRegistrationNo = commercialRegistrationNo;
        entity.taxRegistrationNo = taxRegistrationNo;
        entity.currency = "EGP";
        entity.status = TenantStatus.ACTIVE;
        entity.isNewEntity = true;
        return entity;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    @PostPersist
    @PostLoad
    void markNotNew() {
        this.isNewEntity = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNewEntity || id == null;
    }

    public String getBusinessNameAr() {
        return businessNameAr;
    }

    public void setBusinessNameAr(String businessNameAr) {
        this.businessNameAr = businessNameAr;
    }

    public String getBusinessNameEn() {
        return businessNameEn;
    }

    public void setBusinessNameEn(String businessNameEn) {
        this.businessNameEn = businessNameEn;
    }

    public String getCommercialRegistrationNo() {
        return commercialRegistrationNo;
    }

    public void setCommercialRegistrationNo(String commercialRegistrationNo) {
        this.commercialRegistrationNo = commercialRegistrationNo;
    }

    public String getTaxRegistrationNo() {
        return taxRegistrationNo;
    }

    public void setTaxRegistrationNo(String taxRegistrationNo) {
        this.taxRegistrationNo = taxRegistrationNo;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public TenantStatus getStatus() {
        return status;
    }

    public void setStatus(TenantStatus status) {
        this.status = status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
