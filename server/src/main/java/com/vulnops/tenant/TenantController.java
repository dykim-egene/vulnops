package com.vulnops.tenant;

import com.vulnops.platform.updateset.pkg.PackageApplyResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 운영자 전용 테넌트 API (P-01 §5). 권한: ROLE_PLATFORM_OPERATOR (SecurityConfig). */
@RestController
@RequestMapping("/api/platform/tenants")
public class TenantController {

  private final TenantProvisioner provisioner;
  private final PlatformTenantRepository tenants;

  public TenantController(TenantProvisioner provisioner, PlatformTenantRepository tenants) {
    this.provisioner = provisioner;
    this.tenants = tenants;
  }

  @PostMapping
  public ResponseEntity<TenantResponse> create(@Valid @RequestBody CreateTenantRequest request) {
    TenantRecord t =
        provisioner.provision(
            TenantKey.of(request.tenantKey()), request.name(), request.adminPassword());
    return ResponseEntity.created(URI.create("/api/platform/tenants/" + t.tenantKey()))
        .body(TenantResponse.of(t));
  }

  @GetMapping("/{key}")
  public TenantResponse get(@PathVariable String key) {
    TenantKey tenantKey = parse(key);
    return tenants
        .find(tenantKey)
        .map(TenantResponse::of)
        .orElseThrow(() -> new TenantNotFoundException(tenantKey));
  }

  @PostMapping("/{key}/packages/apply")
  public List<PackageApplyResult> applyPackages(@PathVariable String key) {
    return provisioner.upgrade(parse(key));
  }

  private static TenantKey parse(String key) {
    try {
      return TenantKey.of(key);
    } catch (IllegalArgumentException e) {
      throw new TenantNotFoundException(key);
    }
  }

  public record CreateTenantRequest(
      @NotBlank @Pattern(regexp = TenantKey.PATTERN) String tenantKey,
      @NotBlank @Size(max = 100) String name,
      @NotBlank @Size(min = 12, max = 128) String adminPassword) {

    /** 비밀번호가 로그·예외 메시지에 찍히지 않도록 가린다. */
    @Override
    public String toString() {
      return "CreateTenantRequest[tenantKey=" + tenantKey + ", name=" + name + "]";
    }
  }

  public record TenantResponse(
      String tenantKey,
      String name,
      String status,
      String schemaName,
      OffsetDateTime createdOn,
      OffsetDateTime updatedOn) {

    static TenantResponse of(TenantRecord t) {
      return new TenantResponse(
          t.tenantKey(),
          t.name(),
          t.status().dbValue(),
          t.schemaName(),
          t.createdOn(),
          t.updatedOn());
    }
  }
}
