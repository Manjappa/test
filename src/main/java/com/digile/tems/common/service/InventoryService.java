package com.digile.tems.common.service;

import lombok.RequiredArgsConstructor;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.modelmapper.ModelMapper;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.digile.tems.common.dto.*;
import com.digile.tems.common.entity.Inventory;
import com.digile.tems.common.entity.BillingAccount;
import com.digile.tems.common.exception.BusinessException;
import com.digile.tems.common.exception.ErrorCode;
import com.digile.tems.common.repository.BillingAccountRepository;
import com.digile.tems.common.repository.InventoryRepository;
import com.digile.tems.master.repository.StrategicInformationOfficeRepository;
import com.digile.tems.master.entity.Location;
import com.digile.tems.master.entity.ProductCategory;
import com.digile.tems.master.entity.Contract;
import com.digile.tems.master.repository.*;

@Service
@RequiredArgsConstructor
public class InventoryService {

    private final InventoryRepository inventoryRepository;

    private final BillingAccountRepository billingAccountRepository;
    private final GeneralLedgerRepository generalLedgerRepository;
    private final CostCenterRepository costCenterRepository;
    private final StrategicInformationOfficeRepository sioRepository;
    private final PurchaserEntityRepository purchaserEntityRepository;
    private final ContractRepository contractRepository;
    private final LocationRepository locationRepository;
    private final ProductCategoryRepository productCategoryRepository;
    private final ChargeTypeService chargeTypeService;
    private final ModelMapper modelMapper;

    @Transactional
    public InventoryResponseDTO createInventory(InventoryRequestDTO req) {
        Inventory inv = new Inventory();

        // Map fields that directly match or are handled by ModelMapper
        modelMapper.map(req, inv);

        // Defaults
        inv.setStatus(hasText(req.getStatus()) ? req.getStatus().trim() : "Active");

        // ===== AUDIT FIELDS =====
        inv.setCreatedBy(hasText(req.getCreatedBy()) ? req.getCreatedBy().trim() : "SYSTEM");
        if (hasText(req.getReviewed())) {
            inv.setReviewedBy(req.getReviewed().trim());
        }
        inv.setLastUpdatedBy(hasText(req.getLastUpdate()) ? req.getLastUpdate().trim() : "SYSTEM");

        // ===== FOREIGN KEY LOOKUPS (ID FIRST, TEXT FALLBACK) =====
        inv.setBillingAccount(resolveBillingAccountForCreate(req));
        inv.setContract(resolveContractForCreate(req));
        applyGlCode(inv, req, true);
        applyCostCentre(inv, req, true);
        applySio(inv, req, true);
        applyEntity(inv, req, true);
        applyChargeType(inv, req, true);
        inv.setProductCategory(resolveProductCategoryForCreate(req));

        applyLocationAForCreate(inv, req);
        applyLocationZForCreate(inv, req);

        Inventory saved = inventoryRepository.save(inv);
        return toResponseDto(saved);
    }

    @Transactional(readOnly = true)
    public Page<InventoryResponseDTO> getAllInventory(Pageable pageable) {
        return inventoryRepository.findAll(pageable)
                .map(this::toResponseDto);
    }

    @Transactional(readOnly = true)
    public InventoryResponseDTO getInventoryById(Long id) {
        Inventory inventory = inventoryRepository.findById(id)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.BUSINESS_RULE_VIOLATION,
                        "Inventory not found with id: " + id));
        return toResponseDto(inventory);
    }

    @Transactional
    public InventoryResponseDTO updateInventory(Long id, InventoryRequestDTO req) {
        Inventory inventory = inventoryRepository.findById(id)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.BUSINESS_RULE_VIOLATION,
                        "Inventory not found"));

        // Update basic fields (only if provided)
        updateIfNotNull(inventory::setServiceId, req.getServiceId());
        updateIfNotNull(inventory::setCircuitId, req.getCircuitId());
        updateIfNotNull(inventory::setServiceDescr, req.getServiceDescr());
        updateIfNotNull(inventory::setAccessSpeed, req.getAccessSpeed());
        updateIfNotNull(inventory::setPort, req.getPort());
        updateIfNotNull(inventory::setContractedMonthlyRate, req.getContractedMonthlyRate());
        updateIfNotNull(inventory::setLocationZ, req.getLocationZ());
        updateIfNotNull(inventory::setStatus, req.getStatus());

        // Foreign keys (only update when request includes the corresponding field)
        updateBillingAccountIfProvided(inventory, req);
        updateGlCodeIfProvided(inventory, req);
        updateCostCentreIfProvided(inventory, req);
        updateSioIfProvided(inventory, req);
        updateEntityIfProvided(inventory, req);
        updateChargeTypeIfProvided(inventory, req);
        updateProductCategoryIfProvided(inventory, req);

        // Contract update is now optional for PATCH-like behavior
        if (hasContractInput(req)) {
            inventory.setContract(resolveContractForCreate(req));
        }

        applyLocationAForUpdate(inventory, req);
        applyLocationZForUpdate(inventory, req);

        // Final check: Location A must be linked (NOT NULL in DB)
        if (inventory.getLocationAEntity() == null) {
            throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Inventory must be linked to a valid Master Location (Location A).");
        }

        // Audit
        inventory.setLastUpdatedBy(hasText(req.getLastUpdate()) ? req.getLastUpdate().trim() : "SYSTEM");
        if (hasText(req.getReviewed())) {
            inventory.setReviewedBy(req.getReviewed().trim());
        }

        Inventory saved = inventoryRepository.save(inventory);
        return toResponseDto(saved);
    }

    private void updateBillingAccountIfProvided(Inventory inventory, InventoryRequestDTO req) {
        if (req.getBillingAccountId() != null || hasText(req.getBillingAccount())) {
            inventory.setBillingAccount(resolveBillingAccountForCreate(req));
        }
    }

    private void updateGlCodeIfProvided(Inventory inventory, InventoryRequestDTO req) {
        if (req.getGlCodeId() != null || hasText(req.getGlcode())) {
            applyGlCode(inventory, req, false);
        }
    }

    private void updateCostCentreIfProvided(Inventory inventory, InventoryRequestDTO req) {
        if (req.getCostCentreId() != null || hasText(req.getCostCentre())) {
            applyCostCentre(inventory, req, false);
        }
    }

    private void updateSioIfProvided(Inventory inventory, InventoryRequestDTO req) {
        if (req.getSioId() != null || hasText(req.getSio())) {
            applySio(inventory, req, false);
        }
    }

    private void updateEntityIfProvided(Inventory inventory, InventoryRequestDTO req) {
        if (req.getEntityId() != null || hasText(req.getEntity())) {
            applyEntity(inventory, req, false);
        }
    }

    private void updateChargeTypeIfProvided(Inventory inventory, InventoryRequestDTO req) {
        if (req.getChargeTypeId() != null || hasText(req.getChargeType())) {
            applyChargeType(inventory, req, false);
        }
    }

    private void updateProductCategoryIfProvided(Inventory inventory, InventoryRequestDTO req) {
        if (req.getProductCategoryId() != null || hasText(req.getProductType())) {
            inventory.setProductCategory(resolveProductCategoryForCreate(req));
        }
    }

    // Helper to avoid null checks everywhere
    private <T> void updateIfNotNull(Consumer<T> setter, T value) {
        if (value != null) {
            setter.accept(value);
        }
    }

    // Lookup methods for controller
    public List<ProductCategory> getAllProductCategoriesByProductType(String productType) {
        return productCategoryRepository.findByProductTypeIgnoreCase(productType);
    }

    public List<Location> getAllLocationsByCity(String city) {
        // Preserve old behavior but limit to a reasonable cap to avoid loading huge
        // result sets
        // If caller needs more, they should use a paginated endpoint
        Page<Location> page = locationRepository.findByCityIgnoreCase(city,
                PageRequest.of(0, 200, Sort.by("id").ascending()));
        return page.getContent();
    }

    // Optional: provide a paginated variant for controllers/services needing full
    // list
    public Page<Location> getLocationsByCity(String city, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 1000); // prevent extreme sizes
        Pageable pageable = PageRequest.of(Math.max(page, 0), safeSize, Sort.by("id").ascending());
        return locationRepository.findByCityIgnoreCase(city, pageable);
    }

    // Utility for controller: find contract by vendor name (case-insensitive,
    // trimmed)
    public Optional<Contract> getContractByVendorName(String vendorName) {
        if (!hasText(vendorName)) {
            return Optional.empty();
        }
        return contractRepository.findFirstByVendor_VendorNameIgnoreCase(vendorName.trim());
    }

    private BillingAccount resolveBillingAccountForCreate(InventoryRequestDTO req) {
        if (req.getBillingAccountId() != null) {
            return billingAccountRepository.findById(req.getBillingAccountId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Billing Account ID"));
        }

        if (hasText(req.getBillingAccount())) {
            return billingAccountRepository.findByAccountNumber(req.getBillingAccount().trim())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Billing Account Number: " + req.getBillingAccount()));
        }

        throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                "Billing Account information is required");
    }

    private Contract resolveContractForCreate(InventoryRequestDTO req) {
        if (req.getContractId() != null) {
            return contractRepository.findById(req.getContractId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Invalid Contract ID"));
        }

        if (req.getVendorId() != null) {
            return contractRepository.findFirstByVendor_Id(req.getVendorId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "No active contract found for Vendor ID: " + req.getVendorId()));
        }

        if (hasText(req.getVendorName())) {
            return contractRepository.findFirstByVendor_VendorNameIgnoreCase(req.getVendorName().trim())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "No contract found for vendor: " + req.getVendorName()));
        }

        throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Contract information is required");
    }

    private boolean hasContractInput(InventoryRequestDTO req) {
        return req.getContractId() != null
                || req.getVendorId() != null
                || hasText(req.getVendorName());
    }

    private void applyGlCode(Inventory inventory, InventoryRequestDTO req, boolean required) {
        if (req.getGlCodeId() != null) {
            inventory.setGlCode(generalLedgerRepository.findById(req.getGlCodeId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Invalid GL Code ID")));
            return;
        }

        if (hasText(req.getGlcode())) {
            inventory.setGlCode(generalLedgerRepository.findByAccountNumber(req.getGlcode().trim())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid GL Code: " + req.getGlcode())));
            return;
        }

        if (required) {
            throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "GL Code is required");
        }
    }

    private void applyCostCentre(Inventory inventory, InventoryRequestDTO req, boolean required) {
        if (req.getCostCentreId() != null) {
            inventory.setCostCentre(costCenterRepository.findById(req.getCostCentreId())
                    .orElseThrow(
                            () -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Invalid Cost Centre ID")));
            return;
        }

        if (hasText(req.getCostCentre())) {
            inventory.setCostCentre(costCenterRepository.findByCostCenterCode(req.getCostCentre().trim())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Cost Centre: " + req.getCostCentre())));
            return;
        }

        if (required) {
            throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Cost Centre is required");
        }
    }

    private void applySio(Inventory inventory, InventoryRequestDTO req, boolean required) {
        if (req.getSioId() != null) {
            inventory.setSio(sioRepository.findById(req.getSioId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Invalid SIO ID")));
            return;
        }

        if (hasText(req.getSio())) {
            inventory.setSio(sioRepository.findBySIOName(req.getSio().trim())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid SIO: " + req.getSio())));
            return;
        }

        if (required) {
            throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "SIO is required");
        }
    }

    private void applyEntity(Inventory inventory, InventoryRequestDTO req, boolean required) {
        if (req.getEntityId() != null) {
            inventory.setEntity(purchaserEntityRepository.findById(req.getEntityId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Invalid Entity ID")));
            return;
        }

        if (hasText(req.getEntity())) {
            inventory.setEntity(purchaserEntityRepository.findByEntityType(req.getEntity().trim())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Entity: " + req.getEntity())));
            return;
        }

        if (required) {
            throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Entity is required");
        }
    }

    private void applyChargeType(Inventory inventory, InventoryRequestDTO req, boolean required) {
        if (req.getChargeTypeId() != null) {
            inventory.setChargeType(chargeTypeService.getChargeTypeById(req.getChargeTypeId())
                    .orElseThrow(
                            () -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Invalid Charge Type ID")));
            return;
        }

        if (hasText(req.getChargeType())) {
            String chargeTypeInput = req.getChargeType().trim();
            inventory.setChargeType(chargeTypeService.getChargeTypeByDescription(chargeTypeInput)
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Charge Type: " + chargeTypeInput)));
            return;
        }

        if (required) {
            String chargeTypeInput = "Recurring";
            inventory.setChargeType(chargeTypeService.getChargeTypeByDescription(chargeTypeInput)
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Charge Type: " + chargeTypeInput)));
        }
    }

    private ProductCategory resolveProductCategoryForCreate(InventoryRequestDTO req) {
        if (req.getProductCategoryId() != null) {
            return productCategoryRepository.findById(req.getProductCategoryId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Product Category ID"));
        }

        if (hasText(req.getProductType())) {
            return productCategoryRepository.findByProductTypeIgnoreCase(req.getProductType().trim()).stream()
                    .findFirst()
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Product Category: " + req.getProductType()));
        }

        throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION, "Product Category is required");
    }

    private void applyLocationAForCreate(Inventory inventory, InventoryRequestDTO req) {
        String locationAInput = req.getLocationA();
        if (!hasText(locationAInput)) {
            throw new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Location A (full address) is required");
        }

        String trimmedLocationA = locationAInput.trim();
        inventory.setLocationA(trimmedLocationA);

        if (req.getLocationsAId() != null) {
            inventory.setLocationAEntity(locationRepository.findById(req.getLocationsAId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Location A ID: " + req.getLocationsAId())));
            return;
        }

        inventory.setLocationAEntity(findLocationByAddressParts(trimmedLocationA).orElseThrow(() -> new BusinessException(
                ErrorCode.BUSINESS_RULE_VIOLATION,
                "Address '" + locationAInput + "' could not be mapped to any Master Location. "
                        + "Please ensure the City name is present in the address or provide a valid Location ID.")));
    }

    private void applyLocationAForUpdate(Inventory inventory, InventoryRequestDTO req) {
        // Explicit ID has priority for FK link.
        if (req.getLocationsAId() != null) {
            Location locA = locationRepository.findById(req.getLocationsAId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Location A ID: " + req.getLocationsAId()));
            inventory.setLocationAEntity(locA);
        }

        // Free-text update is optional in update, but if provided it must be resolvable
        // unless an explicit ID is provided.
        if (hasText(req.getLocationA())) {
            String locationAInput = req.getLocationA().trim();
            inventory.setLocationA(locationAInput);

            if (req.getLocationsAId() == null) {
                Location mapped = findLocationByAddressParts(locationAInput).orElseThrow(
                        () -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                                "Address '" + locationAInput + "' could not be mapped to any Master Location. "
                                        + "Please ensure the City name is present in the address or provide a valid Location ID."));
                inventory.setLocationAEntity(mapped);
            }
        }
    }

    private void applyLocationZForCreate(Inventory inventory, InventoryRequestDTO req) {
        inventory.setLocationZ(req.getLocationZ());
        if (req.getLocationsZId() != null) {
            Location locZ = locationRepository.findById(req.getLocationsZId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Location Z ID: " + req.getLocationsZId()));
            inventory.setLocationZEntity(locZ);
        }
    }

    private void applyLocationZForUpdate(Inventory inventory, InventoryRequestDTO req) {
        if (req.getLocationZ() != null) {
            inventory.setLocationZ(req.getLocationZ());
        }
        if (req.getLocationsZId() != null) {
            Location locZ = locationRepository.findById(req.getLocationsZId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BUSINESS_RULE_VIOLATION,
                            "Invalid Location Z ID: " + req.getLocationsZId()));
            inventory.setLocationZEntity(locZ);
        }
    }

    private Optional<Location> findLocationByAddressParts(String address) {
        String[] parts = address.split(",");
        for (String part : parts) {
            String candidate = part.trim();
            if (!candidate.isEmpty()) {
                List<Location> matches = locationRepository.findByCityIgnoreCase(candidate);
                if (!matches.isEmpty()) {
                    return Optional.of(matches.get(0));
                }
            }
        }
        return Optional.empty();
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    // Helper methods
    private InventoryResponseDTO toResponseDto(Inventory inventory) {
        if (inventory == null) {
            return null;
        }

        InventoryResponseDTO dto = modelMapper.map(inventory, InventoryResponseDTO.class);

        // Manual mapping for nested properties and mismatched field names
        if (inventory.getBillingAccount() != null) {
            dto.setBillingAccountId(inventory.getBillingAccount().getId());
            dto.setBillingAccount(inventory.getBillingAccount().getAccountNumber());
            if (inventory.getBillingAccount().getFoundationalAccount() != null) {
                dto.setFoundationalAccount(inventory.getBillingAccount().getFoundationalAccount().getAccountNumber());
            }
        }

        if (inventory.getContract() != null) {
            dto.setContractId(inventory.getContract().getId());
            if (inventory.getContract().getVendor() != null) {
                dto.setVendorName(inventory.getContract().getVendor().getVendorName());
                dto.setVendorCode(inventory.getContract().getVendor().getId());
            }
        }

        if (inventory.getProductCategory() != null) {
            dto.setProductCategoryId(inventory.getProductCategory().getId());
            dto.setProductType(inventory.getProductCategory().getProductType());
            dto.setIndustry(inventory.getProductCategory().getIndustry());
            dto.setService(inventory.getProductCategory().getService());
            dto.setServiceType(inventory.getProductCategory().getServiceType());
            dto.setProduct(inventory.getProductCategory().getProduct());
        }

        if (inventory.getGlCode() != null) {
            dto.setGlCodeId(inventory.getGlCode().getId());
            dto.setGLCode(inventory.getGlCode().getAccountNumber());
        }

        if (inventory.getCostCentre() != null) {
            dto.setCostCentreId(inventory.getCostCentre().getId());
            dto.setCostCentre(inventory.getCostCentre().getCostCenterCode());
        }

        if (inventory.getSio() != null) {
            dto.setSioId(inventory.getSio().getId());
            dto.setSio(inventory.getSio().getSIOName());
        }

        if (inventory.getEntity() != null) {
            dto.setEntityId(inventory.getEntity().getId());
            dto.setEntity(inventory.getEntity().getEntityType());
        }

        if (inventory.getLocationAEntity() != null) {
            dto.setLocationsAId(inventory.getLocationAEntity().getId());
        }

        if (inventory.getLocationZEntity() != null) {
            dto.setLocationsZId(inventory.getLocationZEntity().getId());
        }

        // Mapping audit/review fields with different names
        dto.setLastUpdate(inventory.getLastUpdatedBy());
        dto.setReviewed(inventory.getReviewedBy());

        return dto;
    }
}
