package com.englow3.subscription.service;

import java.util.*;
import com.englow3.subscription.dto.PaymentOrderResult;

public interface PaymentService {
    boolean available();

    PaymentOrderResult start(UUID clientKey, String billingPeriod);

    List<PaymentOrderResult> mine();

    PaymentOrderResult refresh(UUID id);

    void webhook(byte[] json);

    void reconcile(UUID id);
}
