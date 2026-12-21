package com.ecofood.app.proposition.service;

import com.ecofood.core.client.CoreCurrencyClient;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PropositionCurrencies {
    private final CoreCurrencyClient currencies;

    /** The currencies that have a stored exchange rate. */
    public List<String> supportedCurrencies() {
        return currencies.rates().codes();
    }

    public String tenantCurrency(ObjectId tenant) {
        return currencies.tenantCurrency(tenant.toHexString());
    }

    public String resolvePlan(String value) {
        return normalize(value == null || value.isBlank() ? "USD" : value);
    }

    private String normalize(String value) {
        try {
            String code = value.trim().toUpperCase(Locale.ROOT);
            int scale = Currency.getInstance(code).getDefaultFractionDigits();
            if (scale < 0 || scale > 4) throw new IllegalArgumentException();
            return code;
        } catch (RuntimeException ex) {
            throw PropositionAccess.error(
                    HttpStatus.BAD_REQUEST, "A supported ISO currency code is required");
        }
    }
}
