package com.payments.demo.merchant.service;

import com.payments.demo.audit.service.AuditService;
import com.payments.demo.common.exception.DuplicateEmailException;
import com.payments.demo.common.exception.InvalidRequestException;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Handles merchant registration, JWT login, hashed API key lifecycle, and API key authentication.
 */
@Service
public class MerchantAuthService implements ApiKeyAuthenticationResolver {

    private static final int BCRYPT_MAX_BYTES = 72;

    private final MerchantRepository merchantRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final ApiKeyHasher apiKeyHasher;
    private final AuditService auditService;
    private final String unknownUserHash;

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
        this.unknownUserHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public AuthResponse register(RegisterMerchantRequest request) {
        return issueAuthResponse(saveAccount(
                request, MerchantRole.MERCHANT, null, "MERCHANT_REGISTERED", "Self-registration"));
    }

    /**
     * Creates an account with an explicit role. Only administrators and the startup bootstrap may call this.
     *
     * @param createdBy ID of the administrator, or {@code null} for the bootstrap
     */
    @Transactional
    public Merchant createAccount(RegisterMerchantRequest request, MerchantRole role, UUID createdBy) {
        return saveAccount(request, role, createdBy, "ACCOUNT_CREATED", "role=" + role);
    }

    private Merchant saveAccount(
            RegisterMerchantRequest request,
            MerchantRole role,
            UUID createdBy,
            String action,
            String reason
    ) {
        if (request.password().getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
            throw new InvalidRequestException("password must be at most " + BCRYPT_MAX_BYTES + " bytes");
        }
        String email = request.email().toLowerCase(Locale.ROOT);
        if (merchantRepository.existsByEmail(email)) {
            throw new DuplicateEmailException("Email is already registered");
        }

        Merchant saved;
        try {
            saved = merchantRepository.saveAndFlush(
                    new Merchant(request.name(), email, passwordEncoder.encode(request.password()), role));
        } catch (DataIntegrityViolationException ex) {
            // Someone registered the same email between the check above and the insert.
            throw new DuplicateEmailException("Email is already registered");
        }

        auditService.record(
                createdBy == null ? saved.getId() : createdBy,
                createdBy == null ? role.name() : MerchantRole.ADMIN.name(),
                action,
                "MERCHANT",
                saved.getId(),
                null,
                saved.getEmail(),
                reason
        );
        return saved;
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = request.email().toLowerCase(Locale.ROOT);
        Merchant merchant = merchantRepository.findByEmail(normalizedEmail)
                .filter(Merchant::isActive)
                .orElse(null);

        // Always run BCrypt, so response time does not reveal whether the email exists.
        String hash = merchant == null ? unknownUserHash : merchant.getPasswordHash();
        boolean passwordMatches = passwordEncoder.matches(request.password(), hash);
        if (merchant == null || !passwordMatches) {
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
