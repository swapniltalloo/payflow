package com.payments.demo.merchant.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.DuplicateEmailException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.common.security.ApiKeyAuthenticationResolver;
import com.payments.demo.common.security.JwtService;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.merchant.api.ApiKeySummaryResponse;
import com.payments.demo.merchant.api.AuthResponse;
import com.payments.demo.merchant.api.CreateApiKeyRequest;
import com.payments.demo.merchant.api.CreateApiKeyResponse;
import com.payments.demo.merchant.api.LoginRequest;
import com.payments.demo.merchant.api.RegisterMerchantRequest;
import com.payments.demo.merchant.domain.ApiKey;
import com.payments.demo.merchant.domain.ApiKeyRepository;
import com.payments.demo.merchant.domain.Merchant;
import com.payments.demo.merchant.domain.MerchantRepository;
import com.payments.demo.merchant.domain.MerchantRole;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Handles merchant registration, JWT login, hashed API key lifecycle, and API key authentication.
 */
@Service
public class MerchantAuthService implements ApiKeyAuthenticationResolver {

    private final MerchantRepository merchantRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final ApiKeyHasher apiKeyHasher;
    private final AuditService auditService;

    public MerchantAuthService(
            MerchantRepository merchantRepository,
            ApiKeyRepository apiKeyRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            ApiKeyHasher apiKeyHasher,
            AuditService auditService
    ) {
        this.merchantRepository = merchantRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.apiKeyHasher = apiKeyHasher;
        this.auditService = auditService;
    }

    @Transactional
    public AuthResponse register(RegisterMerchantRequest request) {
        String normalizedEmail = request.email().toLowerCase(Locale.ROOT);
        if (merchantRepository.existsByEmail(normalizedEmail)) {
            throw new DuplicateEmailException("Email is already registered");
        }

        Merchant merchant = new Merchant(
                request.name(),
                normalizedEmail,
                passwordEncoder.encode(request.password()),
                MerchantRole.MERCHANT
        );
        Merchant saved = merchantRepository.saveAndFlush(merchant);

        auditService.record(
                saved.getId(),
                saved.getRole().name(),
                "MERCHANT_REGISTERED",
                "MERCHANT",
                saved.getId(),
                null,
                saved.getEmail(),
                "Self-registration"
        );

        return issueAuthResponse(saved);
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = request.email().toLowerCase(Locale.ROOT);
        Merchant merchant = merchantRepository.findByEmail(normalizedEmail)
                .filter(Merchant::isActive)
                .orElseThrow(() -> new BadCredentialsException("Invalid email or password"));

        if (!passwordEncoder.matches(request.password(), merchant.getPasswordHash())) {
            throw new BadCredentialsException("Invalid email or password");
        }

        return issueAuthResponse(merchant);
    }

    @Transactional
    public CreateApiKeyResponse createApiKey(MerchantPrincipal principal, CreateApiKeyRequest request) {
        String rawKey = apiKeyHasher.generateRawKey();
        String prefix = apiKeyHasher.prefixOf(rawKey);
        String hash = apiKeyHasher.sha256(rawKey);

        ApiKey saved = apiKeyRepository.saveAndFlush(
                new ApiKey(principal.merchantId(), request.name(), prefix, hash)
        );

        auditService.record(
                principal.merchantId(),
                principal.role(),
                "API_KEY_CREATED",
                "API_KEY",
                saved.getId(),
                null,
                "prefix=" + prefix,
                "API key issued"
        );

        return new CreateApiKeyResponse(
                saved.getId(),
                saved.getName(),
                saved.getKeyPrefix(),
                rawKey,
                saved.getCreatedAt()
        );
    }

    @Transactional(readOnly = true)
    public List<ApiKeySummaryResponse> listApiKeys(UUID merchantId) {
        return apiKeyRepository.findAllByMerchantIdOrderByCreatedAtDesc(merchantId)
                .stream()
                .map(ApiKeySummaryResponse::from)
                .toList();
    }

    @Transactional
    public void revokeApiKey(MerchantPrincipal principal, UUID keyId) {
        ApiKey key = apiKeyRepository.findByIdAndMerchantId(keyId, principal.merchantId())
                .orElseThrow(() -> new ResourceNotFoundException("API key not found: " + keyId));
        if (!key.isRevoked()) {
            key.revoke();
            apiKeyRepository.save(key);
            auditService.record(
                    principal.merchantId(),
                    principal.role(),
                    "API_KEY_REVOKED",
                    "API_KEY",
                    key.getId(),
                    "revoked=false",
                    "revoked=true",
                    "API key revoked by owner"
            );
        }
    }

    @Override
    @Transactional
    public Optional<MerchantPrincipal> authenticateApiKey(String rawKey) {
        String hash = apiKeyHasher.sha256(rawKey);
        return apiKeyRepository.findByKeyHashAndRevokedFalse(hash)
                .flatMap(key -> merchantRepository.findById(key.getMerchantId())
                        .filter(Merchant::isActive)
                        .map(merchant -> {
                            key.markUsed();
                            return new MerchantPrincipal(
                                    merchant.getId(),
                                    merchant.getEmail(),
                                    merchant.getRole().name()
                            );
                        }));
    }

    private AuthResponse issueAuthResponse(Merchant merchant) {
        MerchantPrincipal principal = new MerchantPrincipal(
                merchant.getId(),
                merchant.getEmail(),
                merchant.getRole().name()
        );
        String token = jwtService.generateToken(principal);
        return new AuthResponse(
                token,
                "Bearer",
                jwtService.getExpirationSeconds(),
                merchant.getId(),
                merchant.getName(),
                merchant.getEmail(),
                merchant.getRole()
        );
    }
}
