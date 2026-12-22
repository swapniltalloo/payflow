package com.payments.demo.ledger.api;

import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.ledger.service.LedgerService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * REST endpoints exposing merchant-scoped ledger balances and immutable entry history.
 */
@RestController
@RequestMapping("/api/v1/ledger")
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @GetMapping("/balances")
    public List<LedgerBalanceResponse> getBalances(@AuthenticationPrincipal MerchantPrincipal principal) {
        return ledgerService.getMerchantBalances(principal);
    }

    @GetMapping("/entries")
    public Page<LedgerEntryResponse> getEntries(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @RequestParam(required = false) String currency,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable
    ) {
        return ledgerService.getMerchantEntries(principal, currency, pageable);
    }
}
